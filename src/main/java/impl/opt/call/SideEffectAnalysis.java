package impl.opt.call;

import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.GlobalVariable;
import impl.ir.IRModule;
import impl.ir.Instruction;
import impl.ir.IRType;
import impl.ir.Value;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Per-function read/write effects, including transitive effects through calls. */
public final class SideEffectAnalysis {
    public record Effects(Set<GlobalVariable> reads, Set<GlobalVariable> writes,
                          Set<Integer> readArgs, Set<Integer> writtenArgs,
                          boolean io, boolean unknownMemory,
                          boolean recursive, boolean mayNotReturn) {
        public Effects {
            reads = Set.copyOf(reads);
            writes = Set.copyOf(writes);
            readArgs = Set.copyOf(readArgs);
            writtenArgs = Set.copyOf(writtenArgs);
        }
    }

    private final Map<Function, Effects> effects = new LinkedHashMap<>();
    private final Map<Instruction.Call, Effects> callEffects = new HashMap<>();
    private final IRModule module;

    private SideEffectAnalysis(IRModule module, CallGraph callGraph) {
        this.module = module;
        compute(callGraph);
    }

    public static SideEffectAnalysis analyze(IRModule module, CallGraph callGraph) {
        return new SideEffectAnalysis(module, callGraph);
    }

    public Effects effectsOf(Function function) {
        return effects.getOrDefault(function, emptyEffects());
    }

    /** Effects visible at a call site, with callee argument positions mapped to actual address roots. */
    public Effects atCall(Instruction.Call call) {
        return callEffects.getOrDefault(call, emptyEffects());
    }

    private static Effects emptyEffects() {
        return new Effects(Set.of(), Set.of(), Set.of(), Set.of(), false, false, false, false);
    }

    private void compute(CallGraph callGraph) {
        Map<Function, MutableEffects> mutable = new LinkedHashMap<>();
        for (Function function : module.functions()) {
            if (function.isDeclaration()) continue;
            mutable.put(function, directEffects(function));
        }
        // Seed declaration behavior for direct call sites.
        Map<Function, MutableEffects> declarations = declarationEffects();

        Deque<Function> worklist = new ArrayDeque<>(mutable.keySet());
        Set<Function> queued = new HashSet<>(mutable.keySet());

        while (!worklist.isEmpty()) {
            Function function = worklist.removeFirst();
            queued.remove(function);
            MutableEffects self = mutable.get(function);
            boolean changed = false;

            for (Instruction.Call call : callGraph.callSites(function)) {
                Function callee = call.callee();
                MutableEffects calleeEffects = callee.isDeclaration()
                        ? declarations.get(callee) : mutable.get(callee);
                if (calleeEffects == null) {
                    calleeEffects = new MutableEffects();
                    calleeEffects.unknownMemory = true;
                    calleeEffects.mayNotReturn = true;
                }
                boolean grew = self.mergeFromCall(calleeEffects, call, function);
                if (grew) changed = true;
            }

            // Recursive and non-terminating markers.
            if (callGraph.isRecursive(function) && !self.recursive) {
                self.recursive = true;
                changed = true;
            }

            if (changed) {
                for (Function caller : callGraph.callers(function)) {
                    if (queued.add(caller)) worklist.addLast(caller);
                }
            }
        }

        for (Map.Entry<Function, MutableEffects> entry : mutable.entrySet()) {
            effects.put(entry.getKey(), entry.getValue().freeze());
        }
        // Map call-site effects once per call.
        for (Function function : mutable.keySet()) {
            for (Instruction.Call call : callGraph.callSites(function)) {
                Function callee = call.callee();
                Effects calleeEffects = callee.isDeclaration()
                        ? declarationEffects().get(callee).freeze()
                        : effects.getOrDefault(callee, emptyEffects());
                callEffects.put(call, mapCallEffects(calleeEffects, call));
            }
        }
    }

    /** Maps callee argument indices to actual roots at this call site. */
    private Effects mapCallEffects(Effects callee, Instruction.Call call) {
        Set<GlobalVariable> reads = new LinkedHashSet<>(callee.reads());
        Set<GlobalVariable> writes = new LinkedHashSet<>(callee.writes());
        Set<Integer> readArgs = new LinkedHashSet<>();
        Set<Integer> writtenArgs = new LinkedHashSet<>();
        boolean unknown = callee.unknownMemory();

        Function caller = call.parent().function();
        for (Integer index : callee.readArgs()) {
            Root root = rootOf(call.operand(index), caller);
            if (root.global != null) reads.add(root.global);
            else if (root.parameterIndex >= 0) readArgs.add(root.parameterIndex);
            else if (!root.local) unknown = true;
        }
        for (Integer index : callee.writtenArgs()) {
            Root root = rootOf(call.operand(index), caller);
            if (root.global != null) writes.add(root.global);
            else if (root.parameterIndex >= 0) writtenArgs.add(root.parameterIndex);
            else if (!root.local) unknown = true;
        }
        return new Effects(reads, writes, readArgs, writtenArgs,
                callee.io(), unknown, callee.recursive(), callee.mayNotReturn());
    }

