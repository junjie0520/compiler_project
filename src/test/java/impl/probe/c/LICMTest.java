package impl.probe.c;

import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.GlobalVariable;
import impl.ir.IRBuilder;
import impl.ir.IRModule;
import impl.ir.IRPrinter;
import impl.ir.IRType;
import impl.ir.Instruction;
import impl.ir.PhiInst;
import impl.ir.Value;
import impl.opt.loop.LICM;

import java.util.List;

import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.Instruction.Opcode.ADD;
import static impl.ir.Instruction.Opcode.MUL;
import static impl.ir.Instruction.Opcode.SDIV;

public final class LICMTest {
    public static void main(String[] args) {
        IRModule module = new IRModule();
        module.addFunction("declaration", I32, List.of());
        GlobalVariable global = module.addGlobal("g", I32);
        ArithmeticFixture arithmetic = arithmeticLoop(module);
        LoadFixture stable = loadLoop(module, global, false);
        LoadFixture writes = loadLoop(module, global, true);
        AddressFixture addresses = addressLoop(module);
        IRPrinter printer = new IRPrinter();
        if (args.length == 1 && args[0].equals("before")) {
            System.out.print(printer.print(module));
            return;
        }

        LICM licm = new LICM();
        check(licm.run(module), "expected LICM to move instructions");
        check(arithmetic.preheader().instructions().subList(0, 2)
                .equals(List.of(arithmetic.multiply(), arithmetic.invariantSum())), "hoist definitions before users");
        check(arithmetic.multiply().parent() == arithmetic.preheader()
                && arithmetic.invariantSum().parent() == arithmetic.preheader()
                && arithmetic.invariantSum().operand(0) == arithmetic.multiply(), "move original objects and preserve operands");
        check(arithmetic.division().parent() == arithmetic.latch()
                && arithmetic.variant().parent() == arithmetic.latch(), "keep potentially unsafe and variant computations");
        check(stable.load().parent() == stable.preheader(), "hoist initialized global load with no loop writes");
        check(writes.load().parent() == writes.body(), "keep the global load when the loop writes memory");
        check(addresses.element().parent() == addresses.body(), "leave a foldable address next to the scalar load");
        check(addresses.reused().parent() == addresses.entry(), "hoist the shared dynamic address");
        check(addresses.reused().uses().stream().allMatch(use -> use.user().parent() == addresses.body()),
                "hoisting the address must leave its loads inside the loop");
        check(addresses.row().parent() == addresses.entry(), "hoist a reusable row base");

        String after = printer.print(module);
        check(!licm.run(module) && after.equals(printer.print(module)), "LICM is idempotent");
        System.out.print(after);
    }

    private static ArithmeticFixture arithmeticLoop(IRModule module) {
        Function f = module.addFunction("arithmetic", I32, List.of(I32, I32));
        BasicBlock entry = f.addBlock("entry");
        BasicBlock header = f.addBlock("header");
        BasicBlock body = f.addBlock("body");
        BasicBlock latch = f.addBlock("latch");
        BasicBlock exit = f.addBlock("exit");
        Value n = f.parameters().get(0);
        Value divisor = f.parameters().get(1);
        IRBuilder b = new IRBuilder(f);
        b.positionAtEnd(entry);
        b.createBr(header);
        b.positionAtEnd(header);
        PhiInst index = initial(b, entry);
        PhiInst sum = initial(b, entry);
        b.createCondBr(b.createICmp(Instruction.Predicate.SLT, index, n), body, exit);
        b.positionAtEnd(body);
        Instruction multiply = b.createBinary(MUL, n, i32(3));
        b.createBr(latch);
        b.positionAtEnd(latch);
        Instruction invariantSum = b.createBinary(ADD, multiply, i32(1));
        Instruction variant = b.createBinary(MUL, invariantSum, index);
        Instruction division = b.createBinary(SDIV, i32(42), divisor);
        Value contribution = b.createBinary(ADD, variant, division);
        sum.addIncoming(latch, b.createBinary(ADD, sum, contribution));
        index.addIncoming(latch, b.createBinary(ADD, index, i32(1)));
        b.createBr(header);
        b.positionAtEnd(exit);
        b.createRet(sum);
        return new ArithmeticFixture(entry, latch, multiply, invariantSum, variant, division);
    }

