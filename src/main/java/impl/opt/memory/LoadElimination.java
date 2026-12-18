package impl.opt.memory;

import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.IRModule;
import impl.ir.Instruction;
import impl.opt.call.CallGraph;
import impl.opt.call.SideEffectAnalysis;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/** Forwards stored values and removes redundant loads within each basic block. */
public final class LoadElimination {
    /** Framework entry: rebuild analysis on each run. */
    public boolean run(IRModule module) {
        CallGraph callGraph = new CallGraph(module);
        SideEffectAnalysis effects = SideEffectAnalysis.analyze(module, callGraph);
        return run(module, effects);
    }

    public boolean run(IRModule module, SideEffectAnalysis effects) {
        boolean changed = false;
        AliasAnalysis alias = new AliasAnalysis();
        for (Function function : module.functions()) {
            if (function.isDeclaration()) continue;
            for (BasicBlock block : function.blocks()) {
                changed |= processBlock(block, module, alias, effects);
            }
        }
        return changed;
    }

    private boolean processBlock(BasicBlock block, IRModule module,
                                 AliasAnalysis alias, SideEffectAnalysis effects) {
        boolean changed = false;
        List<Available> available = new ArrayList<>();

        for (Instruction instruction : List.copyOf(block.instructions())) {
            switch (instruction.opcode()) {
                case STORE -> {
                    AddressKey key = AddressKey.of(instruction.operand(1), instruction.operand(0).type());
                    removeOverlapping(available, key, alias, module);
                    available.add(new Available(key, instruction.operand(0)));
                }
                case LOAD -> {
                    AddressKey key = AddressKey.of(instruction.operand(0), instruction.type());
                    Available match = findMust(available, key, alias, module);
                    if (match != null) {
                        instruction.replaceAllUsesWith(match.value);
                        instruction.eraseFromParent();
                        changed = true;
                    } else {
                        available.add(new Available(key, instruction));
                    }
                }
                case CALL -> {
                    Instruction.Call call = (Instruction.Call) instruction;
                    SideEffectAnalysis.Effects callEffects = effects.atCall(call);
                    if (callEffects.io() || callEffects.unknownMemory()
                            || !callEffects.writes().isEmpty()
                            || !callEffects.writtenArgs().isEmpty()) {
                        available.clear();
                    }
                }
                default -> {
                    // GEP, PHI, BR, RET, ALLOCA, pure arithmetic do not invalidate memory values.
                }
            }
        }
        return changed;
    }

    private static void removeOverlapping(List<Available> available, AddressKey key,
                                          AliasAnalysis alias, IRModule module) {
        Iterator<Available> it = available.iterator();
        while (it.hasNext()) {
            if (alias.alias(key, it.next().key, module) != AliasAnalysis.Relation.NO) {
                it.remove();
            }
        }
    }

    private static Available findMust(List<Available> available, AddressKey key,
                                      AliasAnalysis alias, IRModule module) {
        for (Available candidate : available) {
            if (alias.alias(key, candidate.key, module) == AliasAnalysis.Relation.MUST) {
                return candidate;
            }
        }
        return null;
    }

    private record Available(AddressKey key, impl.ir.Value value) {}
}