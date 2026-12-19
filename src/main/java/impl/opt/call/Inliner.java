package impl.opt.call;

import impl.analysis.CFGraph;
import impl.analysis.DominatorTree;
import impl.ir.BasicBlock;
import impl.ir.ConstantInt;
import impl.ir.Function;
import impl.ir.GlobalVariable;
import impl.ir.IRBuilder;
import impl.ir.IREditor;
import impl.ir.IRModule;
import impl.ir.Instruction;
import impl.ir.PhiInst;
import impl.ir.Value;
import impl.ir.WideConstantInt;
import impl.ir.ZeroInitializer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Inlines small i32 functions: straight-line first, then acyclic multi-block/multi-return. */
public final class Inliner {
    public boolean run(IRModule module) {
        CallGraph callGraph = new CallGraph(module);
        InlinePlan plan = InlinePlan.build(module, callGraph);
        boolean changed = false;
        Map<Function, Integer> callerGrowth = new HashMap<>();
        for (InlinePlan.Candidate planned : plan.candidates()) {
            if (planned.call().parent() == null) continue;
            // Earlier inlining may have changed the callee's size or CFG shape.
            InlinePlan.Candidate candidate = InlinePlan.evaluate(planned.call(), planned.caller(), callGraph);
            if (candidate == null) continue;
            boolean multiBlock = candidate.multiBlock() || candidate.multiReturn();
            int growth = multiBlock ? candidate.calleeInstructions() + (candidate.multiReturn() ? 1 : 0)
                    : Math.max(0, candidate.calleeInstructions() - 2);
            int used = callerGrowth.getOrDefault(candidate.caller(), 0);
            if (used + growth > InlinePlan.MAX_CALLER_GROWTH) continue;
            boolean inlined = multiBlock ? inlineMultiBlock(candidate) : inlineStraightLine(candidate);
            if (!inlined) continue;
            callerGrowth.put(candidate.caller(), used + growth);
            changed = true;
        }
        return changed;
    }

    private boolean inlineStraightLine(InlinePlan.Candidate candidate) {
        Function caller = candidate.caller();
        Function callee = candidate.callee();
        Instruction.Call call = candidate.call();
        if (call.parent() == null || call.callee() != callee) return false;

        List<Instruction> calleeInstructions = callee.entry().instructions();
        if (calleeInstructions.isEmpty()) return false;
        Instruction last = calleeInstructions.get(calleeInstructions.size() - 1);
        if (last.opcode() != Instruction.Opcode.RET) return false;

        IRBuilder builder = new IRBuilder(caller);
        builder.positionBefore(call);
        Map<Value, Value> map = parameterMap(callee, call);
        for (int i = 0; i < calleeInstructions.size() - 1; i++) {
            Instruction instruction = calleeInstructions.get(i);
            if (instruction.opcode() == Instruction.Opcode.PHI) return false;
            if (instruction.opcode() == Instruction.Opcode.BR) return false;
            map.put(instruction, cloneInstruction(builder, instruction, map, Map.of()));
        }
        Value mappedReturn = mapValue(last.operand(0), map);
        call.replaceAllUsesWith(mappedReturn);
        call.eraseFromParent();
        return true;
    }