    private MutableEffects directEffects(Function function) {
        MutableEffects result = new MutableEffects();
        for (BasicBlock block : function.blocks()) {
            for (Instruction instruction : block.instructions()) {
                if (instruction.opcode() == Instruction.Opcode.LOAD) {
                    Root root = rootOf(instruction.operand(0), function);
                    applyRoot(root, result, false);
                } else if (instruction.opcode() == Instruction.Opcode.STORE) {
                    Root root = rootOf(instruction.operand(1), function);
                    applyRoot(root, result, true);
                    if (instruction.operand(0).type() == IRType.Scalar.PTR) {
                        result.unknownMemory = true;
                    }
                } else if (instruction.opcode() == Instruction.Opcode.CALL) {
                    Instruction.Call call = (Instruction.Call) instruction;
                    if (call.callee().isDeclaration()) {
                        MutableEffects decl = declarationEffects().get(call.callee());
                        if (decl != null) {
                            result.mergeFromCall(decl, call, function);
                        }
                    }
                }
            }
        }
        return result;
    }

    private void applyRoot(Root root, MutableEffects target, boolean write) {
        if (root.global != null) {
            if (write) target.writes.add(root.global);
            else target.reads.add(root.global);
        } else if (root.parameterIndex >= 0) {
            if (write) target.writtenArgs.add(root.parameterIndex);
            else target.readArgs.add(root.parameterIndex);
        } else if (!root.local) {
            target.unknownMemory = true;
        }
    }

    private Map<Function, MutableEffects> declarationEffects() {
        Map<Function, MutableEffects> result = new LinkedHashMap<>();
        for (Function function : module.functions()) {
            if (!function.isDeclaration()) continue;
            MutableEffects effects = new MutableEffects();
            switch (function.name()) {
                case "read" -> effects.io = true;
                case "write" -> effects.io = true;
                case "__spl_pow" -> { /* integer-only; keep conservative non-terminating marker off */ }
                default -> {
                    effects.unknownMemory = true;
                    effects.mayNotReturn = true;
                }
            }
            result.put(function, effects);
        }
        return result;
    }

    private static final class MutableEffects {
        final Set<GlobalVariable> reads = new LinkedHashSet<>();
        final Set<GlobalVariable> writes = new LinkedHashSet<>();
        final Set<Integer> readArgs = new LinkedHashSet<>();
        final Set<Integer> writtenArgs = new LinkedHashSet<>();
        boolean io;
        boolean unknownMemory;
        boolean recursive;
        boolean mayNotReturn;

        boolean mergeFromCall(MutableEffects callee, Instruction.Call call, Function caller) {
            boolean changed = false;
            changed |= reads.addAll(callee.reads);
            changed |= writes.addAll(callee.writes);
            changed |= readArgs.addAll(callee.readArgs);
            changed |= writtenArgs.addAll(callee.writtenArgs);
            if (callee.io && !io) { io = true; changed = true; }
            if (callee.unknownMemory && !unknownMemory) { unknownMemory = true; changed = true; }
            if (callee.mayNotReturn && !mayNotReturn) { mayNotReturn = true; changed = true; }

            for (Integer index : callee.readArgs) {
                Root root = rootOf(call.operand(index), caller);
                if (root.global != null) changed |= reads.add(root.global);
                else if (root.parameterIndex >= 0) changed |= readArgs.add(root.parameterIndex);
                else if (!root.local && !unknownMemory) { unknownMemory = true; changed = true; }
            }
            for (Integer index : callee.writtenArgs) {
                Root root = rootOf(call.operand(index), caller);
                if (root.global != null) changed |= writes.add(root.global);
                else if (root.parameterIndex >= 0) changed |= writtenArgs.add(root.parameterIndex);
                else if (!root.local && !unknownMemory) { unknownMemory = true; changed = true; }
            }
            return changed;
        }

        Effects freeze() {
            return new Effects(reads, writes, readArgs, writtenArgs,
                    io, unknownMemory, recursive, mayNotReturn);
        }
    }

    private record Root(GlobalVariable global, int parameterIndex, boolean local) {}

    /** Traces a pointer back through GEP base operands to a global, parameter, local alloca, or unknown. */
    private static Root rootOf(Value address, Function function) {
        Value current = address;
        while (true) {
            if (current instanceof Instruction.Gep gep) {
                current = gep.operand(0);
                continue;
            }
            if (current instanceof GlobalVariable global) {
                return new Root(global, -1, false);
            }
            if (current instanceof Function.Parameter parameter) {
                List<Function.Parameter> parameters = function.parameters();
                int index = parameters.indexOf(parameter);
                return new Root(null, index, false);
            }
            if (current instanceof Instruction.Alloca) {
                return new Root(null, -1, true);
            }
            // Constants, call results, or unsupported pointer-producing instructions.
            return new Root(null, -1, false);
        }
    }
}