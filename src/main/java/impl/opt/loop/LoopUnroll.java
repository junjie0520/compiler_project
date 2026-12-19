package impl.opt.loop;

import impl.analysis.CFGraph;
import impl.analysis.DominatorTree;
import impl.ir.BasicBlock;
import impl.ir.ConstantInt;
import impl.ir.Function;
import impl.ir.IRBuilder;
import impl.ir.IREditor;
import impl.ir.IRModule;
import impl.ir.Instruction;
import impl.ir.IRType;
import impl.ir.PhiInst;
import impl.ir.Use;
import impl.ir.Value;
import impl.opt.loop.CountedLoop.State;
import impl.opt.loop.LoopInfo.Loop;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static impl.ir.ConstantInt.i32;
import static impl.ir.Instruction.Opcode.ADD;

/** Unrolls single-entry loops with a straight-line body and an i32 counter from zero to a signed bound. */
public final class LoopUnroll {
    private static final int MAX_FULL_ITERATIONS = 8;
    private static final int FUNCTION_COPY_BUDGET = 96;
    private static final int FUNCTION_VECTOR_BUDGET = 256;
    private static final int PARTIAL_GUARD_COST = 3;
    private static final int MAX_FOUR_COPY_BODY = 10;
    private static final int MAX_FOUR_COPY_STATES = 3;
    private static final int DENSE_DIVISIONS = 3;
    private final int fixedFactor;

    public LoopUnroll() {
        fixedFactor = 0;
    }

    public LoopUnroll(int factor) {
        if (factor != 2 && factor != 4) throw new IllegalArgumentException("unroll factor must be 2 or 4");
        fixedFactor = factor;
    }

    public boolean run(IRModule module) {
        return run(module, false);
    }

    public boolean runWithReductions(IRModule module) {
        return run(module, true);
    }

    private boolean run(IRModule module, boolean reductions) {
        boolean changed = false;
        for (Function function : module.functions()) {
            if (!function.isDeclaration()) changed |= unrollFunction(function, reductions);
        }
        return changed;
    }

    // 每个函数分别限制标量和向量代码膨胀。只遍历原始循环，避免重复展开尾循环。
    private boolean unrollFunction(Function function, boolean reductions) {
        Budget budget = new Budget(reductions && fixedFactor == 0);
        List<Loop> loops = new LoopInfo(function).loops();
        Set<BasicBlock> remaining = new HashSet<>();
        for (Loop loop : loops) remaining.add(loop.header());

        boolean changed = false;
        while (!remaining.isEmpty()) {
            DominatorTree dominators = new DominatorTree(new CFGraph(function));
            BasicBlock rewritten = null;
            for (Loop loop : loops) {
                if (!remaining.contains(loop.header())) continue;
                CountedLoop plan = CountedLoop.analyze(loop, dominators);
                if (plan != null && optimizeLoop(plan, budget)) {
                    rewritten = loop.header();
                    break;
                }
            }
            if (rewritten == null) break;
            changed = true;
            remaining.remove(rewritten);
            loops = new LoopInfo(function).loops();
        }
        return changed;
    }

    private static final class Budget {
        final boolean allowReduction;
        int scalar = FUNCTION_COPY_BUDGET;
        int vector;

        Budget(boolean allowReduction) {
            this.allowReduction = allowReduction;
            if (allowReduction && !Boolean.getBoolean("spl.disableVector")) vector = FUNCTION_VECTOR_BUDGET;
        }
    }

    /** 每个循环只选择一种变换。优先消除重复计算，再尝试 SIMD，最后考虑标量展开。 */
    private boolean optimizeLoop(CountedLoop plan, Budget budget) {
        int size = plan.bodyInstructions().size();
        if (budget.allowReduction && size <= budget.scalar && LoopReduction.tryReduce(plan)) {
            budget.scalar -= size;
            return true;
        }
        if (budget.vector > 0) {
            int cost = LoopVectorize.tryVectorize(plan, budget.vector);
            if (cost > 0) {
                budget.vector -= cost;
                return true;
            }
        }

        Integer bound = plan.constantBound();
        boolean full = bound != null && bound <= MAX_FULL_ITERATIONS;
        int copies = full ? Math.max(0, bound) : chooseFactor(plan, budget.scalar);
        long cost = (long) copies * size + (full ? 0 : PARTIAL_GUARD_COST);
        if (cost > budget.scalar) return false;

        Function function = plan.loop().header().function();
        if (full) unrollCompletely(function, plan, copies);
        else unrollGroups(function, plan, copies, bound);
        budget.scalar -= (int) cost;
        return true;
    }