    private boolean inlineMultiBlock(InlinePlan.Candidate candidate) {
        Function caller = candidate.caller();
        Function callee = candidate.callee();
        Instruction.Call call = candidate.call();
        if (call.parent() == null || call.callee() != callee) return false;
        if (!acyclic(callee)) return false;
        List<Instruction> entryInstructions = callee.entry().instructions();
        if (!entryInstructions.isEmpty()
                && entryInstructions.get(0).opcode() == Instruction.Opcode.PHI) {
            return false;
        }

        BasicBlock originalBlock = call.parent();
        BasicBlock continuation = IREditor.splitBefore(call, "inline.cont");

        Map<BasicBlock, BasicBlock> blockMap = new LinkedHashMap<>();
        for (BasicBlock calleeBlock : callee.blocks()) {
            blockMap.put(calleeBlock, caller.addBlock("inline." + calleeBlock.nameHint()));
        }
        Map<Value, Value> valueMap = parameterMap(callee, call);

        // Pre-create empty phis and register their mappings immediately.
        List<PendingPhi> pendingPhis = new ArrayList<>();
        for (BasicBlock calleeBlock : callee.blocks()) {
            BasicBlock cloned = blockMap.get(calleeBlock);
            for (Instruction instruction : calleeBlock.instructions()) {
                if (instruction.opcode() != Instruction.Opcode.PHI) break;
                IRBuilder phiBuilder = new IRBuilder(caller);
                phiBuilder.positionAtEnd(cloned);
                PhiInst clonedPhi = phiBuilder.createPhi(instruction.type());
                valueMap.put(instruction, clonedPhi);
                pendingPhis.add(new PendingPhi((PhiInst) instruction, clonedPhi));
            }
        }

        // Clone non-phi, non-RET instructions in dominator-tree preorder.
        CFGraph cfg = new CFGraph(callee);
        DominatorTree tree = new DominatorTree(cfg);
        List<BasicBlock> order = new ArrayList<>();
        Deque<BasicBlock> stack = new ArrayDeque<>();
        stack.push(callee.entry());
        while (!stack.isEmpty()) {
            BasicBlock block = stack.pop();
            order.add(block);
            List<BasicBlock> children = tree.children(block);
            for (int i = children.size() - 1; i >= 0; i--) stack.push(children.get(i));
        }
        for (BasicBlock calleeBlock : order) {
            BasicBlock cloned = blockMap.get(calleeBlock);
            for (Instruction instruction : calleeBlock.instructions()) {
                if (instruction.opcode() == Instruction.Opcode.PHI) continue;
                if (instruction.opcode() == Instruction.Opcode.RET) continue;
                IRBuilder builder = new IRBuilder(caller);
                builder.positionAtEnd(cloned);
                Instruction clonedInstruction = cloneInstruction(builder, instruction, valueMap, blockMap);
                valueMap.put(instruction, clonedInstruction);
            }
        }

        // Fill phi inputs after all cloned values exist.
        for (PendingPhi pending : pendingPhis) {
            PhiInst original = pending.original;
            for (int i = 0; i < original.operandCount(); i++) {
                BasicBlock mappedPred = blockMap.get(original.incomingBlock(i));
                Value mappedValue = mapValue(original.operand(i), valueMap);
                pending.cloned.addIncoming(mappedPred, mappedValue);
            }
        }

        // Rewrite RET blocks into branches to the continuation and collect return values.
        Map<BasicBlock, Value> returns = new LinkedHashMap<>();
        for (BasicBlock calleeBlock : callee.blocks()) {
            Instruction terminator = calleeBlock.terminator();
            if (terminator == null || terminator.opcode() != Instruction.Opcode.RET) continue;
            BasicBlock cloned = blockMap.get(calleeBlock);
            Value returnValue = mapValue(terminator.operand(0), valueMap);
            IRBuilder builder = new IRBuilder(caller);
            builder.positionAtEnd(cloned);
            builder.createBr(continuation);
            returns.put(cloned, returnValue);
        }

        // Attach the cloned entry in place of the original edge to the continuation.
        IREditor.redirectEdge(originalBlock, 0, blockMap.get(callee.entry()), Map.of());

        Value returnValue;
        if (returns.size() == 1) {
            returnValue = returns.values().iterator().next();
        } else {
            IRBuilder builder = new IRBuilder(caller);
            builder.positionBefore(call);
            PhiInst merge = builder.createPhi(callee.returnType());
            for (Map.Entry<BasicBlock, Value> entry : returns.entrySet()) {
                merge.addIncoming(entry.getKey(), entry.getValue());
            }
            returnValue = merge;
        }
        call.replaceAllUsesWith(returnValue);
        call.eraseFromParent();
        return true;
    }

    private static boolean acyclic(Function function) {
        CFGraph cfg = new CFGraph(function);
        if (cfg.reachableBlocks().size() != function.blocks().size()) return false;
        DominatorTree tree = new DominatorTree(cfg);
        for (BasicBlock block : cfg.reachableBlocks()) {
            for (BasicBlock successor : cfg.successors(block)) {
                if (tree.dominates(successor, block)) return false;
            }
        }
        return true;
    }

