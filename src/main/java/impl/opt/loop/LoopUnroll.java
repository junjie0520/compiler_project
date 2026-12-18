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
import static impl.ir.Instruction.Opcode.SUB;

/** Unrolls single-entry loops with a straight-line body and an i32 counter from zero to a signed bound. */
public final class LoopUnroll {
    private static final int MAX_FULL_ITERATIONS = 8;
    private static final int FUNCTION_COPY_BUDGET = 64;
    private static final int PARTIAL_GUARD_COST = 3;
    private final int factor;

    public LoopUnroll() {
        this(2);
    }

    public LoopUnroll(int factor) {
        if (factor != 2 && factor != 4) throw new IllegalArgumentException("unroll factor must be 2 or 4");
        this.factor = factor;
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
                int iterations = bound == null ? factor : Math.max(0, bound);
                if (bound != null && iterations > MAX_FULL_ITERATIONS) continue;
                int overhead = bound == null ? PARTIAL_GUARD_COST : 0;
                if (budget < overhead || (long) iterations * plan.bodyInstructions().size() > budget - overhead) {
                    continue;
                }
                if (bound == null) {
                    unrollGroups(function, plan);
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
        for (Instruction instruction : body.instructions()) {
            if (instruction == back) break;
            if (!canClone(instruction)) return null;
            for (int i = 0; i < instruction.operandCount(); i++) {
                if (!availableForClone(instruction.operand(i), loop, available, dominators)) return null;
            }
            available.add(instruction);
            bodyInstructions.add(instruction);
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
        return new Plan(loop, exit, index, bound, states, bodyInstructions, exitInputs);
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
        Map<Value, Value> finalState = cloneIterations(builder, plan, initialState(plan), iterations);
        Map<PhiInst, Value> incoming = new LinkedHashMap<>();
        plan.exitInputs().forEach((phi, value) -> incoming.put(phi, mapped(value, finalState)));
        IREditor.redirectEdge(preheader, 0, plan.exit(), incoming);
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

    private void unrollGroups(Function function, Plan plan) {
        BasicBlock header = plan.loop().header();
        String hint = header.nameHint();
        BasicBlock guard = function.addBlock(hint + ".unroll.guard");
        BasicBlock groupPre = function.addBlock(hint + ".unroll.preheader");
        BasicBlock groupHeader = function.addBlock(hint + ".unroll.header");
        BasicBlock groupBody = function.addBlock(hint + ".unroll.body");
        BasicBlock tailPre = function.addBlock(hint + ".unroll.tail");
        IRBuilder builder = new IRBuilder(function);

        builder.positionAtEnd(guard);
        Value hasGroup = builder.createICmp(Instruction.Predicate.SGE, plan.bound(), i32(factor));
        builder.createCondBr(hasGroup, groupPre, tailPre);
        builder.positionAtEnd(groupPre);
        Value groupLimit = builder.createBinary(SUB, plan.bound(), i32(factor));
        builder.createBr(groupHeader);

        Map<Value, Value> groupState = new HashMap<>();
        builder.positionAtEnd(groupHeader);
        for (State state : plan.states()) {
            PhiInst phi = builder.createPhi(state.phi().type());
            phi.addIncoming(groupPre, state.initial());
            groupState.put(state.phi(), phi);
        }
        Value fits = builder.createICmp(Instruction.Predicate.SLE, groupState.get(plan.index()), groupLimit);
        builder.createCondBr(fits, groupBody, tailPre);

        builder.positionAtEnd(groupBody);
        Map<Value, Value> groupNext = cloneIterations(builder, plan, groupState, factor);
        builder.createBr(groupHeader);
        for (State state : plan.states()) {
            ((PhiInst) groupState.get(state.phi())).addIncoming(groupBody, groupNext.get(state.phi()));
        }

        IREditor.redirectEdge(plan.loop().preheader(), 0, guard, Map.of());
        builder.positionAtEnd(tailPre);
        for (State state : plan.states()) {
            PhiInst tail = builder.createPhi(state.phi().type());
            tail.addIncoming(guard, state.initial());
            tail.addIncoming(groupHeader, groupState.get(state.phi()));
            state.phi().addIncoming(tailPre, tail);
        }
        builder.createBr(header);
    }

    private static Map<Value, Value> initialState(Plan plan) {
        Map<Value, Value> values = new HashMap<>();
        for (State state : plan.states()) values.put(state.phi(), state.initial());
        return values;
    }

    private static Map<Value, Value> cloneIterations(IRBuilder builder, Plan plan, Map<Value, Value> state, int count) {
        for (int i = 0; i < count; i++) {
            Map<Value, Value> environment = new HashMap<>(state);
            for (Instruction instruction : plan.bodyInstructions()) {
                environment.put(instruction, cloneInstruction(builder, instruction, environment));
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

    private record State(PhiInst phi, Value initial, Value next) {}
    private record Plan(Loop loop, BasicBlock exit, PhiInst index, Value bound,
                        List<State> states, List<Instruction> bodyInstructions, Map<PhiInst, Value> exitInputs) {}
}
