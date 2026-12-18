package impl.opt.call;

import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.IRBuilder;
import impl.ir.IREditor;
import impl.ir.IRModule;
import impl.ir.IRType;
import impl.ir.Instruction;
import impl.ir.PhiInst;
import impl.ir.Use;
import impl.ir.Value;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Converts direct tail recursion over i32 parameters into a loop with parameter phis. */
public final class TailRecursion {
    public boolean run(IRModule module) {
        CallGraph callGraph = new CallGraph(module);
        boolean changed = false;
        for (Function function : module.functions()) {
            if (function.isDeclaration()) continue;
            if (!eligible(function, callGraph)) continue;
            if (rewrite(function)) changed = true;
        }
        return changed;
    }

    private static boolean eligible(Function function, CallGraph callGraph) {
        if (!callGraph.isRecursive(function)) return false;
        Set<Function> component = callGraph.recursiveComponent(function);
        if (component.size() != 1 || !component.contains(function)) return false;
        if (function.returnType() != IRType.Scalar.I32) return false;
        for (Function.Parameter parameter : function.parameters()) {
            if (parameter.type() != IRType.Scalar.I32) return false;
        }
        BasicBlock entry = function.entry();
        for (Instruction instruction : entry.instructions()) {
            if (instruction.opcode() == Instruction.Opcode.PHI) return false;
            if (instruction.opcode() == Instruction.Opcode.ALLOCA) return false;
            // Reject an entry block that itself contains a self-call; splitting it would
            // create a header that immediately branches back to itself.
            if (instruction.opcode() == Instruction.Opcode.CALL) {
                Instruction.Call call = (Instruction.Call) instruction;
                if (call.callee() == function) return false;
            }
        }
        // Every self-call in the function must be a tail call.
        List<Instruction.Call> tailCalls = new ArrayList<>();
        for (BasicBlock block : function.blocks()) {
            for (Instruction instruction : block.instructions()) {
                if (instruction.opcode() != Instruction.Opcode.CALL) continue;
                Instruction.Call call = (Instruction.Call) instruction;
                if (call.callee() != function) continue;
                if (!isTailCall(call)) return false;
                tailCalls.add(call);
            }
        }
        return !tailCalls.isEmpty();
    }

    private static boolean isTailCall(Instruction.Call call) {
        if (call.uses().size() != 1) return false;
        Use use = call.uses().iterator().next();
        if (use.index() != 0) return false;
        Instruction user = use.user();
        if (user.opcode() != Instruction.Opcode.RET) return false;
        return user.parent() == call.parent()
                && call.parent().terminator() == user;
    }

    private static boolean rewrite(Function function) {
        BasicBlock entry = function.entry();
        Instruction first = firstNonPhi(entry);
        if (first == null) return false;

        List<Function.Parameter> parameters = function.parameters();
        List<List<Use>> parameterUses = new ArrayList<>();
        for (Function.Parameter parameter : parameters) {
            parameterUses.add(List.copyOf(parameter.uses()));
        }

        BasicBlock header = IREditor.splitBefore(first, "tail.header");

        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(header);
        List<PhiInst> phis = new ArrayList<>();
        for (int i = 0; i < parameters.size(); i++) {
            phis.add(builder.createPhi(IRType.Scalar.I32));
        }
        for (int i = 0; i < parameters.size(); i++) {
            PhiInst phi = phis.get(i);
            for (Use use : parameterUses.get(i)) {
                use.user().setOperand(use.index(), phi);
            }
        }
        for (int i = 0; i < parameters.size(); i++) {
            phis.get(i).addIncoming(entry, parameters.get(i));
        }

        boolean changed = false;
        for (BasicBlock block : List.copyOf(function.blocks())) {
            if (block == entry) continue;
            Instruction.Call call = findTailCallInBlock(block, function);
            if (call == null) continue;

            List<Value> arguments = new ArrayList<>();
            for (int i = 0; i < call.operandCount(); i++) {
                arguments.add(call.operand(i));
            }
            Instruction terminator = block.terminator();
            terminator.eraseFromParent();
            call.eraseFromParent();
            IRBuilder blockBuilder = new IRBuilder(function);
            blockBuilder.positionAtEnd(block);
            blockBuilder.createBr(header);
            for (int i = 0; i < phis.size(); i++) {
                phis.get(i).addIncoming(block, arguments.get(i));
            }
            changed = true;
        }
        return changed;
    }

    private static Instruction.Call findTailCallInBlock(BasicBlock block, Function function) {
        Instruction terminator = block.terminator();
        if (terminator == null || terminator.opcode() != Instruction.Opcode.RET) return null;
        if (terminator.operandCount() != 1) return null;
        Value returned = terminator.operand(0);
        if (!(returned instanceof Instruction.Call call)) return null;
        if (call.callee() != function) return null;
        if (call.parent() != block) return null;
        if (!isTailCall(call)) return null;
        return call;
    }

    private static Instruction firstNonPhi(BasicBlock block) {
        for (Instruction instruction : block.instructions()) {
            if (instruction.opcode() != Instruction.Opcode.PHI) return instruction;
        }
        return null;
    }
}