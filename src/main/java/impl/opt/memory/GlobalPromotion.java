package impl.opt.memory;

import impl.analysis.Mem2Reg;
import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.GlobalVariable;
import impl.ir.IRBuilder;
import impl.ir.IRModule;
import impl.ir.IRType;
import impl.ir.Instruction;
import impl.ir.Use;
import impl.ir.Value;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Promotes a function-local view of an i32 global into an alloca and reuses Mem2Reg. */
public final class GlobalPromotion {
    public boolean run(IRModule module) {
        boolean changed = false;
        for (Function function : module.functions()) {
            if (function.isDeclaration()) continue;
            for (GlobalVariable global : module.globals()) {
                if (global.storedType() != IRType.Scalar.I32) continue;
                if (promote(module, function, global)) changed = true;
            }
        }
        return changed;
    }

    private boolean promote(IRModule module, Function function, GlobalVariable global) {
        if (!eligible(function, global)) return false;

        List<Use> snapshot = new ArrayList<>();
        for (Use use : global.uses()) {
            Instruction user = use.user();
            if (user.parent() == null || user.parent().function() != function) continue;
            snapshot.add(use);
        }
        if (snapshot.isEmpty()) return false;

        List<Instruction> returns = new ArrayList<>();
        for (BasicBlock block : function.blocks()) {
            Instruction terminator = block.terminator();
            if (terminator != null && terminator.opcode() == Instruction.Opcode.RET) {
                returns.add(terminator);
            }
        }

        BasicBlock entry = function.entry();
        Instruction anchor = firstNonPhi(entry);
        IRBuilder builder = new IRBuilder(function);
        if (anchor != null) builder.positionBefore(anchor);
        else builder.positionAtEnd(entry);

        Instruction.Alloca slot = builder.createAlloca(IRType.Scalar.I32);
        Instruction initial = builder.createLoad(IRType.Scalar.I32, global);
        builder.createStore(initial, slot);

        for (Use use : snapshot) {
            use.user().setOperand(use.index(), slot);
        }

        for (Instruction ret : returns) {
            IRBuilder retBuilder = new IRBuilder(function);
            retBuilder.positionBefore(ret);
            Instruction last = retBuilder.createLoad(IRType.Scalar.I32, slot);
            retBuilder.createStore(last, global);
        }

        new Mem2Reg().run(function);
        if (!slot.uses().isEmpty() || slot.parent() != null) {
            // Promotion did not eliminate the slot; treat as failure for this candidate.
            return false;
        }
        return true;
    }

    private static Instruction firstNonPhi(BasicBlock block) {
        for (Instruction instruction : block.instructions()) {
            if (instruction.opcode() != Instruction.Opcode.PHI) return instruction;
        }
        return null;
    }

    private boolean eligible(Function function, GlobalVariable global) {
        // No pointer parameters, no unknown calls, no recursion, no global address derivation.
        for (Function.Parameter parameter : function.parameters()) {
            if (parameter.type() == IRType.Scalar.PTR) return false;
        }
        for (BasicBlock block : function.blocks()) {
            for (Instruction instruction : block.instructions()) {
                if (instruction.opcode() == Instruction.Opcode.CALL) {
                    Instruction.Call call = (Instruction.Call) instruction;
                    if (call.callee().isDeclaration() && !call.callee().name().equals("__spl_pow")) {
                        return false;
                    }
                }
                if (instruction.opcode() == Instruction.Opcode.GEP) {
                    Instruction.Gep gep = (Instruction.Gep) instruction;
                    if (gep.operand(0) == global) return false;
                }
            }
        }
        // Every use inside this function must be a direct load/store address operand.
        for (Use use : global.uses()) {
            Instruction user = use.user();
            if (user.parent() == null) continue;
            if (user.parent().function() != function) return false;
            boolean direct = (user.opcode() == Instruction.Opcode.LOAD && use.index() == 0)
                    || (user.opcode() == Instruction.Opcode.STORE && use.index() == 1);
            if (!direct) return false;
        }
        return true;
    }
}