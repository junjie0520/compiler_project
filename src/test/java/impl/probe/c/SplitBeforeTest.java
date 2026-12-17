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

public final class SplitBeforeTest {
    public static void main(String[] args) {
        IRModule module = new IRModule();
        splitParallelEdges(module);
        splitSelfLoopAtTerminator(module);
        splitBeforeReturn(module);
        rejectMalformedPhiBeforeEditing();
        System.out.print(new IRPrinter().print(module));
    }

    private static void splitParallelEdges(IRModule module) {
        Function function = module.addFunction("parallel", I32, List.of());
        BasicBlock entry = function.addBlock("entry");
        BasicBlock join = function.addBlock("join");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        Instruction prefix = builder.createBinary(ADD, i32(1), i32(2));
        Instruction at = builder.createBinary(ADD, prefix, i32(4));
        Instruction.Branch branch = builder.createCondBr(i1(true), join, join);
        builder.positionAtEnd(join);
        PhiInst phi = builder.createPhi(I32);
        phi.addIncoming(entry, at);
        phi.addIncoming(entry, at);
        builder.createRet(phi);
        List<Use> originalUses = List.copyOf(at.uses());

        BasicBlock continuation = IREditor.splitBefore(at, "continuation");
        check(function.entry() == entry && entry.instructions().get(0) == prefix, "entry and prefix preserved");
        check(((Instruction.Branch) entry.terminator()).targets().equals(List.of(continuation)), "entry branches to suffix");
        check(continuation.instructions().equals(List.of(at, branch)), "moved original suffix in order");
        check(at.parent() == continuation && branch.parent() == continuation, "updated parents");
        check(phi.operandCount() == 2 && phi.incomingBlock(0) == continuation
                && phi.incomingBlock(1) == continuation, "relabeled both parallel edges");
        check(phi.operand(0) == at && phi.operand(1) == at && List.copyOf(at.uses()).equals(originalUses),
                "preserved incoming values and Use identities");
    }

    private static void splitSelfLoopAtTerminator(IRModule module) {
        Function function = module.addFunction("loop", I32, List.of());
        BasicBlock entry = function.addBlock("entry");
        BasicBlock loop = function.addBlock("loop");
        BasicBlock exit = function.addBlock("exit");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        builder.createBr(loop);
        builder.positionAtEnd(loop);
        PhiInst phi = builder.createPhi(I32);
        Value initial = i32(0);
        phi.addIncoming(entry, initial);
        Instruction next = builder.createBinary(ADD, phi, i32(1));
        Instruction.Branch back = builder.createCondBr(
                builder.createICmp(Instruction.Predicate.SLT, next, i32(2)), loop, exit);
        phi.addIncoming(loop, next);
        builder.positionAtEnd(exit);
        builder.createRet(next);

        BasicBlock continuation = IREditor.splitBefore(back, "latch");
        check(phi.parent() == loop && continuation.instructions().equals(List.of(back)), "split at terminator");
        check(phi.incomingBlock(0) == entry && phi.operand(0) == initial, "unrelated entry input preserved");
        check(phi.incomingBlock(1) == continuation && phi.operand(1) == next, "relabeled original self-edge");
    }

    private static void splitBeforeReturn(IRModule module) {
        Function function = module.addFunction("returns", I32, List.of());
        IRBuilder builder = new IRBuilder(function);
        BasicBlock entry = function.addBlock("entry");
        builder.positionAtEnd(entry);
        Instruction ret = builder.createRet(i32(3));
        BasicBlock continuation = IREditor.splitBefore(ret, "return");
        check(function.entry() == entry && continuation.terminator() == ret && ret.parent() == continuation,
                "preserved return and original entry");
    }

    private static void rejectMalformedPhiBeforeEditing() {
        Function function = new IRModule().addFunction("invalid", I32, List.of());
        BasicBlock entry = function.addBlock("entry");
        BasicBlock join = function.addBlock("join");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        Instruction.Branch branch = builder.createCondBr(i1(true), join, join);
        builder.positionAtEnd(join);
        PhiInst phi = builder.createPhi(I32);
        phi.addIncoming(entry, i32(7));
        builder.createRet(phi);

        expect(IllegalStateException.class, () -> IREditor.splitBefore(branch, "invalid"));
        expect(IllegalArgumentException.class, () -> IREditor.splitBefore(phi, "invalid"));
        check(function.blocks().equals(List.of(entry, join)) && branch.parent() == entry
                && phi.incomingBlock(0) == entry && phi.operandCount() == 1, "invalid split made no edits");
    }

    private static void expect(Class<? extends RuntimeException> type, Runnable edit) {
        try {
            edit.run();
        } catch (RuntimeException error) {
            if (type.isInstance(error)) return;
            throw error;
        }
        throw new AssertionError("expected " + type.getSimpleName());
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
