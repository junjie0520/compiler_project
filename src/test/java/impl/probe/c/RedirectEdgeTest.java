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
import impl.ir.ZeroInitializer;

import java.util.List;
import java.util.Map;

import static impl.ir.ConstantInt.i1;
import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I32;

public final class RedirectEdgeTest {
    public static void main(String[] args) {
        IRModule module = new IRModule();
        moveOneOfTwoEdges(module);
        createParallelEdge(module);
        redirectUnconditionalEdge(module);
        System.out.print(new IRPrinter().print(module));
    }

    private static void moveOneOfTwoEdges(IRModule module) {
        Function function = module.addFunction("redirect", I32, List.of());
        BasicBlock from = function.addBlock("entry");
        BasicBlock oldTarget = function.addBlock("old");
        BasicBlock newTarget = function.addBlock("new");
        BasicBlock other = function.addBlock("other");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(from);
        Value condition = i1(false);
        Instruction.Branch oldBranch = builder.createCondBr(condition, oldTarget, oldTarget);
        builder.positionAtEnd(other);
        builder.createBr(newTarget);
        builder.positionAtEnd(oldTarget);
        PhiInst oldPhi = builder.createPhi(I32);
        Value oldValue = i32(7);
        oldPhi.addIncoming(from, oldValue);
        oldPhi.addIncoming(from, oldValue);
        Use firstUse = oldValue.uses().iterator().next();
        builder.createRet(oldPhi);
        builder.positionAtEnd(newTarget);
        PhiInst newPhi = builder.createPhi(I32);
        Value otherValue = i32(8);
        newPhi.addIncoming(other, otherValue);
        builder.createRet(newPhi);

        IRPrinter printer = new IRPrinter();
        String before = printer.print(module);
        List<Use> originalUses = List.copyOf(oldValue.uses());
        Value foreignParameter = new IRModule().addFunction("foreign", I32, List.of(I32)).parameters().get(0);
        expectRejected(() -> IREditor.redirectEdge(from, 1, newTarget, Map.of()));
        expectRejected(() -> IREditor.redirectEdge(from, 1, newTarget, Map.of(newPhi, i1(true))));
        expectRejected(() -> IREditor.redirectEdge(from, 1, newTarget, Map.of(newPhi, foreignParameter)));
        expectRejected(() -> IREditor.redirectEdge(from, 1, newTarget, Map.of(newPhi, i32(9), oldPhi, oldValue)));
        expectRejected(() -> IREditor.redirectEdge(from, 2, newTarget, Map.of(newPhi, i32(9))));
        IREditor.redirectEdge(from, 0, oldTarget, Map.of());
        check(printer.print(module).equals(before) && oldBranch == from.terminator()
                && List.copyOf(oldValue.uses()).equals(originalUses) && foreignParameter.uses().isEmpty(),
                "failed edits and same-target redirect preserve the IR");

        Value newValue = i32(9);
        IREditor.redirectEdge(from, 1, newTarget, Map.of(newPhi, newValue));
        Instruction.Branch newBranch = (Instruction.Branch) from.terminator();
        check(oldBranch.parent() == null && newBranch.targets().equals(List.of(oldTarget, newTarget))
                && newBranch.operand(0) == condition && condition.uses().size() == 1, "redirected only the false edge");
        check(oldPhi.operandCount() == 1 && oldPhi.operand(0) == oldValue && oldPhi.incomingBlock(0) == from
                && List.copyOf(oldValue.uses()).equals(List.of(firstUse)), "removed only the second old input");
        check(newPhi.operandCount() == 2 && newPhi.incomingBlock(0) == other && newPhi.operand(0) == otherValue
                && newPhi.incomingBlock(1) == from && newPhi.operand(1) == newValue, "added the new input");
    }

    private static void createParallelEdge(IRModule module) {
        Function function = module.addFunction("parallel", I32, List.of());
        BasicBlock from = function.addBlock("entry");
        BasicBlock oldTarget = function.addBlock("old");
        BasicBlock newTarget = function.addBlock("new");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(from);
        builder.createCondBr(i1(false), oldTarget, newTarget);
        builder.positionAtEnd(oldTarget);
        builder.createRet(i32(0));
        builder.positionAtEnd(newTarget);
        PhiInst phi = builder.createPhi(I32);
        phi.addIncoming(from, i32(0));
        builder.createRet(phi);

        Instruction original = from.terminator();
        expectRejected(() -> IREditor.redirectEdge(from, 0, newTarget, Map.of(phi, i32(1))));
        check(from.terminator() == original && phi.operandCount() == 1, "rejected conflicting parallel input");
        IREditor.redirectEdge(from, 0, newTarget, Map.of(phi, new ZeroInitializer(I32)));
        check(phi.operandCount() == 2 && phi.incomingBlock(0) == from && phi.incomingBlock(1) == from,
                "accepted equivalent zero values on parallel edges");
    }

    private static void redirectUnconditionalEdge(IRModule module) {
        Function function = module.addFunction("unconditional", I32, List.of());
        BasicBlock from = function.addBlock("entry");
        BasicBlock oldTarget = function.addBlock("old");
        BasicBlock newTarget = function.addBlock("new");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(from);
        builder.createBr(oldTarget);
        builder.positionAtEnd(oldTarget);
        builder.createRet(i32(0));
        builder.positionAtEnd(newTarget);
        builder.createRet(i32(1));

        IREditor.redirectEdge(from, 0, newTarget, Map.of());
        Instruction.Branch branch = (Instruction.Branch) from.terminator();
        check(branch.operandCount() == 0 && branch.targets().equals(List.of(newTarget)), "redirected the unconditional edge");
    }

    private static void expectRejected(Runnable edit) {
        try {
            edit.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("expected invalid redirect to be rejected");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
