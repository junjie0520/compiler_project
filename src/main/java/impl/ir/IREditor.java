package impl.ir;

import impl.analysis.CFGraph;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Operations for editing existing IR instructions and blocks. */
public final class IREditor {
    private IREditor() {}
    /**
     * Moves a non-Phi, non-terminator instruction before an anchor in the same function.
     * The caller is responsible for preserving dominance and execution semantics.
     */
    public static void moveBefore(Instruction inst, Instruction anchor) {
        inst.requireParent();
        anchor.requireParent();
        BasicBlock source = inst.parent();
        BasicBlock target = anchor.parent();
        if (source.function() != target.function()) {
            throw new IllegalArgumentException("cannot move an instruction to a different function");
        }
        if (inst.opcode() == Instruction.Opcode.PHI || inst.isTerminator()) {
            throw new IllegalArgumentException("cannot move a phi or terminator");
        }

        int sourceIndex = source.checkedAnchorIndex(inst);
        int targetIndex = target.checkedAnchorIndex(anchor);
        if (source == target) {
            if (sourceIndex == targetIndex || sourceIndex + 1 == targetIndex) return;
            // Removing an earlier instruction shifts the anchor one position left.
            if (sourceIndex < targetIndex) targetIndex--;
        }
        inst.moveTo(target, targetIndex);
    }

    /** Moves the suffix starting at at into a new block and branches to it from the original block. */
    public static BasicBlock splitBefore(Instruction at, String hint) {
        at.requireParent();
        BasicBlock source = at.parent();
        int splitIndex = source.checkedAnchorIndex(at);
        Instruction terminator = source.terminator();
        if (terminator == null) {
            throw new IllegalStateException("cannot split a block without a terminator");
        }

        List<PhiPredecessorUpdate> phiUpdates = new ArrayList<>();
        if (terminator instanceof Instruction.Branch branch) {
            List<BasicBlock> targets = branch.targets();
            BasicBlock first = targets.get(0);
            BasicBlock second = targets.size() == 2 ? targets.get(1) : null;
            if (first == second) {
                collectPhiUpdates(source, first, 2, phiUpdates);
            } else {
                collectPhiUpdates(source, first, 1, phiUpdates);
                if (second != null) collectPhiUpdates(source, second, 1, phiUpdates);
            }
        }

        Function function = source.function();
        BasicBlock continuation = function.addBlock(hint);
        source.moveSuffixTo(splitIndex, continuation);
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(source);
        builder.createBr(continuation);
        for (PhiPredecessorUpdate update : phiUpdates) {
            update.phi().replaceIncomingBlock(update.index(), continuation);
        }
        return continuation;
    }

    private static void collectPhiUpdates(BasicBlock source, BasicBlock target, int expectedInputs,
                                          List<PhiPredecessorUpdate> phiUpdates) {
        for (Instruction instruction : target.instructions()) {
            if (!(instruction instanceof PhiInst phi)) break;
            int inputsFromSource = 0;
            for (int i = 0; i < phi.operandCount(); i++) {
                if (phi.incomingBlock(i) == source) {
                    phiUpdates.add(new PhiPredecessorUpdate(phi, i));
                    inputsFromSource++;
                }
            }
            if (inputsFromSource != expectedInputs) {
                throw new IllegalStateException("phi inputs do not match outgoing edges");
            }
        }
    }

    private record PhiPredecessorUpdate(PhiInst phi, int index) {}

