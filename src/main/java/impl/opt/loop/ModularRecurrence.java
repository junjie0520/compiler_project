package impl.opt.loop;

import impl.ir.*;
import impl.opt.loop.CountedLoop.State;
import java.util.*;

import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.Instruction.Opcode.*;
import static impl.ir.Instruction.Predicate.*;

/** Compose nonnegative affine state updates modulo a common positive constant. */
final class ModularRecurrence {
    private ModularRecurrence() {}

    static boolean reduce(CountedLoop p, List<State> states) {
        int modulus = 0;
        for (State s : states) {
            if (!(s.next() instanceof Instruction rem) || rem.opcode() != SREM
                    || !(rem.operand(1) instanceof ConstantInt d) || d.value() < 2) return false;
            if (modulus != 0 && modulus != d.value()) return false;
            modulus = d.value();
        }
        // Up to three products plus a bias must fit in signed i64 in the emitted code.
        if (modulus > 1_000_000_000 || p.bodyInstructions().size() > 48) return false;
        int period = 1;
        for (Instruction inst : p.divisions()) {
            if (inst.opcode() != SREM) return false;
            int d = ((ConstantInt) inst.operand(1)).value();
            if (inst.operand(0) == p.index()) {
                period = LoopReduction.include(period, d, 1024);
                if (period == 0) return false;
            } else if (d != modulus) return false;
        }
        int width = period * Math.max(1, 32 / period);
        if (p.bound() instanceof ConstantInt n && n.value() < width) return false;
        int size = states.size();
        long[][] rows = new long[size][size + 1];
        for (int j = 0; j < size; j++) rows[j][j] = 1;
        for (int i = 0; i < width; i++) {
            Map<Value, Form> values = new HashMap<>();
            for (int j = 0; j < size; j++)
                values.put(states.get(j).phi(), new Form(rows[j], modulus - 1));
            for (Instruction inst : p.bodyInstructions()) {
                Form form = evaluate(inst, values, p.index(), i, modulus, size);
                if (form == null) return false;
                values.put(inst, form);
            }
            for (int j = 0; j < size; j++) {
                Form next = values.get(states.get(j).next());
                if (next == null || next.max() >= modulus) return false;
                rows[j] = next.row();
            }
        }
        emit(p, states, rows, width, modulus);
        return true;
    }

    // A row holds coefficients of the original inputs followed by the constant.
    // The bound concerns the original i32 computation, not its modular representation.
    private record Form(long[] row, long max) {}

    private static Form operand(Value v, Map<Value, Form> values, int size) {
        if (!(v instanceof ConstantInt c)) return values.get(v);
        if (c.value() < 0) return null;
        long[] row = new long[size + 1];
        row[size] = c.value();
        return new Form(row, c.value());
    }

    private static Form evaluate(Instruction inst, Map<Value, Form> values, PhiInst index,
                                 int phase, int modulus, int size) {
        if (inst.operandCount() != 2) return null;
        if (inst.opcode() == SREM && inst.operand(0) == index) {
            int divisor = ((ConstantInt) inst.operand(1)).value();
            return operand(i32(phase % divisor), values, size);
        }
        if (inst.opcode() == ADD && (inst.operand(0) == index || inst.operand(1) == index)) {
            // The counter update is emitted separately. Reject any use as a raw input.
            if (inst.uses().size() != 1 || inst.uses().iterator().next().user() != index) return null;
            return operand(i32(0), values, size);
        }
        Form a = operand(inst.operand(0), values, size);
        if (a == null) return null;
        if (inst.opcode() == SREM) return new Form(a.row(), modulus - 1);
        Form b = operand(inst.operand(1), values, size);
        if (b == null) return null;
        boolean mul = inst.opcode() == MUL;
        if (mul) {
            if (inst.operand(0) instanceof ConstantInt) {
                Form swap = a;
                a = b;
                b = swap;
            } else if (!(inst.operand(1) instanceof ConstantInt)) return null;
        } else if (inst.opcode() != ADD) return null;
        long high = mul ? a.max() * b.max() : a.max() + b.max();
        if (high > Integer.MAX_VALUE) return null;
        long[] row = new long[size + 1];
        for (int k = 0; k <= size; k++)
            row[k] = (mul ? a.row()[k] * b.max() : a.row()[k] + b.row()[k]) % modulus;
        return new Form(row, high);
    }

    private static void emit(CountedLoop p, List<State> states, long[][] rows, int width, int modulus) {
        BasicBlock pre = p.loop().preheader();
        BasicBlock batch = pre.function().addBlock("recurrence.batch");
        IRBuilder b = new IRBuilder(pre.function());
        b.positionBefore(pre.terminator());
        Value valid = b.createICmp(SGE, p.bound(), i32(width));
        for (State s : states) {
            for (Value check : List.of(b.createICmp(SGE, s.initial(), i32(0)),
                    b.createICmp(SLT, s.initial(), i32(modulus)))) {
                valid = b.createICmp(EQ, b.createBinary(AND, b.createZExt(valid), b.createZExt(check)), i32(1));
            }
        }
        Value lastStart = b.createBinary(SUB, p.bound(), i32(width));
        LoopReduction.guard(p, b, valid, batch);
        b.positionAtEnd(batch);
        PhiInst index = b.createPhi(I32);
        index.addIncoming(pre, i32(0));
        PhiInst[] current = new PhiInst[states.size()];
        for (int j = 0; j < current.length; j++) {
            current[j] = b.createPhi(I32);
            current[j].addIncoming(pre, states.get(j).initial());
        }
        for (int j = 0; j < current.length; j++) {
            long[] row = rows[j];
            Value total = new WideConstantInt(row[current.length]);
            for (int k = 0; k < current.length; k++) {
                if (row[k] == 0) continue;
                Value term = b.createSExt(current[k]);
                if (row[k] != 1) term = b.createBinary(MUL, term, new WideConstantInt(row[k]));
                total = b.createBinary(ADD, total, term);
            }
            Value next = b.createTrunc(b.createBinary(SREM, total, new WideConstantInt(modulus)));
            current[j].addIncoming(batch, next);
            states.get(j).phi().addIncoming(batch, next);
        }
        Value nextIndex = b.createBinary(ADD, index, i32(width));
        index.addIncoming(batch, nextIndex);
        p.index().addIncoming(batch, nextIndex);
        b.createCondBr(b.createICmp(SLE, nextIndex, lastStart), batch, p.loop().header());
    }
}