    private static LoadFixture loadLoop(IRModule module, GlobalVariable global, boolean writes) {
        Function f = module.addFunction(writes ? "with_store" : "stable_load", I32, List.of(I32));
        BasicBlock entry = f.addBlock("entry");
        BasicBlock header = f.addBlock("header");
        BasicBlock body = f.addBlock("body");
        BasicBlock exit = f.addBlock("exit");
        IRBuilder b = new IRBuilder(f);
        b.positionAtEnd(entry);
        b.createStore(i32(5), global);
        b.createBr(header);
        b.positionAtEnd(header);
        PhiInst index = initial(b, entry);
        PhiInst sum = initial(b, entry);
        b.createCondBr(b.createICmp(Instruction.Predicate.SLT, index, f.parameters().get(0)), body, exit);
        b.positionAtEnd(body);
        Instruction load = b.createLoad(I32, global);
        sum.addIncoming(body, b.createBinary(ADD, sum, load));
        if (writes) b.createStore(b.createBinary(ADD, load, i32(1)), global);
        index.addIncoming(body, b.createBinary(ADD, index, i32(1)));
        b.createBr(header);
        b.positionAtEnd(exit);
        b.createRet(sum);
        return new LoadFixture(entry, body, load);
    }

    private static PhiInst initial(IRBuilder builder, BasicBlock entry) {
        PhiInst phi = builder.createPhi(I32);
        phi.addIncoming(entry, i32(0));
        return phi;
    }

    private static AddressFixture addressLoop(IRModule module) {
        IRType.Array rowType = new IRType.Array(16, I32);
        IRType.Array matrixType = new IRType.Array(4, rowType);
        GlobalVariable vector = module.addGlobal("vector", rowType);
        GlobalVariable matrix = module.addGlobal("matrix", matrixType);
        Function f = module.addFunction("addresses", I32, List.of(I32, I32));
        BasicBlock entry = f.addBlock("entry");
        BasicBlock header = f.addBlock("header");
        BasicBlock body = f.addBlock("body");
        BasicBlock exit = f.addBlock("exit");
        IRBuilder b = new IRBuilder(f);
        b.positionAtEnd(entry);
        b.createBr(header);
        b.positionAtEnd(header);
        PhiInst i = initial(b, entry);
        PhiInst sum = initial(b, entry);
        b.createCondBr(b.createICmp(Instruction.Predicate.SLT, i, f.parameters().get(0)), body, exit);
        b.positionAtEnd(body);
        Value offset = f.parameters().get(1);
        Instruction element = b.createGep(rowType, vector, List.of(i32(0), offset));
        Instruction reused = b.createGep(rowType, vector, List.of(i32(0), f.parameters().get(0)));
        Value pair = b.createBinary(ADD, b.createLoad(I32, reused), b.createLoad(I32, reused));
        Instruction row = b.createGep(matrixType, matrix, List.of(i32(0), offset));
        Value cell = b.createGep(rowType, row, List.of(i32(0), i));
        Value next = b.createBinary(ADD, b.createLoad(I32, element), b.createLoad(I32, cell));
        sum.addIncoming(body, b.createBinary(ADD, sum, b.createBinary(ADD, next, pair)));
        i.addIncoming(body, b.createBinary(ADD, i, i32(1)));
        b.createBr(header);
        b.positionAtEnd(exit);
        b.createRet(sum);
        return new AddressFixture(entry, body, element, row, reused);
    }

    private record ArithmeticFixture(BasicBlock preheader, BasicBlock latch, Instruction multiply,
                                     Instruction invariantSum, Instruction variant, Instruction division) {}

    private record LoadFixture(BasicBlock preheader, BasicBlock body, Instruction load) {}

    private record AddressFixture(BasicBlock entry, BasicBlock body, Instruction element, Instruction row,
                                  Instruction reused) {}

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
