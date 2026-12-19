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
import impl.ir.ZeroInitializer;
import impl.opt.loop.LoopInfo.Loop;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.Instruction.Opcode.ADD;

/** Unrolls single-entry loops with a straight-line body and an i32 counter from zero to a signed bound. */
public final class LoopUnroll {
    private static final int MAX_FULL_ITERATIONS = 8;
    private static final int FUNCTION_COPY_BUDGET = 96;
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
        boolean changed = false;
        for (Function function : module.functions()) {
            if (!function.isDeclaration()) changed |= unrollFunction(function);
        }
        return changed;
    }

    private boolean unrollFunction(Function function) {
        int budget = FUNCTION_COPY_BUDGET;
        List<Loop> loops = new LoopInfo(function).loops();
        Set<BasicBlock> remaining = new HashSet<>();
        for (Loop loop : loops) remaining.add(loop.header());
        boolean changed = false;
        while (!remaining.isEmpty()) {
            DominatorTree dominators = null;
            boolean rewritten = false;
            for (Loop loop : loops) {
                if (!remaining.contains(loop.header()) || loop.preheader() == null
                        || loop.members().size() != 2 || loop.backEdges().size() != 1 || loop.exits().size() != 1) {
                    continue;
                }
                if (dominators == null) dominators = new DominatorTree(new CFGraph(function));
                Plan plan = planLoop(loop, dominators);
                if (plan == null) continue;

                Integer bound = integerConstant(plan.bound());
                boolean full = bound != null && bound <= MAX_FULL_ITERATIONS;
                int iterations = full ? Math.max(0, bound) : chooseFactor(plan, budget);
                if (!full && iterations == 1) continue;
                int overhead = full ? 0 : PARTIAL_GUARD_COST;
                if (budget < overhead || (long) iterations * plan.bodyInstructions().size() > budget - overhead) {
                    continue;
                }
                if (!full) {
                    unrollGroups(function, plan, iterations, bound);
                } else {
                    unrollCompletely(function, plan, iterations);
                }
                budget -= iterations * plan.bodyInstructions().size() + overhead;
                remaining.remove(loop.header());
                changed = true;
                rewritten = true;
                break;
            }
            if (!rewritten) break;
            loops = new LoopInfo(function).loops();
        }
        return changed;
    }

    private int chooseFactor(Plan plan, int budget) {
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
                    contiguous &= instruction.operand(0) instanceof Instruction.Gep gep && unitStride(gep, plan);
                }
                case SDIV, SREM -> {
                    if (!(instruction.operand(1) instanceof ConstantInt)) return 2;
                }
                default -> { }
            }
        }
        // Two copies expose independent work without replicating long division chains four times.
        if (plan.divisions().size() >= DENSE_DIVISIONS) return hasCarriedDividend(plan) ? 1 : 2;
        if (body.size() > MAX_FOUR_COPY_BODY || plan.states().size() > MAX_FOUR_COPY_STATES
                || 4 * body.size() + PARTIAL_GUARD_COST > budget) return 2;
        if (loads) {
            if (!plan.divisions().isEmpty()) return 2;
            if (contiguous && 8 * body.size() + PARTIAL_GUARD_COST <= budget) return 8;
        }
        return 4;
    }

    private static boolean hasCarriedDividend(Plan plan) {
        Set<Value> carried = new HashSet<>();
        for (State state : plan.states()) {
            if (state.phi() != plan.index()) carried.add(state.phi());
        }
        // The straight-line body is already in definition-before-use order.
        for (Instruction inst : plan.bodyInstructions()) {
            if ((inst.opcode() == Instruction.Opcode.SDIV || inst.opcode() == Instruction.Opcode.SREM)
                    && carried.contains(inst.operand(0))) return true;
            for (int i = 0; i < inst.operandCount(); i++) {
                if (carried.contains(inst.operand(i))) {
                    carried.add(inst);
                    break;
                }
            }
        }
        return false;
    }

    private static boolean unitStride(Instruction.Gep gep, Plan plan) {
        return gep.operandCount() == 3 && gep.sourceType() instanceof IRType.Array
                && isInteger(gep.operand(1), 0) && gep.operand(2) == plan.index();
    }

    private static Plan planLoop(Loop loop, DominatorTree dominators) {
        BasicBlock header = loop.header();
        BasicBlock body = loop.backEdges().get(0).from();
        if (body == header || loop.exits().get(0).from() != header || loop.hasEarlyReturn()) return null;
        if (!(body.terminator() instanceof Instruction.Branch back) || back.operandCount() != 0
                || back.targets().get(0) != header) return null;
        if (!(header.terminator() instanceof Instruction.Branch branch) || branch.operandCount() != 1
                || branch.targets().get(0) != body) return null;
        BasicBlock exit = branch.targets().get(1);
        if (loop.members().contains(exit)) return null;

        Set<Instruction> conditionInstructions = new HashSet<>();
        Instruction.Compare condition = countCondition(branch.operand(0), conditionInstructions);
        if (condition == null || !(condition.operand(0) instanceof PhiInst index) || index.parent() != header) {
            return null;
        }
        for (Instruction instruction : conditionInstructions) {
            if (instruction.parent() != header) return null;
        }
        Value bound = condition.operand(1);
        if (!availableForClone(bound, loop, Set.of(), dominators)) return null;

        List<State> states = new ArrayList<>();
        Set<Value> available = new HashSet<>();
        for (Instruction instruction : header.instructions()) {
            if (instruction instanceof PhiInst phi) {
                if (phi.operandCount() != 2) return null;
                Value initial = phiInput(phi, loop.preheader());
                Value next = phiInput(phi, body);
                if (initial == null || next == null || !availableForClone(initial, loop, Set.of(), dominators)) {
                    return null;
                }
                if (phi == index && (!isInteger(initial, 0) || !incrementsByOne(phi, next, body))) return null;
                states.add(new State(phi, initial, next));
                available.add(phi);
            } else if (instruction != branch && !conditionInstructions.contains(instruction)) {
                return null;
            }
        }

        List<Instruction> bodyInstructions = new ArrayList<>();
        List<Instruction> divisions = new ArrayList<>();
        for (Instruction instruction : body.instructions()) {
            if (instruction == back) break;
            if (!canClone(instruction)) return null;
            for (int i = 0; i < instruction.operandCount(); i++) {
                if (!availableForClone(instruction.operand(i), loop, available, dominators)) return null;
            }
            available.add(instruction);
            bodyInstructions.add(instruction);
            if (instruction.opcode() == Instruction.Opcode.SDIV || instruction.opcode() == Instruction.Opcode.SREM) {
                divisions.add(instruction);
            }
        }
        for (State state : states) {
            if (!availableForClone(state.next(), loop, available, dominators)) return null;
        }
        if (hasUnsupportedLiveOuts(loop)) return null;

        Map<PhiInst, Value> exitInputs = new LinkedHashMap<>();
        for (Instruction instruction : exit.instructions()) {
            if (!(instruction instanceof PhiInst phi)) break;
            Value input = phiInput(phi, header);
            if (input == null) return null;
            exitInputs.put(phi, input);
        }
        return new Plan(loop, exit, index, bound, states, bodyInstructions, divisions, exitInputs);
    }

    private static Instruction.Compare countCondition(Value value, Set<Instruction> conditionInstructions) {
        // Lowering commonly tests a widened comparison against integer zero before branching.
        if (value instanceof Instruction.Compare wrapper && wrapper.predicate() == Instruction.Predicate.NE) {
            Value widened = isInteger(wrapper.operand(0), 0) ? wrapper.operand(1) : wrapper.operand(0);
            Value zero = widened == wrapper.operand(0) ? wrapper.operand(1) : wrapper.operand(0);
            if (isInteger(zero, 0) && widened instanceof Instruction cast
                    && cast.opcode() == Instruction.Opcode.ZEXT) {
                conditionInstructions.add(wrapper);
                conditionInstructions.add(cast);
                value = cast.operand(0);
            }
        }
        if (!(value instanceof Instruction.Compare compare) || compare.predicate() != Instruction.Predicate.SLT
                || compare.operand(0).type() != I32 || compare.operand(1).type() != I32) return null;
        conditionInstructions.add(compare);
        return compare;
    }

    private static Value phiInput(PhiInst phi, BasicBlock predecessor) {
        Value result = null;
        for (int i = 0; i < phi.operandCount(); i++) {
            if (phi.incomingBlock(i) != predecessor) continue;
            if (result != null) return null;
            result = phi.operand(i);
        }
        return result;
    }

    private static boolean incrementsByOne(PhiInst index, Value next, BasicBlock body) {
        return next instanceof Instruction add && add.parent() == body && add.opcode() == ADD
                && (add.operand(0) == index && isInteger(add.operand(1), 1)
                    || add.operand(1) == index && isInteger(add.operand(0), 1));
    }

    private static boolean availableForClone(Value value, Loop loop, Set<Value> available,
                                             DominatorTree dominators) {
        if (!(value instanceof Instruction definition)) return true;
        if (loop.members().contains(definition.parent())) return available.contains(value);
        return dominators.dominates(definition.parent(), loop.preheader());
    }

    private static boolean hasUnsupportedLiveOuts(Loop loop) {
        for (BasicBlock block : loop.members()) {
            for (Instruction instruction : block.instructions()) {
                if (block == loop.header() && instruction instanceof PhiInst) continue;
                for (Use use : instruction.uses()) {
                    if (!loop.members().contains(use.user().parent())) return true;
                }
            }
        }
        return false;
    }

    private static boolean canClone(Instruction instruction) {
        return switch (instruction.opcode()) {
            case ADD, SUB, MUL, SDIV, SREM, ICMP, ZEXT, SELECT, GEP, LOAD, STORE -> true;
            default -> false;
        };
    }

    private static void unrollCompletely(Function function, Plan plan, int iterations) {
        BasicBlock preheader = plan.loop().preheader();
        IRBuilder builder = new IRBuilder(function);
        builder.positionBefore(preheader.terminator());
        Map<Value, Value> finalState = cloneIterations(builder, plan, initialState(plan), iterations, Map.of());
        Map<PhiInst, Value> incoming = new LinkedHashMap<>();
        plan.exitInputs().forEach((phi, value) -> incoming.put(phi, mapped(value, finalState)));
        IREditor.redirectEdge(preheader, 0, plan.exit(), incoming);
        replaceLiveOuts(function, plan, finalState);
    }

    private static void replaceLiveOuts(Function function, Plan plan, Map<Value, Value> finalState) {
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
    private static void unrollGroups(Function function, Plan plan, int factor, Integer bound) {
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

        builder.positionAtEnd(body);
        Map<Value, Value> current = new HashMap<>();
        for (State state : plan.states()) {
            PhiInst phi = builder.createPhi(state.phi().type());
            phi.addIncoming(pre, state.initial());
            current.put(state.phi(), phi);
        }
        Map<Instruction, Residue> residues = factor == 2 ? pairedRemainders(builder, plan) : Map.of();
        Map<Value, Value> next = cloneIterations(builder, plan, current, factor, residues);
        for (State state : plan.states()) {
            ((PhiInst) current.get(state.phi())).addIncoming(body, next.get(state.phi()));
        }
        Value more = builder.createICmp(Instruction.Predicate.SLT, next.get(plan.index()), limit);
        builder.createCondBr(more, body, after);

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

    private static Map<Value, Value> initialState(Plan plan) {
        Map<Value, Value> values = new HashMap<>();
        for (State state : plan.states()) values.put(state.phi(), state.initial());
        return values;
    }

    /** Maintain i % d across pairs only when it replaces two expensive remainder computations. */
    private static Map<Instruction, Residue> pairedRemainders(IRBuilder builder, Plan plan) {
        if (plan.divisions().size() < DENSE_DIVISIONS || hasCarriedDividend(plan)) return Map.of();
        Set<Long> quotients = new HashSet<>();
        for (Instruction inst : plan.divisions()) {
            if (!(inst.operand(1) instanceof ConstantInt d)) return Map.of();
            if (inst.opcode() == Instruction.Opcode.SDIV && inst.operand(0) == plan.index()) {
                quotients.add(Math.abs((long) d.value()));
            }
        }
        Map<Instruction, Residue> residues = new HashMap<>();
        for (Instruction inst : plan.divisions()) {
            if (inst.opcode() != Instruction.Opcode.SREM || inst.operand(0) != plan.index()) continue;
            long d = Math.abs((long) ((ConstantInt) inst.operand(1)).value());
            // Arithmetic lowering can already use a mask or share a quotient with i / d.
            if (d < 3 || (d & (d - 1)) == 0 || quotients.contains(d)) continue;
            PhiInst residue = builder.createPhi(I32);
            residue.addIncoming(plan.loop().preheader(), i32(0));
            residues.put(inst, new Residue(residue, (int) d));
        }
        return residues;
    }

    private static Value secondRemainder(IRBuilder builder, PhiInst r, int d) {
        // 0 <= r < d. The second lane wraps only at d-1; the next pair wraps at d-2 or d-1.
        Value wrap = builder.createICmp(Instruction.Predicate.EQ, r, i32(d - 1));
        Value second = builder.createSelect(wrap, i32(0), builder.createBinary(ADD, r, i32(1)));
        Value wrapPair = builder.createICmp(Instruction.Predicate.SGE, r, i32(d - 2));
        Value delta = builder.createSelect(wrapPair, i32(2 - d), i32(2));
        r.addIncoming(r.parent(), builder.createBinary(ADD, r, delta));
        return second;
    }

    private static Map<Value, Value> cloneIterations(IRBuilder builder, Plan plan, Map<Value, Value> state,
                                                     int count, Map<Instruction, Residue> residues) {
        Value firstIndex = state.get(plan.index());
        Value increment = phiInput(plan.index(), plan.loop().backEdges().get(0).from());
        Map<Instruction, Instruction> firstAddresses = new HashMap<>();
        for (int i = 0; i < count; i++) {
            Map<Value, Value> environment = new HashMap<>(state);
            for (Instruction instruction : plan.bodyInstructions()) {
                Value copy;
                Residue residue = residues.get(instruction);
                if (residue != null) {
                    copy = i == 0 ? residue.phi() : secondRemainder(builder, residue.phi(), residue.modulus());
                } else if (instruction == increment) {
                    copy = builder.createBinary(ADD, firstIndex, i32(i + 1));
                } else if (instruction instanceof Instruction.Gep gep && unitStride(gep, plan)) {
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

    private static Instruction cloneInstruction(IRBuilder builder, Instruction instruction, Map<Value, Value> environment) {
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

    private static boolean isInteger(Value value, int expected) {
        Integer actual = integerConstant(value);
        return actual != null && actual == expected;
    }

    private static Integer integerConstant(Value value) {
        if (value instanceof ConstantInt constant && value.type() == I32) return constant.value();
        if (value instanceof ZeroInitializer && value.type() == I32) return 0;
        return null;
    }

    private record Residue(PhiInst phi, int modulus) {}
    private record State(PhiInst phi, Value initial, Value next) {}
    private record Plan(Loop loop, BasicBlock exit, PhiInst index, Value bound,
                        List<State> states, List<Instruction> bodyInstructions, List<Instruction> divisions,
                        Map<PhiInst, Value> exitInputs) {}
}
