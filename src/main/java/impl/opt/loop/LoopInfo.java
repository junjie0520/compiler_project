package impl.opt.loop;

import impl.analysis.CFGraph;
import impl.analysis.DominatorTree;
import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.Instruction;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Read-only natural-loop analysis. Rebuild after editing the function's CFG. */
public final class LoopInfo {
    /** Slot is the index in the source branch's targets list. */
    public record Edge(BasicBlock from, int slot, BasicBlock to) {}

    /**
     * Entry edges include unreachable predecessors for later Phi repair.
     * Return blocks include returns reached through non-header exits before rejoining a header exit.
     */
    public record Loop(BasicBlock header, Set<BasicBlock> members, List<Edge> backEdges,
                       List<Edge> entries, List<Edge> exits, BasicBlock preheader,
                       Set<BasicBlock> returnBlocks) {
        public Loop {
            members = Collections.unmodifiableSet(new LinkedHashSet<>(members));
            backEdges = List.copyOf(backEdges);
            entries = List.copyOf(entries);
            exits = List.copyOf(exits);
            returnBlocks = Collections.unmodifiableSet(new LinkedHashSet<>(returnBlocks));
        }

        public boolean hasEarlyReturn() {
            return !returnBlocks.isEmpty();
        }
    }

    private final List<Loop> loops;
    private final Map<BasicBlock, Loop> parents = new HashMap<>();

    public LoopInfo(Function function) {
        if (function.isDeclaration()) {
            loops = List.of();
            return;
        }

        CFGraph cfg = new CFGraph(function);
        DominatorTree dominators = new DominatorTree(cfg);
        Map<BasicBlock, List<Edge>> incoming = new HashMap<>();
        Map<BasicBlock, List<Edge>> outgoing = new HashMap<>();
        Map<BasicBlock, List<Edge>> backEdges = new LinkedHashMap<>();
        for (BasicBlock from : function.blocks()) {
            List<BasicBlock> targets = cfg.successors(from);
            for (int slot = 0; slot < targets.size(); slot++) {
                BasicBlock to = targets.get(slot);
                Edge edge = new Edge(from, slot, to);
                outgoing.computeIfAbsent(from, block -> new ArrayList<>()).add(edge);
                incoming.computeIfAbsent(to, block -> new ArrayList<>()).add(edge);
                if (dominators.dominates(to, from)) {
                    backEdges.computeIfAbsent(to, block -> new ArrayList<>()).add(edge);
                }
            }
        }

        List<Loop> candidates = new ArrayList<>();
        for (var entry : backEdges.entrySet()) {
            Loop candidate = buildLoop(entry.getKey(), entry.getValue(), cfg, dominators, incoming, outgoing);
            if (candidate != null) candidates.add(candidate);
        }

        Set<BasicBlock> overlapping = overlappingHeaders(candidates);
        candidates.removeIf(loop -> overlapping.contains(loop.header()));
        candidates.sort(Comparator.comparingInt(loop -> loop.members().size()));
        for (int i = 0; i < candidates.size(); i++) {
            Loop inner = candidates.get(i);
            for (int j = i + 1; j < candidates.size(); j++) {
                Loop outer = candidates.get(j);
                if (strictlyContains(outer, inner)) {
                    parents.put(inner.header(), outer);
                    break;
                }
            }
        }
        loops = List.copyOf(candidates);
    }

    /** Returns loops in an order that places each inner loop before its parent. */
    public List<Loop> loops() {
        return loops;
    }

    /** Returns the nearest enclosing loop, or null for an outermost loop. */
    public Loop parentOf(Loop loop) {
        return parents.get(loop.header());
    }

    private static Loop buildLoop(BasicBlock header, List<Edge> backEdges, CFGraph cfg,
                                  DominatorTree dominators, Map<BasicBlock, List<Edge>> incoming,
                                  Map<BasicBlock, List<Edge>> outgoing) {
        Set<BasicBlock> members = new LinkedHashSet<>();
        Deque<BasicBlock> pending = new ArrayDeque<>();
        members.add(header);
        for (Edge edge : backEdges) {
            if (members.add(edge.from())) pending.addLast(edge.from());
        }
        // The header is already visited. Never walk its predecessors into the rest of the function.
        while (!pending.isEmpty()) {
            for (Edge edge : incoming.getOrDefault(pending.removeFirst(), List.of())) {
                if (cfg.isReachable(edge.from()) && members.add(edge.from())) pending.addLast(edge.from());
            }
        }

        List<Edge> entries = new ArrayList<>();
        List<Edge> exits = new ArrayList<>();
        Set<BasicBlock> returns = new LinkedHashSet<>();
        for (BasicBlock member : members) {
            if (!dominators.dominates(header, member)) return null;
            for (Edge edge : incoming.getOrDefault(member, List.of())) {
                if (members.contains(edge.from())) continue;
                if (member != header) return null;
                entries.add(edge);
            }
            for (Edge edge : outgoing.getOrDefault(member, List.of())) {
                if (!members.contains(edge.to())) exits.add(edge);
            }
            if (isReturnBlock(member)) returns.add(member);
        }

        BasicBlock preheader = null;
        if (entries.size() == 1) {
            BasicBlock predecessor = entries.get(0).from();
            if (predecessor.terminator() instanceof Instruction.Branch branch && branch.operandCount() == 0) {
                preheader = predecessor;
            }
        }
        collectEarlyReturns(header, members, exits, outgoing, returns);
        return new Loop(header, members, backEdges, entries, exits, preheader, returns);
    }

    private static void collectEarlyReturns(BasicBlock header, Set<BasicBlock> members, List<Edge> exits,
                                            Map<BasicBlock, List<Edge>> outgoing, Set<BasicBlock> returns) {
        // A return arm often cannot reach the latch, so it is outside the natural-loop member set.
        // Follow non-header exits until they rejoin a header exit or enter the loop again.
        Set<BasicBlock> visited = new HashSet<>(members);
        for (Edge edge : exits) {
            if (edge.from() == header) visited.add(edge.to());
        }
        Deque<BasicBlock> pending = new ArrayDeque<>();
        for (Edge edge : exits) {
            if (visited.add(edge.to())) pending.addLast(edge.to());
        }
        while (!pending.isEmpty()) {
            BasicBlock block = pending.removeFirst();
            if (isReturnBlock(block)) returns.add(block);
            for (Edge edge : outgoing.getOrDefault(block, List.of())) {
                if (visited.add(edge.to())) pending.addLast(edge.to());
            }
        }
    }

    private static boolean isReturnBlock(BasicBlock block) {
        Instruction terminator = block.terminator();
        return terminator != null && terminator.opcode() == Instruction.Opcode.RET;
    }

    private static Set<BasicBlock> overlappingHeaders(List<Loop> loops) {
        Set<BasicBlock> overlapping = new HashSet<>();
        for (int i = 0; i < loops.size(); i++) {
            Loop a = loops.get(i);
            for (int j = i + 1; j < loops.size(); j++) {
                Loop b = loops.get(j);
                if (!Collections.disjoint(a.members(), b.members())
                        && !strictlyContains(a, b) && !strictlyContains(b, a)) {
                    overlapping.add(a.header());
                    overlapping.add(b.header());
                }
            }
        }
        return overlapping;
    }

    private static boolean strictlyContains(Loop outer, Loop inner) {
        return outer.members().size() > inner.members().size() && outer.members().containsAll(inner.members());
    }
}
