package impl.opt.loop;

import impl.analysis.DominatorTree;
import impl.ir.*;
import impl.opt.loop.LoopInfo.Loop;
import java.util.*;

import static impl.ir.IRType.Scalar.I32;
import static impl.ir.Instruction.Opcode.ADD;

/**
 * 归约、向量化、展开共用的计数循环分析。只接受两个基本块构成的
 * for (i = 0; i < bound; i++)，循环体可以顺序复制，只有头部 Phi 允许在循环外使用。
 * 每种变换仍须自行判断跨迭代依赖。改写 CFG 后不能再次使用这份分析。
 */
record CountedLoop(Loop loop, BasicBlock exit, PhiInst index, Instruction increment, Value bound,
                   List<State> states, List<Instruction> bodyInstructions, List<Instruction> divisions,
                   Map<PhiInst, Value> exitInputs) {
    record State(PhiInst phi, Value initial, Value next) {}

    Integer constantBound() {
        return integerConstant(bound);
    }

    boolean invariant(Value value) {
        return !(value instanceof Instruction inst) || !loop.members().contains(inst.parent());
    }

    // 除数为 0 或 -1 时，提前计算可能引入除零或 INT_MIN / -1。
    static boolean safeDivisor(Value divisor) {
        return divisor instanceof ConstantInt c && c.value() != 0 && c.value() != -1;
    }

    boolean unitStride(Instruction.Gep gep) {
        return gep.operandCount() == 3 && gep.sourceType() instanceof IRType.Array
                && isInteger(gep.operand(1), 0) && gep.operand(2) == index;
    }

    /** 同一份支配树只在 CFG 未被改写时有效。 */
    static CountedLoop analyze(Loop loop, DominatorTree dominators) {
        if (loop.preheader() == null || loop.members().size() != 2
                || loop.backEdges().size() != 1 || loop.exits().size() != 1) return null;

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

        // 记录入口值和回边值，之后即使重定向入口也不必再查询旧的 Phi。
        Instruction increment = null;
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
                if (phi == index) {
                    if (!isInteger(initial, 0) || !incrementsByOne(phi, next, body)) return null;
                    increment = (Instruction) next;
                }
                states.add(new State(phi, initial, next));
                available.add(phi);
            } else if (instruction != branch && !conditionInstructions.contains(instruction)) {
                return null;
            }
        }

        assert increment != null; // index 是 header 中的 Phi，已在上面验证。
        // 按定义顺序模拟复制，拒绝不能在新位置取到的操作数。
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
        return new CountedLoop(loop, exit, index, increment, bound, List.copyOf(states),
                List.copyOf(bodyInstructions), List.copyOf(divisions), Collections.unmodifiableMap(exitInputs));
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

    private static boolean isInteger(Value value, int expected) {
        Integer actual = integerConstant(value);
        return actual != null && actual == expected;
    }

    private static Integer integerConstant(Value value) {
        if (value instanceof ConstantInt constant && value.type() == I32) return constant.value();
        if (value instanceof ZeroInitializer && value.type() == I32) return 0;
        return null;
    }
}
