package impl.opt.loop;

import impl.ir.*;
import impl.opt.loop.CountedLoop.State;
import java.util.*;

import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.Instruction.Opcode.*;
import static impl.ir.Instruction.Predicate.SGT;

/** Sum affine expressions over i = 0 .. n-1, with wrapping i32 arithmetic. */
final class LinearSum {
    private LinearSum() {}

    // n is nonnegative. Widen before multiplying so the division by two is exact.
    private static Value triangle(IRBuilder b, Value n) {
        if (n instanceof ConstantInt c) return i32((int) ((long) c.value() * (c.value() - 1) / 2));
        Value product = b.createBinary(MUL, b.createSExt(n), b.createSExt(b.createBinary(SUB, n, i32(1))));
        return b.createTrunc(b.createBinary(ASHR, product, new WideConstantInt(1)));
    }

    static boolean close(CountedLoop p, List<State> sums) {
        // Each partial sum must contain exactly one accumulator with coefficient +1.
        Map<Value, PhiInst> owner = new HashMap<>();
        for (State s : sums) owner.put(s.phi(), s.phi());
        for (Instruction inst : p.bodyInstructions()) {
            if (inst.opcode() != ADD && inst.opcode() != SUB && inst.opcode() != MUL) return false;
            Value x = inst.operand(0), y = inst.operand(1);
            PhiInst a = owner.get(x), b = owner.get(y);
            if (inst.opcode() == MUL) {
                if (a != null || b != null || (!p.invariant(x) && !p.invariant(y))) return false;
            } else if (a != null || b != null) {
                if (b != null && (a != null || inst.opcode() == SUB)) return false;
                owner.put(inst, a != null ? a : b);
            }
        }
        for (State s : sums) if (owner.get(s.next()) != s.phi()) return false;

        BasicBlock pre = p.loop().preheader();
        IRBuilder b = new IRBuilder(pre.function());
        b.positionBefore(pre.terminator());
        Value n = p.bound() instanceof ConstantInt ? p.bound()
                : b.createSelect(b.createICmp(SGT, p.bound(), i32(0)), p.bound(), i32(0));
        Map<Value, Value> totals = new HashMap<>();
        totals.put(p.index(), triangle(b, n));
        for (State s : sums) totals.put(s.phi(), s.initial());
        // Sum(x+y) = Sum(x)+Sum(y), Sum(k*x) = k*Sum(x) for invariant k.
        for (Instruction inst : p.bodyInstructions()) {
            Value x = inst.operand(0), y = inst.operand(1);
            boolean scaleX = inst.opcode() == MUL && p.invariant(x);
            Value left = scaleX ? x : totals.computeIfAbsent(x, v -> b.createBinary(MUL, n, v));
            Value right = inst.opcode() == MUL && !scaleX ? y
                    : totals.computeIfAbsent(y, v -> b.createBinary(MUL, n, v));
            totals.put(inst, b.createBinary(inst.opcode(), left, right));
        }
        Map<Value, Value> result = new HashMap<>();
        result.put(p.index(), n);
        for (State s : sums) result.put(s.phi(), totals.get(s.next()));
        bypass(p, result);
        return true;
    }

    private static void bypass(CountedLoop p, Map<Value, Value> result) {
        BasicBlock pre = p.loop().preheader();
        Map<PhiInst, Value> incoming = new LinkedHashMap<>();
        p.exitInputs().forEach((phi, v) -> incoming.put(phi, result.getOrDefault(v, v)));
        IREditor.redirectEdge(pre, 0, p.exit(), incoming);
        LoopUnroll.replaceLiveOuts(pre.function(), p, result);
    }

    // Only one load and store of the same invariant address. Never touch it on a zero trip.
    static boolean closeMemory(CountedLoop p) {
        List<Instruction> ops = p.bodyInstructions().stream().filter(i -> i != p.increment()).toList();
        if (ops.size() != 3 && ops.size() != 4) return false;
        Instruction load = ops.get(ops.size() - 3), add = ops.get(ops.size() - 2), store = ops.get(ops.size() - 1);
        if (load.opcode() != LOAD || load.type() != I32 || add.opcode() != ADD
                || store.opcode() != STORE || store.operand(0) != add
                || store.operand(1) != load.operand(0)) return false;
        Value address = load.operand(0);
        if (ops.size() == 4) {
            Instruction gep = ops.get(0);
            if (gep != address || gep.opcode() != GEP) return false;
            for (int i = 0; i < gep.operandCount(); i++) if (!p.invariant(gep.operand(i))) return false;
        } else if (!p.invariant(address)) return false;
        Value amount;
        if (add.operand(0) == load) amount = add.operand(1);
        else if (add.operand(1) == load) amount = add.operand(0);
        else return false;
        if (amount != p.index() && !p.invariant(amount)) return false;

        BasicBlock pre = p.loop().preheader();
        IRBuilder b = new IRBuilder(pre.function());
        b.positionBefore(pre.terminator());
        Value n = p.bound();
        if (n instanceof ConstantInt count && count.value() <= 1) return false;
        // A plain GEP computes a pointer without accessing memory.
        if (ops.size() == 4) address = LoopUnroll.cloneInstruction(b, ops.get(0), Map.of());
        Value positive = n instanceof ConstantInt ? null : b.createICmp(SGT, n, i32(0));
        Value end = positive == null ? n : b.createSelect(positive, n, i32(0));
        bypass(p, Map.of(p.index(), end));
        b.positionBefore(pre.terminator());
        if (positive != null) {
            BasicBlock join = IREditor.splitBefore(pre.terminator(), "sum.exit");
            BasicBlock fast = pre.function().addBlock("sum.memory");
            pre.terminator().eraseFromParent();
            b.positionAtEnd(pre);
            b.createCondBr(positive, fast, join);
            b.positionAtEnd(fast);
            b.positionBefore(b.createBr(join));
        }
        Value delta = amount == p.index() ? triangle(b, n) : b.createBinary(MUL, n, amount);
        b.createStore(b.createBinary(ADD, b.createLoad(I32, address), delta), address);
        return true;
    }
}
