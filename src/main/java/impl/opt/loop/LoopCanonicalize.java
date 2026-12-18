package impl.opt.loop;

import impl.analysis.CFGraph;
import impl.analysis.DominatorTree;
import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.IRBuilder;
import impl.ir.IREditor;
import impl.ir.IRModule;
import impl.ir.Instruction;
import impl.ir.PhiInst;
import impl.ir.Value;
import impl.opt.loop.LoopInfo.Edge;
import impl.opt.loop.LoopInfo.Loop;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Gives each supported natural loop a dedicated preheader. */
public final class LoopCanonicalize {
    public boolean run(IRModule module) {
        boolean changed = false;
        for (Function function : module.functions()) {
            if (function.isDeclaration()) continue;
            while (addOnePreheader(function)) changed = true;
        }
        return changed;
    }

    private static boolean addOnePreheader(Function function) {
        CFGraph cfg = null;
        DominatorTree dominators = null;
        for (Loop loop : new LoopInfo(function).loops()) {
            if (loop.preheader() != null || loop.entries().isEmpty()) continue;
            if (cfg == null) cfg = new CFGraph(function);
            if (!allEntriesReachable(loop, cfg)) continue;
            if (dominators == null) dominators = new DominatorTree(cfg);

            List<PhiInputs> inputs = collectPhiInputs(loop, dominators);
            if (inputs == null) continue;
            insertPreheader(function, loop, inputs);
            return true;
        }
        return false;
    }

    private static boolean allEntriesReachable(Loop loop, CFGraph cfg) {
        for (Edge edge : loop.entries()) {
            if (!cfg.isReachable(edge.from())) return false;
        }
        return true;
    }

    private static List<PhiInputs> collectPhiInputs(Loop loop, DominatorTree dominators) {
        Map<BasicBlock, Integer> edges = new HashMap<>();
        for (Edge edge : loop.entries()) edges.merge(edge.from(), 1, Integer::sum);
        for (Edge edge : loop.backEdges()) edges.merge(edge.from(), 1, Integer::sum);

        List<PhiInputs> inputs = new ArrayList<>();
        for (Instruction instruction : loop.header().instructions()) {
            if (!(instruction instanceof PhiInst phi)) break;
            Map<BasicBlock, Integer> counts = new HashMap<>();
            Map<BasicBlock, Value> values = new HashMap<>();
            for (int i = 0; i < phi.operandCount(); i++) {
                BasicBlock predecessor = phi.incomingBlock(i);
                Value value = phi.operand(i);
                counts.merge(predecessor, 1, Integer::sum);
                Value previous = values.putIfAbsent(predecessor, value);
                if (previous != null && !IREditor.samePhiValue(previous, value)) return null;
            }
            if (!counts.equals(edges)) return null;

            List<Value> entryValues = new ArrayList<>();
            for (Edge edge : loop.entries()) {
                Value value = values.get(edge.from());
                if (value instanceof Instruction definition && !dominators.dominates(definition.parent(), edge.from())) {
                    return null;
                }
                entryValues.add(value);
            }
            inputs.add(new PhiInputs(phi, entryValues));
        }
        return inputs;
    }

    private static void insertPreheader(Function function, Loop loop, List<PhiInputs> inputs) {
        BasicBlock preheader = function.addBlock(loop.header().nameHint() + ".preheader");
        // Redirect each edge before adding preheader Phis. The old header loses only its external inputs.
        for (Edge edge : loop.entries()) {
            IREditor.redirectEdge(edge.from(), edge.slot(), preheader, Map.of());
        }

        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(preheader);
        for (PhiInputs input : inputs) {
            List<Value> values = input.entryValues();
            Value initial = values.get(0);
            if (!allEqual(values)) {
                PhiInst merge = builder.createPhi(input.phi().type());
                for (int i = 0; i < values.size(); i++) {
                    merge.addIncoming(loop.entries().get(i).from(), values.get(i));
                }
                initial = merge;
            }
            input.phi().addIncoming(preheader, initial);
        }
        builder.createBr(loop.header());
    }

    private static boolean allEqual(List<Value> values) {
        Value first = values.get(0);
        for (int i = 1; i < values.size(); i++) {
            if (!IREditor.samePhiValue(first, values.get(i))) return false;
        }
        return true;
    }

    private record PhiInputs(PhiInst phi, List<Value> entryValues) {}
}
