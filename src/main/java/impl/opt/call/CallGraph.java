package impl.opt.call;

import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.IRModule;
import impl.ir.Instruction;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Call sites, callers, and recursive strongly connected components. */
public final class CallGraph {
    private final Map<Function, Set<Function>> callees = new LinkedHashMap<>();
    private final Map<Function, Set<Function>> callers = new LinkedHashMap<>();
    private final Map<Function, List<Instruction.Call>> callSites = new LinkedHashMap<>();
    private final Map<Function, Set<Function>> recursiveComponents = new HashMap<>();
    private final Set<Function> recursive = new HashSet<>();

    public CallGraph(IRModule module) {
        for (Function function : module.functions()) {
            if (function.isDeclaration()) continue;
            callees.put(function, new LinkedHashSet<>());
            callers.put(function, new LinkedHashSet<>());
            callSites.put(function, new ArrayList<>());
        }
        for (Function function : module.functions()) {
            if (function.isDeclaration()) continue;
            for (BasicBlock block : function.blocks()) {
                for (Instruction instruction : block.instructions()) {
                    if (instruction.opcode() != Instruction.Opcode.CALL) continue;
                    Instruction.Call call = (Instruction.Call) instruction;
                    Function callee = call.callee();
                    callSites.get(function).add(call);
                    if (callees.containsKey(callee)) {
                        callees.get(function).add(callee);
                        callers.get(callee).add(function);
                    }
                }
            }
        }
        computeRecursiveComponents();
    }

    private void computeRecursiveComponents() {
        // Tarjan SCC over defined functions; declarations are excluded from the graph.
        Map<Function, Integer> index = new HashMap<>();
        Map<Function, Integer> low = new HashMap<>();
        Deque<Function> stack = new ArrayDeque<>();
        Set<Function> onStack = new HashSet<>();
        int[] nextIndex = {0};

        for (Function function : callees.keySet()) {
            if (!index.containsKey(function)) {
                strongConnect(function, index, low, stack, onStack, nextIndex);
            }
        }
    }

    private void strongConnect(Function v, Map<Function, Integer> index, Map<Function, Integer> low,
                               Deque<Function> stack, Set<Function> onStack, int[] nextIndex) {
        index.put(v, nextIndex[0]);
        low.put(v, nextIndex[0]);
        nextIndex[0]++;
        stack.push(v);
        onStack.add(v);

        for (Function w : callees.getOrDefault(v, Set.of())) {
            if (!index.containsKey(w)) {
                strongConnect(w, index, low, stack, onStack, nextIndex);
                low.put(v, Math.min(low.get(v), low.get(w)));
            } else if (onStack.contains(w)) {
                low.put(v, Math.min(low.get(v), index.get(w)));
            }
        }

        if (low.get(v).equals(index.get(v))) {
            Set<Function> component = new LinkedHashSet<>();
            Function member;
            do {
                member = stack.pop();
                onStack.remove(member);
                component.add(member);
            } while (member != v);

            boolean isRecursive = component.size() > 1;
            if (!isRecursive) {
                Function only = component.iterator().next();
                isRecursive = callees.getOrDefault(only, Set.of()).contains(only);
            }
            if (isRecursive) {
                Set<Function> frozen = Collections.unmodifiableSet(component);
                for (Function f : component) {
                    recursive.add(f);
                    recursiveComponents.put(f, frozen);
                }
            }
        }
    }

    public Set<Function> callees(Function function) {
        return Collections.unmodifiableSet(callees.getOrDefault(function, Set.of()));
    }

    public Set<Function> callers(Function function) {
        return Collections.unmodifiableSet(callers.getOrDefault(function, Set.of()));
    }

    public List<Instruction.Call> callSites(Function function) {
        return Collections.unmodifiableList(callSites.getOrDefault(function, List.of()));
    }

    public boolean isRecursive(Function function) {
        return recursive.contains(function);
    }

    public Set<Function> recursiveComponent(Function function) {
        return recursiveComponents.getOrDefault(function, Set.of());
    }
}