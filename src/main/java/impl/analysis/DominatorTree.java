package impl.analysis;

import impl.ir.BasicBlock;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class DominatorTree {
    private final Map<BasicBlock, BasicBlock> idom = new HashMap<>();
    private final Map<BasicBlock, List<BasicBlock>> children = new HashMap<>();

    public DominatorTree(CFGraph cfg) {
        // CFGraph records the entry first in its DFS discovery order.
        BasicBlock entry = cfg.reachableBlocks().get(0);
        List<BasicBlock> order = reversePostOrder(cfg, entry);
        Map<BasicBlock, Integer> rank = new HashMap<>();
        Map<BasicBlock, List<BasicBlock>> predecessors = new HashMap<>();
        for (int i = 0; i < order.size(); i++) {
            BasicBlock block = order.get(i);
            rank.put(block, i);
            predecessors.put(block, cfg.predecessors(block));
        }

        // The self-parent makes the entry a usable endpoint during the iteration.
        idom.put(entry, entry);
        boolean changed;
        do {
            changed = false;
            for (int i = 1; i < order.size(); i++) {
                BasicBlock block = order.get(i);
                BasicBlock candidate = null;
                for (BasicBlock predecessor : predecessors.get(block)) {
                    // An unreachable predecessor never gets an idom.
                    if (!idom.containsKey(predecessor)) continue;
                    candidate = candidate == null ? predecessor : intersect(candidate, predecessor, rank);
                }
                if (candidate != null && candidate != idom.get(block)) {
                    idom.put(block, candidate);
                    changed = true;
                }
            }
        } while (changed);

        // Public queries treat the entry as a root with no parent.
        idom.put(entry, null);
        for (int i = 1; i < order.size(); i++) {
            BasicBlock block = order.get(i);
            children.computeIfAbsent(idom.get(block), parent -> new ArrayList<>()).add(block);
        }
        children.replaceAll((parent, blocks) -> List.copyOf(blocks));
    }

    /** Returns null for the entry and for blocks outside the reachable tree. */
    public BasicBlock immediateDominator(BasicBlock block) {
        return idom.get(block);
    }

    public List<BasicBlock> children(BasicBlock block) {
        return children.getOrDefault(block, List.of());
    }

    /** Tests reflexive dominance for reachable blocks. */
    public boolean dominates(BasicBlock a, BasicBlock b) {
        if (!idom.containsKey(a)) return false;
        for (BasicBlock block = b; block != null; block = idom.get(block)) {
            if (block == a) return true;
        }
        return false;
    }

    private BasicBlock intersect(BasicBlock a, BasicBlock b, Map<BasicBlock, Integer> rank) {
        // Each idom step moves to a smaller reverse-postorder rank.
        while (a != b) {
            if (rank.get(a) > rank.get(b)) {
                a = idom.get(a);
            } else {
                b = idom.get(b);
            }
        }
        return a;
    }

    private static List<BasicBlock> reversePostOrder(CFGraph cfg, BasicBlock entry) {
        List<BasicBlock> order = new ArrayList<>();
        Set<BasicBlock> visited = new HashSet<>();
        Deque<DfsFrame> pending = new ArrayDeque<>();
        visited.add(entry);
        pending.push(new DfsFrame(entry, cfg.successors(entry).iterator()));
        while (!pending.isEmpty()) {
            DfsFrame frame = pending.peek();
            if (frame.successors().hasNext()) {
                BasicBlock successor = frame.successors().next();
                if (visited.add(successor)) {
                    pending.push(new DfsFrame(successor, cfg.successors(successor).iterator()));
                }
            } else {
                order.add(pending.pop().block());
            }
        }
        Collections.reverse(order);
        return order;
    }

    private record DfsFrame(BasicBlock block, Iterator<BasicBlock> successors) {}
}
