package impl.opt.loop;

import impl.ir.*;
import impl.opt.loop.CountedLoop.State;
import java.util.*;

import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.Instruction.Opcode.*;
import static impl.ir.Instruction.Predicate.*;

/** Bounded cycle search for x'=f(x), optionally with a separate sum. */
final class CycleProbe {
    private static final int MIN = 32768;
    private static final int BUDGET_SHIFT = 4; // At most 1/16 of the positive trip count.

    static boolean tryProbe(CountedLoop p, List<State> states) {
        // Called after LoopReduction has ruled out memory, calls and unsafe division.
        if (states.size() > 2 || p.bodyInstructions().size() > 24
                || (p.constantBound() != null && p.constantBound() < MIN)) return false;
        for (Instruction inst : p.bodyInstructions()) {
            if (inst == p.increment()) continue;
            for (int i = 0; i < inst.operandCount(); i++) {
                Value v = inst.operand(i);
                if (v == p.index() || v == p.increment()) return false;
            }
        }
        for (State x : states) {
            if (!(x.next() instanceof Instruction rem) || rem.opcode() != SREM
                    || !(rem.operand(1) instanceof ConstantInt d) || d.value() < 2) continue;
            State sum = null;
            if (states.size() == 2) sum = states.get(0) == x ? states.get(1) : states.get(0);
            Accumulator acc = sum == null ? null : match(p, sum);
            if (sum != null && acc == null) continue;
            emit(p, x, acc);
            return true;
        }
        return false;
    }

    private record Accumulator(State state, Value term, int modulus) {}

    // The running sum must never feed back into f or the contribution.
    private static boolean onlyUser(Value value, Value user) {
        return value.uses().size() == 1 && value.uses().iterator().next().user() == user;
    }

    private static Accumulator match(CountedLoop p, State s) {
        Value update = s.next();
        if (!onlyUser(update, s.phi())) return null;
        int modulus = 0;
        if (update instanceof Instruction rem && rem.opcode() == SREM) {
            if (!(rem.operand(1) instanceof ConstantInt m) || m.value() < 2
                    || !(s.initial() instanceof ConstantInt start)
                    || start.value() < 0 || start.value() >= m.value()) return null;
            modulus = m.value();
            update = rem.operand(0);
            if (!onlyUser(update, rem)) return null;
        }
        if (!(update instanceof Instruction add) || add.opcode() != ADD) return null;
        if ((add.operand(0) == s.phi()) == (add.operand(1) == s.phi())) return null;
        for (Use use : s.phi().uses()) {
            if (use.user() != add && p.loop().members().contains(use.user().parent())) return null;
        }
        Value term = add.operand(0) == s.phi() ? add.operand(1) : add.operand(0);
        if (modulus != 0) {
            // A runtime sign check below completes the no-overflow proof.
            if (!(term instanceof Instruction r) || r.opcode() != SREM
                    || !(r.operand(1) instanceof ConstantInt d) || d.value() < 2
                    || (long) d.value() + modulus > Integer.MAX_VALUE) return null;
        }
        return new Accumulator(s, term, modulus);
    }

    private static PhiInst phi(IRBuilder b, BasicBlock pre, Value initial) {
        PhiInst v = b.createPhi(I32);
        v.addIncoming(pre, initial);
        return v;
    }

    private static void emit(CountedLoop p, State x, Accumulator acc) {
        BasicBlock pre = p.loop().preheader(), header = p.loop().header();
        Function f = pre.function();
        BasicBlock probe = f.addBlock("probe"), test = f.addBlock("probe.test");
        BasicBlock advance = f.addBlock("probe.advance"), skip = f.addBlock("probe.skip");
        IRBuilder b = new IRBuilder(f);
        b.positionBefore(pre.terminator());
        Value cap = b.createBinary(ASHR, p.bound(), i32(BUDGET_SHIFT));
        LoopReduction.guard(p, b, b.createICmp(SGE, p.bound(), i32(MIN)), probe);

        b.positionAtEnd(probe);
        Value seed = acc == null ? i32(0) : acc.state().initial();
        PhiInst i = phi(b, pre, i32(0)), state = phi(b, pre, x.initial()), sum = phi(b, pre, seed);
        PhiInst start = phi(b, pre, i32(0)), saved = phi(b, pre, x.initial()), base = phi(b, pre, seed);
        Map<Value, Value> env = new HashMap<>();
        env.put(p.index(), i);
        env.put(x.phi(), state);
        if (acc != null) env.put(acc.state().phi(), sum);
        for (Instruction inst : p.bodyInstructions()) env.put(inst, LoopUnroll.cloneInstruction(b, inst, env));
        // LICM may have moved the state update or the contribution into the preheader.
        Value next = env.get(p.increment()), value = env.getOrDefault(x.next(), x.next());
        Value total = acc == null ? seed : env.get(acc.state().next());
        if (acc != null && acc.modulus() != 0) {
            // On a negative contribution continue normally from the exact state just computed.
            b.createCondBr(b.createICmp(SGE, env.getOrDefault(acc.term(), acc.term()), i32(0)), test, header);
            resume(p, x, acc, probe, next, value, total);
        } else b.createBr(test);

        b.positionAtEnd(test);
        b.createCondBr(b.createICmp(EQ, value, saved), skip, advance);
        b.positionAtEnd(advance);
        // Refresh the snapshot after 1, 2, 4, ... iterations to pass a transient prefix.
        Value reset = b.createICmp(EQ, b.createBinary(AND, next, i), i32(0));
        start.addIncoming(advance, b.createSelect(reset, next, start));
        saved.addIncoming(advance, b.createSelect(reset, value, saved));
        base.addIncoming(advance, b.createSelect(reset, total, base));
        i.addIncoming(advance, next);
        state.addIncoming(advance, value);
        sum.addIncoming(advance, total);
        b.createCondBr(b.createICmp(SLT, next, cap), probe, header);
        resume(p, x, acc, advance, next, value, total);

        b.positionAtEnd(skip);
        // start < next <= cap < n. The group product fits i32 and never passes n.
        Value period = b.createBinary(SUB, next, start);
        Value groups = b.createBinary(SDIV, b.createBinary(SUB, p.bound(), next), period);
        Value end = b.createBinary(ADD, next, b.createBinary(MUL, groups, period));
        if (acc != null) {
            Value delta = b.createBinary(SUB, total, base);
            if (acc.modulus() == 0) total = b.createBinary(ADD, total, b.createBinary(MUL, groups, delta));
            else {
                int m = acc.modulus();
                Value positive = b.createSelect(b.createICmp(SLT, delta, i32(0)), b.createBinary(ADD, delta, i32(m)), delta);
                Value extra = b.createBinary(MUL, b.createSExt(groups), b.createSExt(positive));
                Value wide = b.createBinary(ADD, b.createSExt(total), extra);
                total = b.createTrunc(b.createBinary(SREM, wide, new WideConstantInt(m)));
            }
        }
        b.createBr(header);
        resume(p, x, acc, skip, end, value, total);
    }

    private static void resume(CountedLoop p, State x, Accumulator acc, BasicBlock from,
                               Value i, Value value, Value sum) {
        p.index().addIncoming(from, i);
        x.phi().addIncoming(from, value);
        if (acc != null) acc.state().phi().addIncoming(from, sum);
    }
}