    private static Map<Value, Value> parameterMap(Function callee, Instruction.Call call) {
        Map<Value, Value> map = new HashMap<>();
        for (int i = 0; i < callee.parameters().size(); i++) {
            map.put(callee.parameters().get(i), call.operand(i));
        }
        return map;
    }

    private static Instruction cloneInstruction(IRBuilder builder, Instruction instruction,
                                                Map<Value, Value> map,
                                                Map<BasicBlock, BasicBlock> blockMap) {
        return switch (instruction.opcode()) {
            case INSERT -> builder.createInsertFirst(mapValue(instruction.operand(1), map));
            case SHUFFLE -> builder.createShuffle(mapValue(instruction.operand(0), map),
                    (impl.ir.VectorConstant) instruction.operand(2));
            case EXTRACT -> builder.createExtractFirst(mapValue(instruction.operand(0), map));
            case PTR_EQ -> builder.createPointerEq(mapValue(instruction.operand(0), map),
                    mapValue(instruction.operand(1), map));
            case PTR_LE -> builder.createPointerLE(mapValue(instruction.operand(0), map),
                    mapValue(instruction.operand(1), map));
            case ADD, SUB, MUL, SDIV, SREM, AND, ASHR ->
                    builder.createBinary(instruction.opcode(),
                            mapValue(instruction.operand(0), map),
                            mapValue(instruction.operand(1), map));
            case ICMP -> builder.createICmp(((Instruction.Compare) instruction).predicate(),
                    mapValue(instruction.operand(0), map),
                    mapValue(instruction.operand(1), map));
            case ZEXT -> builder.createZExt(mapValue(instruction.operand(0), map));
            case SEXT -> builder.createSExt(mapValue(instruction.operand(0), map));
            case TRUNC -> builder.createTrunc(mapValue(instruction.operand(0), map));
            case SELECT -> builder.createSelect(mapValue(instruction.operand(0), map),
                    mapValue(instruction.operand(1), map), mapValue(instruction.operand(2), map));
            case ALLOCA -> builder.createAlloca(((Instruction.Alloca) instruction).allocatedType());
            case LOAD -> builder.createLoad(instruction.type(),
                    mapValue(instruction.operand(0), map));
            case STORE -> builder.createStore(mapValue(instruction.operand(0), map),
                    mapValue(instruction.operand(1), map));
            case GEP -> {
                Instruction.Gep gep = (Instruction.Gep) instruction;
                List<Value> indices = new ArrayList<>();
                for (int i = 1; i < gep.operandCount(); i++) {
                    indices.add(mapValue(gep.operand(i), map));
                }
                yield builder.createGep(gep.sourceType(), mapValue(gep.operand(0), map), indices);
            }
            case CALL -> {
                Instruction.Call inner = (Instruction.Call) instruction;
                List<Value> arguments = new ArrayList<>();
                for (int i = 0; i < inner.operandCount(); i++) {
                    arguments.add(mapValue(inner.operand(i), map));
                }
                yield builder.createCall(inner.callee(), arguments);
            }
            case BR -> {
                Instruction.Branch branch = (Instruction.Branch) instruction;
                if (branch.operandCount() == 0) {
                    yield builder.createBr(mappedTarget(branch.targets().get(0), blockMap));
                }
                yield builder.createCondBr(mapValue(branch.operand(0), map),
                        mappedTarget(branch.targets().get(0), blockMap),
                        mappedTarget(branch.targets().get(1), blockMap));
            }
            case PHI, RET -> throw new IllegalStateException("unsupported opcode in inline: " + instruction.opcode());
        };
    }

    private static BasicBlock mappedTarget(BasicBlock target, Map<BasicBlock, BasicBlock> blockMap) {
        BasicBlock mapped = blockMap.get(target);
        if (mapped == null) throw new IllegalStateException("branch target was not cloned: " + target.nameHint());
        return mapped;
    }

    private static Value mapValue(Value value, Map<Value, Value> map) {
        if (map.containsKey(value)) return map.get(value);
        if (value instanceof ConstantInt || value instanceof WideConstantInt || value instanceof ZeroInitializer
                || value instanceof GlobalVariable) return value;
        throw new IllegalStateException("unmapped value during inline: " + value);
    }

    private record PendingPhi(PhiInst original, PhiInst cloned) {}
}
