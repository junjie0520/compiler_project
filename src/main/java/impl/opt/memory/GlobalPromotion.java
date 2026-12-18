package impl.opt.memory;

import impl.analysis.CFGraph;
import impl.analysis.Mem2Reg;
import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.GlobalVariable;
import impl.ir.IRBuilder;
import impl.ir.IRModule;
import impl.ir.IRType;
import impl.ir.Instruction;
import impl.ir.Use;
import impl.opt.call.CallGraph;
import impl.opt.call.SideEffectAnalysis;

import java.util.ArrayList;
import java.util.List;

/** Promotes a function-local view of an i32 global when calls cannot observe or change it. */
public final class GlobalPromotion {
    public boolean run(IRModule module) {
        if (module.globals().stream().noneMatch(global -> global.storedType() == IRType.Scalar.I32)) return false;
        CallGraph calls = new CallGraph(module);
        SideEffectAnalysis effects = SideEffectAnalysis.analyze(module, calls);
        boolean changed = false;
        for (Function function : module.functions()) {
            if (function.isDeclaration() || calls.isRecursive(function)
                    || function.parameters().stream().anyMatch(parameter -> parameter.type() == IRType.Scalar.PTR)) {
                continue;
            }
            CFGraph cfg = new CFGraph(function);
            for (GlobalVariable global : module.globals()) {
                if (global.storedType() == IRType.Scalar.I32) {
                    changed |= promote(function, global, cfg, calls.callSites(function), effects);
                }
            }
        }
        return changed;
    }

    private boolean promote(Function function, GlobalVariable global, CFGraph cfg,
                            List<Instruction.Call> calls, SideEffectAnalysis effects) {
        List<Use> snapshot = new ArrayList<>();
        boolean writes = false;
        for (Use use : global.uses()) {
            Instruction user = use.user();
            boolean load = user.opcode() == Instruction.Opcode.LOAD && use.index() == 0;
            boolean store = user.opcode() == Instruction.Opcode.STORE && use.index() == 1;
            if (!load && !store) return false;
            if (user.parent().function() != function) continue;
            if (!cfg.isReachable(user.parent())) return false;
            snapshot.add(use);
            writes |= store;
        }
        if (snapshot.isEmpty()) return false;

        for (Instruction.Call call : calls) {
            SideEffectAnalysis.Effects summary = effects.atCall(call);
            if (summary.unknownMemory() || summary.writes().contains(global)
                    || (writes && summary.reads().contains(global))) return false;
        }

        List<Instruction> returns = new ArrayList<>();
        if (writes) {
            for (BasicBlock block : function.blocks()) {
                Instruction terminator = block.terminator();
                if (terminator != null && terminator.opcode() == Instruction.Opcode.RET) {
                    if (!cfg.isReachable(block)) return false;
                    returns.add(terminator);
                }
            }
            if (returns.isEmpty()) return false;
        }

        BasicBlock entry = function.entry();
        Instruction anchor = firstNonPhi(entry);
        IRBuilder builder = new IRBuilder(function);
        if (anchor != null) builder.positionBefore(anchor);
        else builder.positionAtEnd(entry);

        if (!writes) {
            Instruction initial = builder.createLoad(IRType.Scalar.I32, global);
            for (Use use : snapshot) {
                Instruction load = use.user();
                load.replaceAllUsesWith(initial);
                load.eraseFromParent();
            }
            return true;
        }

        Instruction.Alloca slot = builder.createAlloca(IRType.Scalar.I32);
        List<Instruction> added = new ArrayList<>();
        added.add(slot);
        Instruction initial = builder.createLoad(IRType.Scalar.I32, global);
        added.add(initial);
        added.add(builder.createStore(initial, slot));
        for (Use use : snapshot) use.user().setOperand(use.index(), slot);

        for (Instruction ret : returns) {
            builder.positionBefore(ret);
            Instruction last = builder.createLoad(IRType.Scalar.I32, slot);
            added.add(last);
            added.add(builder.createStore(last, global));
        }

        if (new Mem2Reg().run(slot)) {
            if (initial.uses().isEmpty()) initial.eraseFromParent();
            return true;
        }
        for (Use use : snapshot) use.user().setOperand(use.index(), global);
        for (int i = added.size() - 1; i >= 0; i--) added.get(i).eraseFromParent();
        return false;
    }

    private static Instruction firstNonPhi(BasicBlock block) {
        for (Instruction instruction : block.instructions()) {
            if (instruction.opcode() != Instruction.Opcode.PHI) return instruction;
        }
        return null;
    }
}