    /** Appends a single-predecessor successor to its predecessor and repairs the outgoing Phi edges. */
    public static boolean mergeIntoPredecessor(BasicBlock predecessor, BasicBlock successor) {
        if (!(predecessor.terminator() instanceof Instruction.Branch jump)
                || jump.operandCount() != 0 || jump.targets().get(0) != successor) {
            return false;
        }
        Function function = predecessor.function();
        Instruction terminator = successor.terminator();
        if (successor == predecessor || successor == function.entry() || terminator == null) return false;

        CFGraph cfg = new CFGraph(function);
        if (!cfg.isReachable(predecessor) || !cfg.predecessors(successor).equals(List.of(predecessor))) {
            return false;
        }

        Map<PhiInst, Value> replacements = new LinkedHashMap<>();
        for (Instruction instruction : successor.instructions()) {
            if (!(instruction instanceof PhiInst phi)) break;
            if (phi.operandCount() != 1 || phi.incomingBlock(0) != predecessor) return false;
            Value value = phi.operand(0);
            // A value supplied on the incoming edge must already be available before the successor.
            if (value instanceof Instruction definition && definition.parent() == successor) return false;
            replacements.put(phi, value);
        }

        List<PhiPredecessorUpdate> phiUpdates = new ArrayList<>();
        if (terminator instanceof Instruction.Branch branch) {
            Map<BasicBlock, Integer> outgoingEdges = new LinkedHashMap<>();
            for (BasicBlock target : branch.targets()) outgoingEdges.merge(target, 1, Integer::sum);
            for (var edge : outgoingEdges.entrySet()) {
                collectPhiUpdates(successor, edge.getKey(), edge.getValue(), phiUpdates);
            }
        }

        replacements.forEach(PhiInst::replaceAllUsesWith);
        for (PhiInst phi : replacements.keySet()) phi.eraseFromParent();
        jump.eraseFromParent();
        successor.moveSuffixTo(0, predecessor);
        for (PhiPredecessorUpdate update : phiUpdates) {
            update.phi().replaceIncomingBlock(update.index(), predecessor);
        }
        function.removeEmptyBlocks(Set.of(successor));
        return true;
    }

    /**
     * Redirects one branch edge and updates the affected Phi inputs.
     * The caller supplies one value per Phi in the new target and ensures it dominates the new edge.
     */
    public static void redirectEdge(BasicBlock from, int slot, BasicBlock to, Map<PhiInst, Value> incoming) {
        if (!(from.terminator() instanceof Instruction.Branch branch)) {
            throw new IllegalArgumentException("source block must end in a branch");
        }
        List<BasicBlock> targets = new ArrayList<>(branch.targets());
        if (slot < 0 || slot >= targets.size()) {
            throw new IllegalArgumentException("branch target slot out of range");
        }
        if (from.function() != to.function()) {
            throw new IllegalArgumentException("cannot redirect an edge to a different function");
        }
        BasicBlock oldTarget = targets.get(slot);
        if (oldTarget == to) return;

        int removedOccurrence = 0;
        int oldEdgeCount = 0;
        int newEdgeCount = 0;
        for (int i = 0; i < targets.size(); i++) {
            BasicBlock target = targets.get(i);
            if (target == oldTarget) {
                oldEdgeCount++;
                if (i < slot) removedOccurrence++;
            } else if (target == to) {
                newEdgeCount++;
            }
        }

        List<PhiPredecessorUpdate> removals = new ArrayList<>();
        for (Instruction instruction : oldTarget.instructions()) {
            if (!(instruction instanceof PhiInst phi)) break;
            List<Integer> indices = incomingIndices(phi, from, oldEdgeCount);
            removals.add(new PhiPredecessorUpdate(phi, indices.get(removedOccurrence)));
        }

        Map<PhiInst, Value> additions = new LinkedHashMap<>();
        for (Instruction instruction : to.instructions()) {
            if (!(instruction instanceof PhiInst phi)) break;
            Value value = incoming.get(phi);
            if (value == null || !phi.type().equals(value.type())) {
                throw new IllegalArgumentException("missing or incorrectly typed value for target phi");
            }
            phi.checkOperand(value);
            for (int index : incomingIndices(phi, from, newEdgeCount)) {
                if (!samePhiValue(phi.operand(index), value)) {
                    throw new IllegalArgumentException("parallel phi inputs from the same block must agree");
                }
            }
            additions.put(phi, value);
        }
        if (additions.size() != incoming.size()) {
            throw new IllegalArgumentException("incoming map contains a phi outside the new target");
        }

        Value condition = branch.operandCount() == 0 ? null : branch.operand(0);
        targets.set(slot, to);
        branch.eraseFromParent();
        IRBuilder builder = new IRBuilder(from.function());
        builder.positionAtEnd(from);
        if (condition == null) {
            builder.createBr(targets.get(0));
        } else {
            builder.createCondBr(condition, targets.get(0), targets.get(1));
        }
        for (PhiPredecessorUpdate removal : removals) {
            removal.phi().removeIncoming(removal.index());
        }
        additions.forEach((phi, value) -> phi.addIncoming(from, value));
    }