    private int chooseFactor(CountedLoop plan, int budget) {
        if (fixedFactor != 0) return fixedFactor;
        List<Instruction> body = plan.bodyInstructions();
        boolean loads = false;
        boolean contiguous = true;
        for (Instruction instruction : body) {
            switch (instruction.opcode()) {
                case STORE -> {
                    // A direct stack slot can be forwarded between copies by the memory passes.
                    if (!(instruction.operand(1) instanceof Instruction.Alloca)) return 2;
                }
                case LOAD -> {
                    loads = true;
                    contiguous &= instruction.operand(0) instanceof Instruction.Gep gep && plan.unitStride(gep);
                }
                case SDIV, SREM -> {
                    if (!(instruction.operand(1) instanceof ConstantInt)) return 2;
                }
                default -> { }
            }
        }
        // Two copies expose independent work without replicating long division chains four times.
        if (plan.divisions().size() >= DENSE_DIVISIONS) return 2;
        if (body.size() > MAX_FOUR_COPY_BODY || plan.states().size() > MAX_FOUR_COPY_STATES
                || 4 * body.size() + PARTIAL_GUARD_COST > budget) return 2;
        if (loads) {
            if (!plan.divisions().isEmpty()) return 2;
            if (contiguous && 8 * body.size() + PARTIAL_GUARD_COST <= budget) return 8;
        }
        return 4;
    }

    private static void unrollCompletely(Function function, CountedLoop plan, int iterations) {
        BasicBlock preheader = plan.loop().preheader();
        IRBuilder builder = new IRBuilder(function);
        builder.positionBefore(preheader.terminator());
        Map<Value, Value> finalState = cloneIterations(builder, plan, initialState(plan), iterations);
        Map<PhiInst, Value> incoming = new LinkedHashMap<>();
        plan.exitInputs().forEach((phi, value) -> incoming.put(phi, mapped(value, finalState)));
        IREditor.redirectEdge(preheader, 0, plan.exit(), incoming);
        replaceLiveOuts(function, plan, finalState);
    }

    static void replaceLiveOuts(Function function, CountedLoop plan, Map<Value, Value> finalState) {
        for (State state : plan.states()) {
            Value replacement = finalState.get(state.phi());
            for (Use use : List.copyOf(state.phi().uses())) {
                if (!plan.loop().members().contains(use.user().parent())) {
                    use.user().setOperand(use.index(), replacement);
                }
            }
        }
        IREditor.deleteUnreachable(function);
    }

    /** Rotate the grouped loop so each complete group crosses only one branch. */
    private static void unrollGroups(Function function, CountedLoop plan, int factor, Integer bound) {
        BasicBlock header = plan.loop().header();
        String hint = header.nameHint();
        BasicBlock pre = plan.loop().preheader();
        BasicBlock body = function.addBlock(hint + ".unroll.body");
        IRBuilder builder = new IRBuilder(function);
        // Factors are powers of two. Rounding down avoids overflowing i + factor at INT_MAX.
        boolean exact = bound != null && bound % factor == 0;
        BasicBlock after = exact ? plan.exit() : function.addBlock(hint + ".unroll.tail");
        IREditor.redirectEdge(pre, 0, body, Map.of());
        Value limit;
        if (bound == null) {
            builder.positionBefore(pre.terminator());
            limit = builder.createBinary(Instruction.Opcode.AND, plan.bound(), i32(-factor));
            Value hasGroup = builder.createICmp(Instruction.Predicate.SGE, plan.bound(), i32(factor));
            pre.terminator().eraseFromParent();
            builder.positionAtEnd(pre);
            builder.createCondBr(hasGroup, body, after);
        } else {
            // All small and non-positive constant trip counts were handled by full unrolling.
            limit = i32(bound - bound % factor);
        }

        Map<Value, Value> next = emitGroups(builder, plan, factor, initialState(plan),
                pre, body, after, limit);

        if (exact) {
            plan.exitInputs().forEach((phi, value) -> phi.addIncoming(body, mapped(value, next)));
            replaceLiveOuts(function, plan, next);
            return;
        }
        // Keep the original loop for 0..factor-1 residual iterations.
        builder.positionAtEnd(after);
        for (State state : plan.states()) {
            Value result = next.get(state.phi());
            if (bound == null) {
                PhiInst tail = builder.createPhi(state.phi().type());
                tail.addIncoming(pre, state.initial());
                tail.addIncoming(body, result);
                result = tail;
            }
            state.phi().addIncoming(after, result);
        }
        builder.createBr(header);
    }

