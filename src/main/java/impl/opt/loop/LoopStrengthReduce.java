package impl.opt.loop;

import impl.analysis.CFGraph;
import impl.analysis.DominatorTree;
import impl.ir.BasicBlock;
import impl.ir.ConstantInt;
import impl.ir.Function;
import impl.ir.IRBuilder;
import impl.ir.IRModule;
import impl.ir.Instruction;
import impl.ir.PhiInst;
import impl.ir.Value;
import impl.ir.ZeroInitializer;
import impl.opt.loop.LoopInfo.Loop;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.Instruction.Opcode.ADD;
import static impl.ir.Instruction.Opcode.MUL;
import static impl.ir.Instruction.Opcode.SUB;

/** Replaces scaled i32 GEP indexes with equivalent loop-carried values. */
public final class LoopStrengthReduce {
    public boolean run(IRModule module) {
        boolean changed = false;
        for (Function function : module.functions()) {
            if (function.isDeclaration()) continue;
            DominatorTree dominators = null;
            for (Loop loop : new LoopInfo(function).loops()) {
                if (loop.preheader() == null || loop.backEdges().size() != 1) continue;
                if (dominators == null) dominators = new DominatorTree(new CFGraph(function));
                changed |= reduceLoop(loop, dominators);
            }
        }
        return changed;
    }

    private static boolean reduceLoop(Loop loop, DominatorTree dominators) {
        BasicBlock latch = loop.backEdges().get(0).from();
        List<Induction> inductions = findInductions(loop, latch, dominators);
        if (inductions.isEmpty()) return false;

        // Plan rewrites before inserting any new instructions into the blocks being scanned.
        Map<Induction, Map<Value, Affine>> matches = new HashMap<>();
        Map<Recurrence, List<IndexUse>> rewrites = new LinkedHashMap<>();
        for (BasicBlock block : loop.members()) {
            for (Instruction instruction : block.instructions()) {
                if (!(instruction instanceof Instruction.Gep gep)) continue;
                for (int i = 1; i < gep.operandCount(); i++) {
                    if (!(gep.operand(i) instanceof Instruction index)) continue;
                    for (Induction induction : inductions) {
                        Map<Value, Affine> matched = matches.computeIfAbsent(induction, key -> new HashMap<>());
                        Affine affine = matchAffine(index, induction, loop, matched);
                        if (affine == null || affine.scale() == 0 || affine.scale() == 1) continue;
                        Recurrence recurrence = new Recurrence(induction, affine);
                        rewrites.computeIfAbsent(recurrence, key -> new ArrayList<>()).add(new IndexUse(gep, i));
                        break;
                    }
                }
            }
        }
        for (var rewrite : rewrites.entrySet()) {
            PhiInst index = createRecurrence(loop, latch, rewrite.getKey());
            for (IndexUse use : rewrite.getValue()) use.gep().setOperand(use.index(), index);
        }
        return !rewrites.isEmpty();
    }

    private static List<Induction> findInductions(Loop loop, BasicBlock latch, DominatorTree dominators) {
        List<Induction> result = new ArrayList<>();
        for (Instruction instruction : loop.header().instructions()) {
            if (!(instruction instanceof PhiInst phi)) break;
            if (phi.type() != I32 || phi.operandCount() != 2) continue;

            Value initial = null;
            Instruction next = null;
            for (int i = 0; i < phi.operandCount(); i++) {
                BasicBlock from = phi.incomingBlock(i);
                Value value = phi.operand(i);
                if (from == loop.preheader()) initial = value;
                if (from == latch && value instanceof Instruction definition) next = definition;
            }
            if (initial == null || next == null || !loop.members().contains(next.parent())
                    || !availableAtEnd(initial, loop.preheader(), dominators)
                    || !availableAtEnd(next, latch, dominators)) continue;

            Integer step = inductionStep(phi, next);
            if (step != null && step != 0) result.add(new Induction(phi, initial, next, step));
        }
        return result;
    }

