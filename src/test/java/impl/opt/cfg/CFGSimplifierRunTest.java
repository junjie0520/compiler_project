package impl.opt.cfg;

import impl.ir.BasicBlock;
import impl.ir.ConstantInt;
import impl.ir.Function;
import impl.ir.IRBuilder;
import impl.ir.IRModule;
import impl.ir.IRPrinter;
import impl.ir.Instruction;
import impl.ir.PhiInst;
import impl.ir.Value;

import java.util.List;

import static impl.ir.ConstantInt.i1;
import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I1;
import static impl.ir.IRType.Scalar.I32;

public final class CFGSimplifierRunTest {
    public static void main(String[] args) {
        IRModule module = new IRModule();
        Function declaration = module.addFunction("external", I32, List.of());
        Function cascade = buildCascade(module);
        Function deadOnly = buildDeadOnly(module);
        IRPrinter printer = new IRPrinter();
        if (args.length == 1 && args[0].equals("before")) {
            System.out.print(printer.print(module));
            return;
        }

        CFGSimplifier simplifier = new CFGSimplifier();
        check(simplifier.run(module), "report that the module changed");
        check(declaration.isDeclaration(), "skip function declarations");
        check(cascade.blocks().equals(List.of(cascade.entry())), "fold all branches, Phis and jump blocks");
        check(cascade.entry().instructions().size() == 1
                && cascade.entry().terminator().opcode() == Instruction.Opcode.RET
                && cascade.entry().terminator().operand(0) instanceof ConstantInt value
                && value.value() == 7, "retain the value on the selected path");
        check(deadOnly.blocks().equals(List.of(deadOnly.entry())), "also clean later functions");
        String stable = printer.print(module);
        check(!simplifier.run(module) && printer.print(module).equals(stable), "second run is a no-op");
        System.out.print(stable);
    }

    private static Function buildCascade(IRModule module) {
        Function function = module.addFunction("cascade", I32, List.of(I1));
        BasicBlock entry = function.addBlock("entry");
        BasicBlock choose = function.addBlock("choose");
        BasicBlock hop = function.addBlock("hop");
        BasicBlock alternative = function.addBlock("alternative");
        BasicBlock exit = function.addBlock("exit");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        builder.createCondBr(function.parameters().get(0), choose, choose);
        builder.positionAtEnd(choose);
        PhiInst condition = builder.createPhi(I1);
        Value truth = i1(true);
        condition.addIncoming(entry, truth);
        condition.addIncoming(entry, truth);
        builder.createCondBr(condition, hop, alternative);
        builder.positionAtEnd(hop);
        builder.createBr(exit);
        builder.positionAtEnd(alternative);
        builder.createBr(exit);
        builder.positionAtEnd(exit);
        PhiInst result = builder.createPhi(I32);
        result.addIncoming(hop, i32(7));
        result.addIncoming(alternative, i32(8));
        builder.createRet(result);
        return function;
    }

    private static Function buildDeadOnly(IRModule module) {
        Function function = module.addFunction("dead_only", I32, List.of());
        BasicBlock entry = function.addBlock("entry");
        BasicBlock dead = function.addBlock("dead");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        builder.createRet(i32(3));
        builder.positionAtEnd(dead);
        builder.createRet(i32(99));
        return function;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
