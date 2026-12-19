package impl.opt.loop;

import impl.ir.*;
import impl.opt.loop.CountedLoop.State;
import java.util.*;

import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.Instruction.Opcode.*;
import static impl.ir.Instruction.Predicate.*;

/** Fast paths for pure, zero-based, unit-stride loops already checked by CountedLoop. */
final class LoopReduction {
    private LoopReduction() {}

    static boolean tryReduce(CountedLoop plan) {
        if (plan.states().size() == 1)
            return !Boolean.getBoolean("spl.disablePeriodic") && LinearSum.closeMemory(plan);
        if (plan.states().size() > 4) return false;
        if (plan.bound() instanceof ConstantInt n && n.value() <= 8) return false;
        for (State s : plan.states()) if (s.phi().type() != I32) return false;
        for (Instruction inst : plan.bodyInstructions()) {
            switch (inst.opcode()) {
                case SDIV, SREM -> {
                    if (!CountedLoop.safeDivisor(inst.operand(1)))
                        return false;
                }
                case ADD, SUB, MUL, SELECT, ICMP, ZEXT -> { }
                default -> { return false; }
            }
        }
        List<State> states = plan.states().stream().filter(s -> s.phi() != plan.index()).toList();
        if (!Boolean.getBoolean("spl.disablePeriodic")) {
            if (LinearSum.close(plan, states)) return true;
            // A value overwritten before any read needs only the final scalar iteration.
            List<State> carried = states.stream().filter(s -> s.phi().uses().stream()
                    .anyMatch(use -> plan.loop().members().contains(use.user().parent()))).toList();
            int period = carried.size() == 1 ? sumPeriod(plan, carried.get(0)) : 0;
            if (period > 0 && (!(plan.bound() instanceof ConstantInt n) || n.value() >= 2 * period)) {
                emitSum(plan, carried.get(0), period, states);
                return true;
            }
        }
        if (!Boolean.getBoolean("spl.disableRecurrence") && ModularRecurrence.reduce(plan, states)) return true;
        return !Boolean.getBoolean("spl.disableCycleProbe") && CycleProbe.tryProbe(plan, states);
    }

    static int include(int period, int divisor, int limit) {
        long d = Math.abs((long) divisor);
        long a = period, b = d;
        while (b != 0) {
            long r = a % b;
            a = b;
            b = r;
        }
        long result = period / a * d;
        return result <= limit ? (int) result : 0;
    }

    // Values outside 'partial' are periodic. Inside it, each value is S + f(i)
    // with coefficient exactly one on the incoming sum, under wrapping i32 addition.
    private static int sumPeriod(CountedLoop plan, State sum) {
        Set<Value> partial = new HashSet<>();
        partial.add(sum.phi());
        int period = 1;
        Value step = plan.increment();
        for (Instruction inst : plan.bodyInstructions()) {
            if (inst == step) continue;
            if (inst.opcode() == SREM && inst.operand(0) == plan.index()) {
                period = include(period, ((ConstantInt) inst.operand(1)).value(), 65536);
                if (period == 0) return 0;
                continue;
            }
            int carried = -1;
            for (int k = 0; k < inst.operandCount(); k++) {
                Value arg = inst.operand(k);
                if (arg == plan.index() || arg == step) return 0;
                if (!partial.contains(arg)) continue;
                if (carried >= 0) return 0;
                carried = k;
            }
            if (carried >= 0) {
                if (inst.opcode() != ADD && !(inst.opcode() == SUB && carried == 0)) return 0;
                partial.add(inst);
            }
        }
        return partial.contains(sum.next()) && sum.next() != sum.phi() ? period : 0;
    }

    // Keep the original preheader edge for short inputs. Extra predecessors
    // supply the state at the start of the scalar remainder.
    static void guard(CountedLoop p, IRBuilder b, Value condition, BasicBlock fast) {
        BasicBlock pre = p.loop().preheader();
        pre.terminator().eraseFromParent();
        b.positionAtEnd(pre);
        b.createCondBr(condition, fast, p.loop().header());
    }

    private static void emitSum(CountedLoop p, State sum, int period, List<State> states) {
        BasicBlock pre = p.loop().preheader();
        Function fn = pre.function();
        BasicBlock cycle = fn.addBlock("period.body");
        BasicBlock scale = fn.addBlock("period.scale");
        IRBuilder b = new IRBuilder(fn);
        b.positionBefore(pre.terminator());
        guard(p, b, b.createICmp(SGE, p.bound(), i32(2 * period)), cycle);
        b.positionAtEnd(cycle);
        Map<Value, Value> env = new HashMap<>();
        Value index = i32(0), acc = i32(0);
        if (period > 1) {
            index = b.createPhi(I32);
            acc = b.createPhi(I32);
            ((PhiInst) index).addIncoming(pre, i32(0));
            ((PhiInst) acc).addIncoming(pre, i32(0));
        }
        env.put(p.index(), index);
        env.put(sum.phi(), acc);
        for (Instruction inst : p.bodyInstructions())
            env.put(inst, LoopUnroll.cloneInstruction(b, inst, env));
        Value contribution = env.get(sum.next());
        if (period == 1) {
            b.createBr(scale);
        } else {
            Value next = b.createBinary(ADD, index, i32(1));
            ((PhiInst) index).addIncoming(cycle, next);
            ((PhiInst) acc).addIncoming(cycle, contribution);
            b.createCondBr(b.createICmp(SLT, next, i32(period)), cycle, scale);
        }
        b.positionAtEnd(scale);
        Value length = p.bound();
        if (states.size() > 1) {
            // Leave at least one iteration to recompute all overwritten live-outs.
            length = b.createBinary(SUB, length, i32(1));
            for (State s : states) if (s != sum) s.phi().addIncoming(scale, s.initial());
        }
        Value groups = b.createBinary(SDIV, length, i32(period));
        Value end = b.createBinary(MUL, groups, i32(period));
        Value total = b.createBinary(ADD, sum.initial(), b.createBinary(MUL, groups, contribution));
        p.index().addIncoming(scale, end);
        sum.phi().addIncoming(scale, total);
        b.createBr(p.loop().header());
    }
}