    private static List<Integer> incomingIndices(PhiInst phi, BasicBlock from, int edgeCount) {
        List<Integer> indices = new ArrayList<>(edgeCount);
        for (int i = 0; i < phi.operandCount(); i++) {
            if (phi.incomingBlock(i) == from) indices.add(i);
        }
        if (indices.size() != edgeCount) {
            throw new IllegalStateException("phi inputs do not match outgoing edges");
        }
        return indices;
    }

    /** Tests whether two values can be used on parallel Phi edges from one block. */
    public static boolean samePhiValue(Value a, Value b) {
        if (a == b) return true;
        if (!a.type().equals(b.type())) return false;
        if (a instanceof ConstantInt left && b instanceof ConstantInt right) {
            return left.value() == right.value();
        }
        return isZeroConstant(a) && isZeroConstant(b);
    }

    private static boolean isZeroConstant(Value value) {
        return value instanceof ZeroInitializer || value instanceof ConstantInt integer && integer.value() == 0;
    }

    /** Removes entry-unreachable blocks and repairs the surviving Phi inputs. */
    public static boolean deleteUnreachable(Function function) {
        if (function.isDeclaration()) return false;
        CFGraph cfg = new CFGraph(function);
        Set<BasicBlock> dead = new LinkedHashSet<>();
        for (BasicBlock block : function.blocks()) {
            if (!cfg.isReachable(block)) dead.add(block);
        }
        if (dead.isEmpty()) return false;

        List<Instruction> deadInstructions = new ArrayList<>();
        for (BasicBlock block : dead) deadInstructions.addAll(block.instructions());
        for (Instruction instruction : deadInstructions) {
            for (Use use : instruction.uses()) {
                Instruction user = use.user();
                if (dead.contains(user.parent())) continue;
                if (user instanceof PhiInst phi && dead.contains(phi.incomingBlock(use.index()))) continue;
                throw new IllegalStateException("unreachable definition used on a surviving path");
            }
        }

        List<PhiPredecessorUpdate> removals = unreachablePhiInputs(cfg, dead);
        for (PhiPredecessorUpdate removal : removals) {
            removal.phi().removeIncoming(removal.index());
        }

        // Disconnect the whole dead region before erasing definitions. Dead Phis may form cycles.
        for (Instruction instruction : deadInstructions) {
            for (int i = instruction.operandCount() - 1; i >= 0; i--) {
                if (instruction instanceof PhiInst phi) {
                    phi.removeIncoming(i);
                } else {
                    instruction.removeOperand(i);
                }
            }
        }
        for (Instruction instruction : deadInstructions) instruction.eraseFromParent();
        function.removeEmptyBlocks(dead);
        return true;
    }

    private static List<PhiPredecessorUpdate> unreachablePhiInputs(CFGraph cfg, Set<BasicBlock> dead) {
        List<PhiPredecessorUpdate> removals = new ArrayList<>();
        for (BasicBlock block : cfg.reachableBlocks()) {
            if (block.instructions().isEmpty() || !(block.instructions().get(0) instanceof PhiInst)) continue;
            Map<BasicBlock, Integer> liveEdges = new HashMap<>();
            for (BasicBlock predecessor : cfg.predecessors(block)) {
                if (!dead.contains(predecessor)) liveEdges.merge(predecessor, 1, Integer::sum);
            }
            for (Instruction instruction : block.instructions()) {
                if (!(instruction instanceof PhiInst phi)) break;
                Map<BasicBlock, Integer> liveInputs = new HashMap<>();
                // Descending input indexes remain valid as earlier removals are applied.
                for (int i = phi.operandCount() - 1; i >= 0; i--) {
                    BasicBlock predecessor = phi.incomingBlock(i);
                    if (dead.contains(predecessor)) {
                        removals.add(new PhiPredecessorUpdate(phi, i));
                    } else {
                        liveInputs.merge(predecessor, 1, Integer::sum);
                    }
                }
                if (liveInputs.isEmpty() || !liveInputs.equals(liveEdges)) {
                    throw new IllegalStateException("surviving phi inputs do not match reachable predecessors");
                }
            }
        }
        return removals;
    }
}
