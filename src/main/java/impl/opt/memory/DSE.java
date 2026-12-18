package impl.opt.memory;

import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.IRModule;
import impl.ir.Instruction;
import impl.ir.Value;

import java.util.ArrayList;
import java.util.List;

/** Removes stores whose value is completely overwritten before any possible read. */
public final class DSE {
    public boolean run(IRModule module) {
        boolean changed = false;
        AliasAnalysis alias = new AliasAnalysis();
        for (Function function : module.functions()) {
            if (function.isDeclaration()) continue;
            for (BasicBlock block : function.blocks()) {
                changed |= processBlock(block, module, alias);
            }
        }
        return changed;
    }

    private boolean processBlock(BasicBlock block, IRModule module, AliasAnalysis alias) {
        boolean changed = false;
        List<Covered> covered = new ArrayList<>();
        List<Instruction> snapshot = List.copyOf(block.instructions());

        for (int i = snapshot.size() - 1; i >= 0; i--) {
            Instruction instruction = snapshot.get(i);
            switch (instruction.opcode()) {
                case LOAD -> {
                    AddressKey key = AddressKey.of(instruction.operand(0), instruction.type());
                    removeMayAlias(covered, key, alias, module);
                }
                case STORE -> {
                    AddressKey key = AddressKey.of(instruction.operand(1), instruction.operand(0).type());
                    if (coveredBySameWidth(covered, key, alias, module)) {
                        if (instruction.uses().isEmpty()) {
                            instruction.eraseFromParent();
                            changed = true;
                        }
                    } else {
                        covered.add(new Covered(key));
                    }
                }
                case CALL -> covered.clear();
                default -> {
                    // Non-memory operations are barriers only when they can observe or write memory.
                }
            }
        }
        return changed;
    }

    private static void removeMayAlias(List<Covered> covered, AddressKey key,
                                       AliasAnalysis alias, IRModule module) {
        covered.removeIf(c -> alias.alias(key, c.key, module) != AliasAnalysis.Relation.NO);
    }

    private static boolean coveredBySameWidth(List<Covered> covered, AddressKey key,
                                              AliasAnalysis alias, IRModule module) {
        for (Covered c : covered) {
            if (alias.alias(key, c.key, module) == AliasAnalysis.Relation.MUST) {
                return true;
            }
        }
        return false;
    }

    private record Covered(AddressKey key) {}
}