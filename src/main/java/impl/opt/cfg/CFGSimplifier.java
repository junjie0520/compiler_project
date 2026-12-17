package impl.opt.cfg;

import impl.analysis.CFGraph;
import impl.analysis.DominatorTree;
import impl.ir.BasicBlock;
import impl.ir.ConstantInt;
import impl.ir.Function;
import impl.ir.IRBuilder;
import impl.ir.IREditor;
import impl.ir.IRModule;
import impl.ir.Instruction;
import impl.ir.PhiInst;
import impl.ir.Use;
import impl.ir.Value;
import impl.ir.ZeroInitializer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class CFGSimplifier {

    public CFGSimplifier() {}

    CFGSimplifier(CFGraph cfg){
        BasicBlock entry = cfg.reachableBlocks().get(0);
        
    }

    public boolean run(IRModule module) {
        boolean changed = false;
        for (Function function : module.functions()) {
            if (function.isDeclaration()) continue;
            changed |= IREditor.deleteUnreachable(function);
            while (simplifyRound(function)) changed = true;
        }
        return changed;
    }

    private boolean simplifyRound(Function function) {
        CFGraph cfg = new CFGraph(function);
        List<BasicBlock> blocks = cfg.reachableBlocks();

        for (BasicBlock block : blocks) {
            Instruction before = block.terminator();
            foldSameTarget(block);
            if (block.terminator() != before) return true;
            foldConstBranch(block);
            if (block.terminator() != before) return true;
        }

        boolean phisSimplified = false;
        for (BasicBlock block : blocks) {
            phisSimplified |= simplifyTrivialPhis(block, cfg);
        }

        // Phi-only edits leave the CFG valid. Edge and block edits end this round immediately.
        for (BasicBlock block : blocks) {
            if (bypassEmptyJumpBlock(block, cfg)) return true;
            if (block.terminator() instanceof Instruction.Branch branch && branch.operandCount() == 0) {
                BasicBlock successor = branch.targets().get(0);
                if (successor != block && cfg.predecessors(successor).equals(List.of(block))
                        && mergeLinearBlocks(block)) return true;
            }
        }
        return phisSimplified;
    }

    void foldConstBranch(BasicBlock block){
        Instruction terminator = block.terminator();
        if (terminator instanceof Instruction.Branch br && br.operandCount() == 1) {
            BasicBlock trueTarget = br.targets().get(0);
            BasicBlock falseTarget = br.targets().get(1);
            if (trueTarget == falseTarget) return;
            Boolean isTrue = constantCondition(br.operand(0));
            if (isTrue == null) return;
            replaceConditionalBranch(br, isTrue ? trueTarget : falseTarget, isTrue ? falseTarget : trueTarget);
            IREditor.deleteUnreachable(block.function());
        }
    }

    void foldSameTarget(BasicBlock block) {
        if (block.terminator() instanceof Instruction.Branch branch && branch.operandCount() == 1) {
            BasicBlock target = branch.targets().get(0);
            if (target == branch.targets().get(1)) {
                replaceConditionalBranch(branch, target, target);
            }
        }
    }

    /** Tries to replace every incoming edge to an empty jump block with an edge to its target. */
    public boolean bypassEmptyJumpBlock(BasicBlock block) {
        return bypassEmptyJumpBlock(block, null);
    }

    private boolean bypassEmptyJumpBlock(BasicBlock block, CFGraph cfg) {
        if (block.instructions().size() != 1 || block == block.function().entry()
                || !(block.terminator() instanceof Instruction.Branch jump) || jump.operandCount() != 0) {
            return false;
        }
        BasicBlock target = jump.targets().get(0);
        if (target == block) return false;

        if (cfg == null) cfg = new CFGraph(block.function());
        if (!cfg.isReachable(block)) return false;
        Set<BasicBlock> predecessors = new LinkedHashSet<>(cfg.predecessors(block));
        List<EdgeSlot> redirects = new ArrayList<>();
        for (BasicBlock predecessor : predecessors) {
            Instruction.Branch branch = (Instruction.Branch) predecessor.terminator();
            for (int slot = 0; slot < branch.targets().size(); slot++) {
                if (branch.targets().get(slot) == block) redirects.add(new EdgeSlot(predecessor, slot));
            }
        }

        Map<BasicBlock, Integer> targetEdges = new LinkedHashMap<>();
        for (BasicBlock predecessor : cfg.predecessors(target)) {
            targetEdges.merge(predecessor, 1, Integer::sum);
        }
        Map<PhiInst, Value> incoming = new LinkedHashMap<>();
        for (Instruction instruction : target.instructions()) {
            if (!(instruction instanceof PhiInst phi)) break;
            Value throughJump = null;
            Map<BasicBlock, Integer> inputEdges = new LinkedHashMap<>();
            for (int i = 0; i < phi.operandCount(); i++) {
                BasicBlock predecessor = phi.incomingBlock(i);
                inputEdges.merge(predecessor, 1, Integer::sum);
                if (predecessor == block) throughJump = phi.operand(i);
            }
            if (throughJump == null || !inputEdges.equals(targetEdges)) return false;

            // A predecessor may already reach the target directly with a different value.
            for (int i = 0; i < phi.operandCount(); i++) {
                if (predecessors.contains(phi.incomingBlock(i))
                        && !IREditor.samePhiValue(phi.operand(i), throughJump)) {
                    return false;
                }
            }
            incoming.put(phi, throughJump);
        }

        for (EdgeSlot edge : redirects) {
            IREditor.redirectEdge(edge.from(), edge.slot(), target, incoming);
        }
        return IREditor.deleteUnreachable(block.function());
    }

    private record EdgeSlot(BasicBlock from, int slot) {}

    /** Tries to merge the sole successor of an unconditional branch into this block. */
    public boolean mergeLinearBlocks(BasicBlock block) {
        if (!(block.terminator() instanceof Instruction.Branch branch) || branch.operandCount() != 0) {
            return false;
        }
        return IREditor.mergeIntoPredecessor(block, branch.targets().get(0));
    }

    /** Replaces reachable Phis in this block that have a single available non-self value. */
    public boolean simplifyTrivialPhis(BasicBlock block) {
        return simplifyTrivialPhis(block, null);
    }

    private boolean simplifyTrivialPhis(BasicBlock block, CFGraph cfg) {
        Deque<PhiInst> pending = new ArrayDeque<>();
        for (Instruction instruction : block.instructions()) {
            if (!(instruction instanceof PhiInst phi)) break;
            pending.addLast(phi);
        }
        if (pending.isEmpty()) return false;

        if (cfg == null) cfg = new CFGraph(block.function());
        if (!cfg.isReachable(block)) return false;
        DominatorTree tree = null;
        Set<PhiInst> queued = new HashSet<>(pending);
        boolean changed = false;
        while (!pending.isEmpty()) {
            PhiInst phi = pending.removeFirst();
            queued.remove(phi);
            Value replacement = trivialPhiValue(phi);
            if (replacement == null) continue;
            if (replacement instanceof Instruction definition) {
                BasicBlock definitionBlock = definition.parent();
                if (definitionBlock == block) {
                    // Only other Phis are available at the entry of this block.
                    if (!(definition instanceof PhiInst)) continue;
                } else {
                    if (tree == null) tree = new DominatorTree(cfg);
                    if (!tree.dominates(definitionBlock, block)) continue;
                }
            }

            for (Use use : phi.uses()) {
                if (use.user() instanceof PhiInst user && user != phi && user.parent() == block
                        && queued.add(user)) {
                    pending.addLast(user);
                }
            }
            phi.replaceAllUsesWith(replacement);
            phi.eraseFromParent();
            changed = true;
        }
        return changed;
    }

    private static Value trivialPhiValue(PhiInst phi) {
        Value replacement = null;
        for (int i = 0; i < phi.operandCount(); i++) {
            Value value = phi.operand(i);
            if (value == phi) continue;
            if (replacement == null) replacement = value;
            else if (!IREditor.samePhiValue(replacement, value)) return null;
        }
        return replacement;
    }

    private static void replaceConditionalBranch(Instruction.Branch branch, BasicBlock kept, BasicBlock removed) {
        BasicBlock block = branch.parent();
        Map<PhiInst, Integer> removals = new LinkedHashMap<>();
        for (Instruction instruction : removed.instructions()) {
            if (!(instruction instanceof PhiInst phi)) break;
            int index = 0;
            while (index < phi.operandCount() && phi.incomingBlock(index) != block) index++;
            if (index == phi.operandCount()) {
                throw new IllegalStateException("phi is missing an input for the removed edge");
            }
            removals.put(phi, index);
        }

        IRBuilder builder = new IRBuilder(block.function());
        builder.positionAtEnd(block);
        branch.eraseFromParent();
        builder.createBr(kept);
        removals.forEach(PhiInst::removeIncoming);
    }

    private static Boolean constantCondition(Value condition) {
        Integer direct = integerConstant(condition);
        if (direct != null) return direct != 0;
        if (condition instanceof Instruction.Compare comparison) {
            Integer left = integerConstant(comparison.operand(0));
            Integer right = integerConstant(comparison.operand(1));
            if (left == null || right == null) return null;
            int order = Integer.compare(left, right);
            return switch (comparison.predicate()) {
                case EQ -> order == 0;
                case NE -> order != 0;
                case SLT -> order < 0;
                case SLE -> order <= 0;
                case SGT -> order > 0;
                case SGE -> order >= 0;
                default -> null;
            };
        }
        return null;
    }

    private static Integer integerConstant(Value value) {
        if (value instanceof ConstantInt constant) return constant.value();
        if (value instanceof ZeroInitializer) return 0;
        return null;
    }
}
