package impl.analysis;

import impl.ir.BasicBlock;
import impl.ir.ConstantInt;
import impl.ir.Function;
import impl.ir.IRBuilder;
import impl.ir.IRModule;
import impl.ir.Instruction;
import impl.ir.PhiInst;
import impl.ir.Use;
import impl.ir.Value;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static impl.ir.IRType.Scalar.I32;
import static impl.ir.Instruction.Opcode.LOAD;
import static impl.ir.Instruction.Opcode.STORE;

/** Promotes directly accessed, definitely initialized entry-block i32 slots to SSA. */
public final class Mem2Reg {
    public void run(IRModule module) {
        for (Function function : module.functions()) run(function);
    }

    public boolean run(Function function) {
        if (function.isDeclaration()) return false;
        BasicBlock entry = function.entry();
        List<Instruction.Alloca> allocations = new ArrayList<>();
        for (Instruction instruction : entry.instructions()) {
            if (instruction instanceof Instruction.Alloca alloca && alloca.allocatedType() == I32) {
                allocations.add(alloca);
            }
        }
        return promote(function, allocations);
    }

    /** Tries to promote just one entry slot. Failure leaves the function untouched. */
    public boolean run(Instruction.Alloca allocation) {
        BasicBlock block = allocation.parent();
        if (block == null || block != block.function().entry() || allocation.allocatedType() != I32) return false;
        return promote(block.function(), List.of(allocation));
    }

    private static boolean promote(Function function, List<Instruction.Alloca> allocations) {
        if (allocations.isEmpty()) return false;

        BasicBlock entry = function.entry();
        CFGraph cfg = new CFGraph(function);
        Map<Instruction, Slot> accesses = new LinkedHashMap<>();
        List<Slot> slots = new ArrayList<>();
        for (Instruction.Alloca alloca : allocations) {
            if (!canPromote(alloca, cfg)) continue;
            Slot slot = new Slot(alloca);
            slots.add(slot);
            for (Use use : alloca.uses()) accesses.put(use.user(), slot);
        }
        if (slots.isEmpty()) return false;

        // Scan in instruction order to distinguish a read before the first store in a block.
        for (BasicBlock block : cfg.reachableBlocks()) {
            for (Instruction instruction : block.instructions()) {
                Slot slot = accesses.get(instruction);
                if (slot == null) continue;
                if (instruction.opcode() == STORE) {
                    slot.definitions.add(block);
                } else if (!slot.definitions.contains(block)) {
                    slot.loadsBeforeStore.add(block);
                }
            }
        }

        DominatorTree tree = new DominatorTree(cfg);
        DominanceFrontier frontier = new DominanceFrontier(cfg, tree);
        slots.removeIf(slot -> !planPhis(slot, entry, cfg, frontier));
        slots.removeIf(slot -> slot.phiBlocks.stream()
                .anyMatch(header -> hasStoreFreeBackEdge(slot, header, cfg, tree))
                && (Boolean.getBoolean("spl.disableAccumulator") || !isNestedAccumulator(slot, entry, cfg)));
        if (slots.isEmpty()) return false;
        Set<Slot> promoted = new HashSet<>(slots);
        accesses.values().removeIf(slot -> !promoted.contains(slot));

        Map<BasicBlock, List<PhiDefinition>> phis = new HashMap<>();
        IRBuilder builder = new IRBuilder(function);
        for (Slot slot : slots) {
            for (BasicBlock block : slot.phiBlocks) {
                builder.positionAtEnd(block);
                PhiInst phi = builder.createPhi(I32);
                phis.computeIfAbsent(block, key -> new ArrayList<>()).add(new PhiDefinition(slot, phi));
            }
        }

        rename(entry, cfg, tree, accesses, phis);
        for (Instruction access : accesses.keySet()) access.eraseFromParent();
        for (Slot slot : slots) slot.alloca.eraseFromParent();
        return true;
    }

    private static boolean canPromote(Instruction.Alloca alloca, CFGraph cfg) {
        for (Use use : alloca.uses()) {
            Instruction instruction = use.user();
            boolean directLoad = instruction.opcode() == LOAD && use.index() == 0 && instruction.type() == I32;
            boolean directStore = instruction.opcode() == STORE && use.index() == 1
                    && instruction.operand(0).type() == I32;
            if ((!directLoad && !directStore) || !cfg.isReachable(instruction.parent())) return false;
        }
        return true;
    }

    private static boolean planPhis(Slot slot, BasicBlock entry, CFGraph cfg, DominanceFrontier frontier) {
        Set<BasicBlock> liveIn = new HashSet<>(slot.loadsBeforeStore);
        Deque<BasicBlock> pending = new ArrayDeque<>(slot.loadsBeforeStore);
        while (!pending.isEmpty()) {
            for (BasicBlock predecessor : cfg.predecessors(pending.removeFirst())) {
                if (cfg.isReachable(predecessor) && !slot.definitions.contains(predecessor)
                        && liveIn.add(predecessor)) {
                    pending.addLast(predecessor);
                }
            }
        }

        // A value live at entry can be read along a path with no initializing store.
        if (liveIn.contains(entry)) return false;

        pending.addAll(slot.definitions);
        while (!pending.isEmpty()) {
            for (BasicBlock block : frontier.frontierOf(pending.removeFirst())) {
                if (!liveIn.contains(block) || !slot.phiBlocks.add(block)) continue;
                for (BasicBlock predecessor : cfg.predecessors(block)) {
                    // LLVM requires a Phi input even for an unreachable incoming edge.
                    if (!cfg.isReachable(predecessor)) return false;
                }
                if (!slot.definitions.contains(block)) pending.addLast(block);
            }
        }
        return true;
    }

