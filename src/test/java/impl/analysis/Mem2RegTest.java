package impl.analysis;

import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.IRBuilder;
import impl.ir.IRModule;
import impl.ir.Instruction;
import impl.ir.PhiInst;
import impl.ir.Value;

import java.util.List;

import static impl.ir.ConstantInt.i1;
import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.IRType.Scalar.PTR;
import static impl.ir.Instruction.Opcode.ADD;

public final class Mem2RegTest {
    public static void main(String[] args) {
        promoteLoopCarriedValue();
        promoteWithParallelEdges();
        keepSlotIfAnIncomingValueIsMissing(false);
        keepSlotIfAnIncomingValueIsMissing(true);
        keepEscapingSlot();
        System.out.println("[PASS] Mem2Reg loop, parallel edges, uninitialized and unreachable paths, and escaping slot");
    }

    private static void promoteLoopCarriedValue() {
        Function function = newFunction();
        BasicBlock entry = function.addBlock("entry");
        BasicBlock header = function.addBlock("header");
        BasicBlock body = function.addBlock("body");
        BasicBlock exit = function.addBlock("exit");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        Value slot = builder.createAlloca(I32);
        Value initial = i32(0);
        builder.createStore(initial, slot);
        builder.createBr(header);
        builder.positionAtEnd(header);
        Value current = builder.createLoad(I32, slot);
        builder.createCondBr(builder.createICmp(Instruction.Predicate.SLT, current, i32(4)), body, exit);
        builder.positionAtEnd(body);
        Instruction next = builder.createBinary(ADD, builder.createLoad(I32, slot), i32(1));
        builder.createStore(next, slot);
        builder.createBr(header);
        builder.positionAtEnd(exit);
        Instruction ret = builder.createRet(builder.createLoad(I32, slot));

        Mem2Reg pass = new Mem2Reg();
        check(pass.run(function), "loop scalar was not promoted");
        PhiInst phi = (PhiInst) header.instructions().get(0);
        check(phi.operandCount() == 2 && phi.incomingBlock(0) == entry && phi.operand(0) == initial
                && phi.incomingBlock(1) == body && phi.operand(1) == next, "loop Phi inputs");
        check(next.operand(0) == phi && ret.operand(0) == phi, "loads were not replaced by the Phi");
        check(entry.instructions().size() == 1 && slot.uses().isEmpty(), "slot accesses were not erased");
        check(!pass.run(function), "a second run should leave the optimized loop alone");
    }

    private static void promoteWithParallelEdges() {
        Function function = newFunction();
        BasicBlock entry = function.addBlock("entry");
        BasicBlock left = function.addBlock("left");
        BasicBlock right = function.addBlock("right");
        BasicBlock join = function.addBlock("join");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        Value slot = builder.createAlloca(I32);
        builder.createCondBr(i1(true), left, right);
        builder.positionAtEnd(left);
        Value leftValue = i32(3);
        builder.createStore(leftValue, slot);
        builder.createCondBr(i1(false), join, join);
        builder.positionAtEnd(right);
        Value rightValue = i32(4);
        builder.createStore(rightValue, slot);
        builder.createBr(join);
        builder.positionAtEnd(join);
        Instruction ret = builder.createRet(builder.createLoad(I32, slot));

        check(new Mem2Reg().run(function), "diamond scalar was not promoted");
        PhiInst phi = (PhiInst) ret.operand(0);
        int leftEdges = 0;
        int rightEdges = 0;
        for (int i = 0; i < phi.operandCount(); i++) {
            if (phi.incomingBlock(i) == left && phi.operand(i) == leftValue) leftEdges++;
            if (phi.incomingBlock(i) == right && phi.operand(i) == rightValue) rightEdges++;
        }
        check(phi.operandCount() == 3 && leftEdges == 2 && rightEdges == 1, "parallel Phi inputs");
    }

    private static void keepSlotIfAnIncomingValueIsMissing(boolean unreachablePredecessor) {
        Function function = newFunction();
        BasicBlock entry = function.addBlock("entry");
        BasicBlock left = function.addBlock("left");
        BasicBlock right = function.addBlock("right");
        BasicBlock join = function.addBlock("join");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        Instruction slot = builder.createAlloca(I32);
        builder.createCondBr(i1(true), left, unreachablePredecessor ? right : join);
        builder.positionAtEnd(left);
        builder.createStore(i32(3), slot);
        builder.createBr(join);
        builder.positionAtEnd(right);
        if (unreachablePredecessor) builder.createStore(i32(4), slot);
        builder.createBr(join);
        if (unreachablePredecessor) {
            builder.positionAtEnd(function.addBlock("dead"));
            builder.createBr(join);
        }
        builder.positionAtEnd(join);
        Instruction load = builder.createLoad(I32, slot);
        builder.createRet(load);

        check(!new Mem2Reg().run(function), "slot with a missing incoming value was promoted");
        check(slot.parent() == entry && join.instructions().get(0) == load, "rejected slot was modified");
    }

    private static void keepEscapingSlot() {
        Function function = newFunction();
        Function external = function.module().addFunction("external", I32, List.of(PTR));
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(function.addBlock("entry"));
        Value slot = builder.createAlloca(I32);
        builder.createStore(i32(3), slot);
        builder.createCall(external, List.of(slot));
        builder.createRet(builder.createLoad(I32, slot));

        check(!new Mem2Reg().run(function), "escaping slot was promoted");
        check(slot.uses().size() == 3, "escaping slot uses were modified");
    }

    private static Function newFunction() {
        return new IRModule().addFunction("f", I32, List.of());
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