    private static Map<Value, Value> initialState(CountedLoop plan) {
        Map<Value, Value> values = new HashMap<>();
        for (State state : plan.states()) values.put(state.phi(), state.initial());
        return values;
    }

    static Map<Value, Value> emitGroups(IRBuilder builder, CountedLoop plan, int factor, Map<Value, Value> starts,
                                        BasicBlock pre, BasicBlock body, BasicBlock after, Value limit) {
        builder.positionAtEnd(body);
        Map<Value, Value> current = new HashMap<>();
        for (State state : plan.states()) {
            PhiInst phi = builder.createPhi(state.phi().type());
            phi.addIncoming(pre, starts.get(state.phi()));
            current.put(state.phi(), phi);
        }
        Map<Value, Value> next = cloneIterations(builder, plan, current, factor);
        for (State state : plan.states()) {
            ((PhiInst) current.get(state.phi())).addIncoming(body, next.get(state.phi()));
        }
        Value more = builder.createICmp(Instruction.Predicate.SLT, next.get(plan.index()), limit);
        builder.createCondBr(more, body, after);
        return next;
    }

    private static Map<Value, Value> cloneIterations(IRBuilder builder, CountedLoop plan, Map<Value, Value> state,
                                                     int count) {
        Value firstIndex = state.get(plan.index());
        Map<Instruction, Instruction> firstAddresses = new HashMap<>();
        for (int i = 0; i < count; i++) {
            Map<Value, Value> environment = new HashMap<>(state);
            for (Instruction instruction : plan.bodyInstructions()) {
                Value copy;
                if (instruction == plan.increment()) {
                    copy = builder.createBinary(ADD, firstIndex, i32(i + 1));
                } else if (instruction instanceof Instruction.Gep gep && plan.unitStride(gep)) {
                    // Only the proven unit-step counter is safe to offset after sign extension.
                    // Nested or loop-carried bases must still denote the identical SSA address.
                    Instruction first = firstAddresses.get(gep);
                    if (first != null && mapped(gep.operand(0), environment) == first.operand(0)) {
                        IRType element = ((IRType.Array) gep.sourceType()).element();
                        copy = builder.createGep(element, first, List.of(i32(i)));
                    } else {
                        Instruction address = cloneInstruction(builder, instruction, environment);
                        if (i == 0) firstAddresses.put(gep, address);
                        copy = address;
                    }
                } else {
                    copy = cloneInstruction(builder, instruction, environment);
                }
                environment.put(instruction, copy);
            }
            // Compute all next values from the same iteration before replacing any state.
            Map<Value, Value> next = new HashMap<>();
            for (State value : plan.states()) next.put(value.phi(), mapped(value.next(), environment));
            state = next;
        }
        return state;
    }

    static Instruction cloneInstruction(IRBuilder builder, Instruction instruction, Map<Value, Value> environment) {
        List<Value> operands = new ArrayList<>(instruction.operandCount());
        for (int i = 0; i < instruction.operandCount(); i++) {
            operands.add(mapped(instruction.operand(i), environment));
        }
        return switch (instruction.opcode()) {
            case ADD, SUB, MUL, SDIV, SREM -> builder.createBinary(instruction.opcode(), operands.get(0), operands.get(1));
            case ICMP -> builder.createICmp(((Instruction.Compare) instruction).predicate(), operands.get(0), operands.get(1));
            case ZEXT -> builder.createZExt(operands.get(0));
            case SELECT -> builder.createSelect(operands.get(0), operands.get(1), operands.get(2));
            case GEP -> builder.createGep(((Instruction.Gep) instruction).sourceType(), operands.get(0),
                    operands.subList(1, operands.size()));
            case LOAD -> builder.createLoad(instruction.type(), operands.get(0));
            case STORE -> builder.createStore(operands.get(0), operands.get(1));
            default -> throw new IllegalStateException("unsupported instruction in prechecked loop body");
        };
    }

    private static Value mapped(Value value, Map<Value, Value> environment) {
        return environment.getOrDefault(value, value);
    }

}
