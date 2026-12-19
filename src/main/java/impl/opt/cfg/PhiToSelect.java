package impl.opt.cfg;

import impl.analysis.CFGraph;
import impl.analysis.DominatorTree;
import impl.ir.BasicBlock;
import impl.ir.ConstantInt;
import impl.ir.IRBuilder;
import impl.ir.IREditor;
import impl.ir.Instruction;
import impl.ir.PhiInst;
import impl.ir.Value;

import java.util.List;

import static impl.ir.IRType.Scalar.I32;

/** Folds branches that choose between integer values with short, safe arithmetic arms. */
final class PhiToSelect {
    private PhiToSelect() {}

    static boolean fold(BasicBlock block, CFGraph cfg) {
        if (!(block.terminator() instanceof Instruction.Branch branch) || branch.operandCount() != 1) {
            return false;
        }
        BasicBlock trueTarget = branch.targets().get(0);
        BasicBlock falseTarget = branch.targets().get(1);
        if (trueTarget == falseTarget) return false;

        BasicBlock join = followArm(block, trueTarget, cfg);
        if (join == block || join == block.function().entry() || join != followArm(block, falseTarget, cfg)) {
            return false;
        }
        BasicBlock truePredecessor = join == trueTarget ? block : trueTarget;
        BasicBlock falsePredecessor = join == falseTarget ? block : falseTarget;
        List<BasicBlock> predecessors = cfg.predecessors(join);
        if (predecessors.size() != 2 || !predecessors.containsAll(List.of(truePredecessor, falsePredecessor))) {
            return false;
        }

        List<Instruction> instructions = join.instructions();
        // Keep the transform to one select so replacing a branch does not inflate register pressure.
        if (instructions.size() < 2 || !(instructions.get(0) instanceof PhiInst phi)
                || instructions.get(1) instanceof PhiInst || phi.type() != I32 || phi.operandCount() != 2) {
            return false;
        }
        int trueIndex = phi.incomingBlock(0) == truePredecessor ? 0 : 1;
        int falseIndex = 1 - trueIndex;
        if (phi.incomingBlock(trueIndex) != truePredecessor || phi.incomingBlock(falseIndex) != falsePredecessor) {
            return false;
        }

        Value ifTrue = phi.operand(trueIndex);
        Value ifFalse = phi.operand(falseIndex);
        DominatorTree tree = new DominatorTree(cfg);
        if (!availableIn(ifTrue, block, truePredecessor, tree)
                || !availableIn(ifFalse, block, falsePredecessor, tree)) return false;
        // Both arms are now unconditional. Never speculate memory, calls or unsafe division.
        for (BasicBlock arm : List.of(truePredecessor, falsePredecessor)) {
            if (arm == block) continue;
            for (Instruction inst : List.copyOf(arm.instructions())) {
                if (!inst.isTerminator()) IREditor.moveBefore(inst, branch);
            }
        }

        IRBuilder builder = new IRBuilder(block.function());
        builder.positionBefore(branch);
        Value selected = builder.createSelect(branch.operand(0), ifTrue, ifFalse);
        phi.replaceAllUsesWith(selected);
        phi.eraseFromParent();
        branch.eraseFromParent();
        builder.positionAtEnd(block);
        builder.createBr(join);
        IREditor.deleteUnreachable(block.function());
        return true;
    }

    private static BasicBlock followArm(BasicBlock source, BasicBlock target, CFGraph cfg) {
        if (target == source || target == source.function().entry()) return target;
        if (target.instructions().size() <= 4 && cfg.predecessors(target).equals(List.of(source))
                && target.terminator() instanceof Instruction.Branch jump && jump.operandCount() == 0) {
            for (Instruction inst : target.instructions()) {
                if (inst == jump) break;
                if (Boolean.getBoolean("spl.disableIfConversion")) return target;
                switch (inst.opcode()) {
                    case ADD, SUB, MUL, ZEXT, ICMP, SELECT, AND -> { }
                    case SDIV, SREM -> {
                        if (!(inst.operand(1) instanceof ConstantInt c) || c.value() <= 1) return target;
                    }
                    default -> { return target; }
                }
            }
            return jump.targets().get(0);
        }
        return target;
    }

    private static boolean availableIn(Value value, BasicBlock block, BasicBlock arm, DominatorTree tree) {
        return !(value instanceof Instruction definition) || definition.parent() == arm
                || tree.dominates(definition.parent(), block);
    }
}
