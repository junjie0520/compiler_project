package impl.probe.c;

import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.IRBuilder;
import impl.ir.IRModule;
import impl.ir.IRPrinter;
import impl.ir.Instruction;
import impl.ir.PhiInst;
import impl.opt.cfg.DCE;

import java.util.List;

import static impl.ir.ConstantInt.i1;
import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.Instruction.Opcode.ADD;
import static impl.ir.Instruction.Opcode.MUL;
import static impl.ir.Instruction.Opcode.SDIV;
import static impl.ir.Instruction.Opcode.SREM;

public final class DCETest {
    public static void main(String[] args) {
        IRModule module = new IRModule();
        Function read = module.addFunction("read", I32, List.of());
        Function write = module.addFunction("write", I32, List.of(I32));
        Function main = module.addFunction("main0", I32, List.of());
        IRBuilder builder = new IRBuilder(main);
        BasicBlock entry = main.addBlock("entry");
        builder.positionAtEnd(entry);

        Instruction unusedRead = builder.createCall(read, List.of());
        Instruction observedRead = builder.createCall(read, List.of());
        Instruction deadProduct = builder.createBinary(MUL, observedRead, i32(123));
        Instruction deadSum = builder.createBinary(ADD, deadProduct, deadProduct);
        Instruction slot = builder.createAlloca(I32);
        Instruction store = builder.createStore(i32(2), slot);
        Instruction load = builder.createLoad(I32, slot);
        Instruction division = builder.createBinary(SDIV, observedRead, i32(2));
        Instruction remainder = builder.createBinary(SREM, observedRead, i32(2));
        Instruction output = builder.createCall(write, List.of(observedRead));
        Instruction ret = builder.createRet(i32(0));

        Function phiFunction = module.addFunction("dead_phi", I32, List.of());
        BasicBlock phiEntry = phiFunction.addBlock("entry");
        BasicBlock join = phiFunction.addBlock("join");
        IRBuilder phiBuilder = new IRBuilder(phiFunction);
        phiBuilder.positionAtEnd(phiEntry);
        Instruction deadInput = phiBuilder.createBinary(ADD, i32(1), i32(2));
        Instruction branch = phiBuilder.createCondBr(i1(true), join, join);
        phiBuilder.positionAtEnd(join);
        PhiInst deadPhi = phiBuilder.createPhi(I32);
        deadPhi.addIncoming(phiEntry, deadInput);
        deadPhi.addIncoming(phiEntry, deadInput);
        phiBuilder.createRet(i32(7));

        IRPrinter printer = new IRPrinter();
        if (args.length == 1 && args[0].equals("before")) {
            System.out.print(printer.print(module));
            return;
        }

        DCE dce = new DCE();
        check(dce.run(module), "first run removes dead instructions");
        check(deadSum.parent() == null && deadProduct.parent() == null, "delete the entire dead chain");
        check(deadPhi.parent() == null && deadInput.parent() == null, "delete a dead Phi and its inputs");
        check(entry.instructions().equals(List.of(unusedRead, observedRead, slot, store, load, division, remainder,
                output, ret)), "preserve I/O, memory, potentially unsafe operations and the return");
        check(phiEntry.terminator() == branch, "preserve the CFG");
        String stable = printer.print(module);
        check(!dce.run(module) && stable.equals(printer.print(module)), "second run must be a no-op");
        System.out.print(stable);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
