package impl.analysis;

import impl.ir.BasicBlock;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Computes dominance frontiers using the dominator tree of the given CFG. */
public final class DominanceFrontier {
    private final Map<BasicBlock, Set<BasicBlock>> frontiers = new HashMap<>();

    public DominanceFrontier(CFGraph cfg, DominatorTree dominatorTree) {
        for (BasicBlock block : cfg.reachableBlocks()) {
            BasicBlock stop = dominatorTree.immediateDominator(block);
            for (BasicBlock predecessor : cfg.predecessors(block)) {
                if (!cfg.isReachable(predecessor)) continue;

                for (BasicBlock runner = predecessor; runner != null && runner != stop;
                     runner = dominatorTree.immediateDominator(runner)) {
                    Set<BasicBlock> frontier = frontiers.computeIfAbsent(runner, key -> new LinkedHashSet<>());
                    // An earlier predecessor already walked the rest of this path.
                    if (!frontier.add(block)) break;
                }
            }
        }
        frontiers.replaceAll((block, frontier) -> Collections.unmodifiableSet(frontier));
    }

    /** Returns the frontier, or an empty set for an unreachable block or a block with no frontier. */
    public Set<BasicBlock> frontierOf(BasicBlock block) {
        return frontiers.getOrDefault(block, Set.of());
    }
}
