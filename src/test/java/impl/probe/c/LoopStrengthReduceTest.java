package impl.probe.c;

import impl.ir.BasicBlock;
import impl.ir.ConstantInt;
import impl.ir.Function;
import impl.ir.GlobalVariable;
import impl.ir.IRBuilder;
import impl.ir.IRModule;
import impl.ir.IRPrinter;
import impl.ir.IRType;
import impl.ir.Instruction;
import impl.ir.PhiInst;
import impl.ir.Value;
import impl.opt.loop.LoopStrengthReduce;

import java.util.List;

import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.Instruction.Opcode.ADD;
import static impl.ir.Instruction.Opcode.MUL;
import static impl.ir.Instruction.Opcode.SUB;

public final class LoopStrengthReduceTest {
    public static void main(String[] args) {
        IRModule module = new IRModule();
        IRType.Array matrix = new IRType.Array(2, new IRType.Array(32, I32));
        GlobalVariable array = module.addGlobal("matrix", matrix);
        Fixture ascending = build(module, array, matrix, "ascending", false, false);
        Fixture descending = build(module, array, matrix, "descending", true, false);
        Fixture wrap = build(module, array, matrix, "wrap_index", false, true);
        IRPrinter printer = new IRPrinter();
        if (args.length == 1 && args[0].equals("before")) {
            System.out.print(printer.print(module));
            return;
        }

        LoopStrengthReduce pass = new LoopStrengthReduce();
        check(pass.run(module), "expected index reduction");
        checkReduction(ascending, 8);
        checkReduction(descending, -8);
        PhiInst wrapped = checkReduction(wrap, 4);
        check(constant(wrapped.operand(0)) == 3, "fold the initial index with i32 wraparound");
        String after = printer.print(module);
        check(!pass.run(module) && after.equals(printer.print(module)), "second run must leave IR unchanged");
        System.out.print(after);
    }

    private static Fixture build(IRModule module, GlobalVariable array, IRType.Array matrix, String name,
                                 boolean descending, boolean wrap) {
        Function f = module.addFunction(name, I32, List.of(I32, I32));
        BasicBlock entry = f.addBlock("entry");
        BasicBlock header = f.addBlock("header");
        BasicBlock body = f.addBlock("body");
        BasicBlock exit = f.addBlock("exit");
        IRBuilder b = new IRBuilder(f);
        b.positionAtEnd(entry);
        for (int element : List.of(3, 7, 11, 15, 23)) {
            b.createStore(i32(element), elementAt(b, array, matrix, i32(element)));
        }
        b.createBr(header);
        b.positionAtEnd(header);
        PhiInst i = b.createPhi(I32);
        PhiInst sum = b.createPhi(I32);
        Instruction comparison = b.createICmp(descending ? Instruction.Predicate.SGT : Instruction.Predicate.SLT,
                i, f.parameters().get(1));
        b.createCondBr(comparison, body, exit);
        b.positionAtEnd(body);
        Instruction affine = b.createBinary(ADD, b.createBinary(MUL, i, i32(4)), i32(3));
        Instruction.Gep first = elementAt(b, array, matrix, affine);
        Instruction.Gep second = elementAt(b, array, matrix,
                b.createBinary(ADD, i32(3), b.createBinary(MUL, i32(4), i)));
        Instruction unrelatedUse = b.createBinary(ADD, b.createLoad(I32, first), affine);
        Value contribution = b.createBinary(ADD, unrelatedUse, b.createLoad(I32, second));
        Value next = b.createBinary(descending ? SUB : ADD, i, i32(wrap ? 1 : 2));
        Instruction.Gep updatedIndex = elementAt(b, array, matrix, b.createBinary(MUL, next, i32(4)));
        i.addIncoming(body, next);
        i.addIncoming(entry, wrap ? i32(1 << 30) : f.parameters().get(0));
        sum.addIncoming(entry, i32(0));
        sum.addIncoming(body, b.createBinary(ADD, sum, contribution));
        b.createBr(header);
        b.positionAtEnd(exit);
        b.createRet(sum);
        return new Fixture(entry, header, body, i, comparison, first, second, updatedIndex, unrelatedUse, affine);
    }

    private static PhiInst checkReduction(Fixture fixture, int stride) {
        Instruction.Gep first = fixture.first();
        Instruction.Gep second = fixture.second();
        check(first.operand(3) instanceof PhiInst && first.operand(3) == second.operand(3), "share one index Phi");
        PhiInst index = (PhiInst) first.operand(3);
        check(index.parent() == fixture.header() && index.incomingBlock(0) == fixture.entry()
                && index.incomingBlock(1) == fixture.body(), "new Phi uses preheader and latch");
        Instruction update = (Instruction) index.operand(1);
        check(update.parent() == fixture.body() && update.opcode() == ADD && update.operand(0) == index
                && constant(update.operand(1)) == stride, "correct index stride");
        check(constant(first.operand(1)) == 0 && constant(first.operand(2)) == 1
                && first.operand(0) == second.operand(0), "keep the base and outer index");
        check(fixture.comparison().operand(0) == fixture.induction()
                && fixture.unrelatedUse().operand(1) == fixture.originalIndex(), "keep the loop guard and other uses");
        check(fixture.updatedIndex().operand(3) instanceof Instruction definition && definition.opcode() == MUL,
                "leave indexes based on the next induction value alone");
        return index;
    }

    private static Instruction.Gep elementAt(IRBuilder builder, GlobalVariable array, IRType.Array matrix, Value index) {
        return builder.createGep(matrix, array, List.of(i32(0), i32(1), index));
    }

    private static int constant(Value value) {
        return ((ConstantInt) value).value();
    }

    private record Fixture(BasicBlock entry, BasicBlock header, BasicBlock body, PhiInst induction,
                           Instruction comparison, Instruction.Gep first, Instruction.Gep second,
                           Instruction.Gep updatedIndex, Instruction unrelatedUse, Instruction originalIndex) {}

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
