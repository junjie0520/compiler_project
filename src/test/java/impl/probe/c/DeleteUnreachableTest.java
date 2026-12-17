package impl.probe.c;

import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.IRBuilder;
import impl.ir.IREditor;
import impl.ir.IRModule;
import impl.ir.IRPrinter;
import impl.ir.Instruction;
import impl.ir.PhiInst;
import impl.ir.Use;
import impl.ir.Value;

import java.util.List;

import static impl.ir.ConstantInt.i1;
import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.Instruction.Opcode.ADD;

public final class DeleteUnreachableTest {
    public static void main(String[] args) {
        IRModule module = new IRModule();
        deleteDeadCycle(module);
        rejectSurvivingUse(false);
        rejectSurvivingUse(true);
        check(!IREditor.deleteUnreachable(module.addFunction("external", I32, List.of())),
                "skip function declarations");
        System.out.print(new IRPrinter().print(module));
    }

    private static void deleteDeadCycle(IRModule module) {
        Function function = module.addFunction("f", I32, List.of());
        BasicBlock entry = function.addBlock("entry");
        BasicBlock live = function.addBlock("live");
        BasicBlock header = function.addBlock("dead.header");
        BasicBlock latch = function.addBlock("dead.latch");
        BasicBlock deadExit = function.addBlock("dead.exit");
        BasicBlock exit = function.addBlock("exit");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        builder.createBr(live);
        builder.positionAtEnd(live);
        builder.createCondBr(i1(true), exit, exit);
        builder.positionAtEnd(header);
        PhiInst deadPhi = builder.createPhi(I32);
        builder.createBr(latch);
        builder.positionAtEnd(latch);
        Value increment = i32(1);
        Instruction next = builder.createBinary(ADD, deadPhi, increment);
        builder.createCondBr(i1(true), header, deadExit);
        deadPhi.addIncoming(latch, next);
        builder.positionAtEnd(deadExit);
        builder.createCondBr(i1(true), exit, exit);
        builder.positionAtEnd(exit);
        PhiInst result = builder.createPhi(I32);
        Value liveValue = i32(7);
        result.addIncoming(deadExit, next);
        result.addIncoming(live, liveValue);
        result.addIncoming(deadExit, next);
        result.addIncoming(live, liveValue);
        builder.createRet(result);
        List<Use> liveUses = List.copyOf(liveValue.uses());

        check(IREditor.deleteUnreachable(function), "expected dead region to be deleted");
        check(function.blocks().equals(List.of(entry, live, exit)), "kept reachable blocks in order");
        check(deadPhi.parent() == null && next.parent() == null && deadPhi.uses().isEmpty()
                && next.uses().isEmpty() && increment.uses().isEmpty(), "disconnected and erased dead cycle");
        check(result.operandCount() == 2 && result.incomingBlock(0) == live && result.incomingBlock(1) == live
                && result.operand(0) == liveValue && result.operand(1) == liveValue, "preserved parallel live inputs");
        check(List.copyOf(liveValue.uses()).equals(liveUses) && liveUses.get(0).index() == 0
                && liveUses.get(1).index() == 1, "preserved live Use objects and updated their indexes");
        check(!IREditor.deleteUnreachable(function), "second run should be unchanged");
    }

    private static void rejectSurvivingUse(boolean useInPhi) {
        IRModule module = new IRModule();
        Function function = module.addFunction("invalid", I32, List.of());
        BasicBlock entry = function.addBlock("entry");
        BasicBlock dead = function.addBlock("dead");
        BasicBlock exit = function.addBlock("exit");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(dead);
        Instruction deadValue = builder.createBinary(ADD, i32(1), i32(2));
        builder.createBr(exit);
        builder.positionAtEnd(entry);
        builder.createBr(exit);
        builder.positionAtEnd(exit);
        if (useInPhi) {
            PhiInst phi = builder.createPhi(I32);
            phi.addIncoming(dead, deadValue);
            phi.addIncoming(entry, deadValue);
            builder.createRet(phi);
        } else {
            builder.createRet(deadValue);
        }

        IRPrinter printer = new IRPrinter();
        String original = printer.print(module);
        List<Use> uses = List.copyOf(deadValue.uses());
        try {
            IREditor.deleteUnreachable(function);
            throw new AssertionError("expected a live reference to a dead definition to be rejected");
        } catch (IllegalStateException expected) {
            check(printer.print(module).equals(original) && List.copyOf(deadValue.uses()).equals(uses),
                    "rejected edit preserved the IR and Use objects");
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