    private static Integer inductionStep(PhiInst phi, Instruction next) {
        if (next.operandCount() != 2) return null;
        if (next.opcode() == ADD) {
            if (next.operand(0) == phi) return integerConstant(next.operand(1));
            if (next.operand(1) == phi) return integerConstant(next.operand(0));
        }
        if (next.opcode() == SUB && next.operand(0) == phi) {
            Integer amount = integerConstant(next.operand(1));
            return amount == null ? null : -amount;
        }
        return null;
    }

    private static boolean availableAtEnd(Value value, BasicBlock block, DominatorTree dominators) {
        return !(value instanceof Instruction definition) || dominators.dominates(definition.parent(), block);
    }

    private static Affine matchAffine(Value root, Induction induction, Loop loop, Map<Value, Affine> matched) {
        Deque<Value> pending = new ArrayDeque<>();
        pending.push(root);
        while (!pending.isEmpty()) {
            Value value = pending.peek();
            if (matched.containsKey(value)) {
                pending.pop();
                continue;
            }
            Integer constant = integerConstant(value);
            if (value == induction.phi()) {
                matched.put(value, new Affine(1, 0));
            } else if (constant != null) {
                matched.put(value, new Affine(0, constant));
            } else if (!(value instanceof Instruction instruction) || instruction == induction.next()
                    || instruction.type() != I32 || !loop.members().contains(instruction.parent())
                    || (instruction.opcode() != ADD && instruction.opcode() != SUB && instruction.opcode() != MUL)) {
                matched.put(value, null);
            } else {
                Value left = instruction.operand(0);
                Value right = instruction.operand(1);
                if (!matched.containsKey(left)) {
                    pending.push(left);
                } else if (!matched.containsKey(right)) {
                    pending.push(right);
                } else {
                    matched.put(value, combine(instruction.opcode(), matched.get(left), matched.get(right)));
                }
            }
        }
        return matched.get(root);
    }

    private static Affine combine(Instruction.Opcode opcode, Affine left, Affine right) {
        if (left == null || right == null) return null;
        // Java int arithmetic matches the low 32 bits of the unflagged LLVM i32 operations.
        return switch (opcode) {
            case ADD -> new Affine(left.scale() + right.scale(), left.offset() + right.offset());
            case SUB -> new Affine(left.scale() - right.scale(), left.offset() - right.offset());
            case MUL -> {
                if (left.scale() != 0 && right.scale() != 0) yield null;
                yield new Affine(left.scale() * right.offset() + right.scale() * left.offset(),
                        left.offset() * right.offset());
            }
            default -> null;
        };
    }

    private static PhiInst createRecurrence(Loop loop, BasicBlock latch, Recurrence recurrence) {
        Induction induction = recurrence.induction();
        Affine affine = recurrence.affine();
        IRBuilder builder = new IRBuilder(loop.header().function());
        builder.positionBefore(loop.preheader().terminator());
        Value initial = induction.initial();
        Integer constant = integerConstant(initial);
        Value start;
        if (constant != null) {
            start = i32(constant * affine.scale() + affine.offset());
        } else {
            Value product = builder.createBinary(MUL, initial, i32(affine.scale()));
            start = affine.offset() == 0 ? product : builder.createBinary(ADD, product, i32(affine.offset()));
        }

        builder.positionAtEnd(loop.header());
        PhiInst index = builder.createPhi(I32);
        index.addIncoming(loop.preheader(), start);
        builder.positionBefore(latch.terminator());
        int stride = induction.step() * affine.scale();
        Value next = stride == 0 ? index : builder.createBinary(ADD, index, i32(stride));
        index.addIncoming(latch, next);
        return index;
    }

    private static Integer integerConstant(Value value) {
        if (value instanceof ConstantInt constant && value.type() == I32) return constant.value();
        if (value instanceof ZeroInitializer && value.type() == I32) return 0;
        return null;
    }

    private record Induction(PhiInst phi, Value initial, Instruction next, int step) {}
    private record Affine(int scale, int offset) {}
    private record Recurrence(Induction induction, Affine affine) {}
    private record IndexUse(Instruction.Gep gep, int index) {}
}