    // A skipped inner loop creates a store-free path in the outer loop. Allow it only
    // for a single unconditional read/update block in a straight-line counted loop.
    private static boolean isNestedAccumulator(Slot slot, BasicBlock entry, CFGraph cfg) {
        if (slot.definitions.size() != 2 || !slot.definitions.contains(entry)) return false;
        for (BasicBlock body : slot.definitions) {
            if (body == entry || !slot.loadsBeforeStore.contains(body)) continue;
            if (cfg.predecessors(body).size() != 1 || cfg.successors(body).size() != 1) return false;
            BasicBlock header = cfg.predecessors(body).get(0);
            if (cfg.successors(body).get(0) != header || !slot.phiBlocks.contains(header)
                    || cfg.predecessors(header).size() != 2) return false;
            // Avoid extra outer-loop copies for unknown or very short inner trips.
            return header.terminator() instanceof Instruction.Branch br && br.operandCount() == 1
                    && br.targets().get(0) == body && br.operand(0) instanceof Instruction.Compare test
                    && test.predicate() == Instruction.Predicate.SLT
                    && test.operand(1) instanceof ConstantInt bound && bound.value() > 8;
        }
        return false;
    }

    private static boolean hasStoreFreeBackEdge(Slot slot, BasicBlock header, CFGraph cfg, DominatorTree tree) {
        if (slot.definitions.contains(header)) return false;

        // At -O0, a loop Phi can copy an unchanged value through stack slots on each iteration.
        // Start at the sources of back edges and look for a path to the header without a store.
        Deque<BasicBlock> pending = new ArrayDeque<>();
        Set<BasicBlock> visited = new HashSet<>();
        for (BasicBlock predecessor : cfg.predecessors(header)) {
            if (tree.dominates(header, predecessor) && visited.add(predecessor)) {
                pending.addLast(predecessor);
            }
        }
        while (!pending.isEmpty()) {
            BasicBlock block = pending.removeFirst();
            if (block == header) return true;
            if (slot.definitions.contains(block)) continue;
            // A reachable predecessor of a dominated block is also dominated until we hit the header.
            for (BasicBlock predecessor : cfg.predecessors(block)) {
                if (cfg.isReachable(predecessor) && visited.add(predecessor)) {
                    pending.addLast(predecessor);
                }
            }
        }
        return false;
    }

    private static void rename(BasicBlock entry, CFGraph cfg, DominatorTree tree,
                               Map<Instruction, Slot> accesses, Map<BasicBlock, List<PhiDefinition>> phis) {
        Deque<RenameFrame> pending = new ArrayDeque<>();
        List<DefinitionChange> changes = new ArrayList<>();
        pending.push(new RenameFrame(entry, -1));

        while (!pending.isEmpty()) {
            RenameFrame frame = pending.pop();
            BasicBlock block = frame.block();
            if (frame.restoreAt() >= 0) {
                while (changes.size() > frame.restoreAt()) {
                    DefinitionChange change = changes.remove(changes.size() - 1);
                    change.slot().current = change.previous();
                }
                continue;
            }

            // Restore this block's definitions after all of its dominator-tree children.
            pending.push(new RenameFrame(block, changes.size()));
            for (PhiDefinition definition : phis.getOrDefault(block, List.of())) {
                define(definition.slot(), definition.phi(), changes);
            }
            for (Instruction instruction : block.instructions()) {
                Slot slot = accesses.get(instruction);
                if (slot == null) continue;
                if (instruction.opcode() == STORE) {
                    define(slot, instruction.operand(0), changes);
                } else {
                    instruction.replaceAllUsesWith(slot.currentValue());
                }
            }

            // Phi inputs are indexed by CFG edges, including repeated edges from one block.
            for (BasicBlock successor : cfg.successors(block)) {
                for (PhiDefinition definition : phis.getOrDefault(successor, List.of())) {
                    definition.phi().addIncoming(block, definition.slot().currentValue());
                }
            }
            List<BasicBlock> children = tree.children(block);
            for (int i = children.size() - 1; i >= 0; i--) {
                pending.push(new RenameFrame(children.get(i), -1));
            }
        }
    }

    private static void define(Slot slot, Value value, List<DefinitionChange> changes) {
        changes.add(new DefinitionChange(slot, slot.current));
        slot.current = value;
    }

    private static final class Slot {
        final Instruction.Alloca alloca;
        final Set<BasicBlock> definitions = new LinkedHashSet<>();
        final Set<BasicBlock> loadsBeforeStore = new LinkedHashSet<>();
        final Set<BasicBlock> phiBlocks = new LinkedHashSet<>();
        Value current;

        Slot(Instruction.Alloca alloca) {
            this.alloca = alloca;
        }

        Value currentValue() {
            if (current == null) throw new IllegalStateException("missing SSA definition for promoted slot");
            return current;
        }
    }

    private record PhiDefinition(Slot slot, PhiInst phi) {}
    private record DefinitionChange(Slot slot, Value previous) {}
    private record RenameFrame(BasicBlock block, int restoreAt) {}
}
