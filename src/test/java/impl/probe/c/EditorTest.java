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

import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.Instruction.Opcode.ADD;
import static impl.ir.Instruction.Opcode.MUL;

/** Writes the edited fixture to stdout for verification with LLVM. */
public final class EditorTest {
    public static void main(String[] args) {
        IRModule module = new IRModule();
        Function function = module.addFunction("f", I32, List.of());
        BasicBlock entry = function.addBlock("entry");
        BasicBlock exit = function.addBlock("exit");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        Instruction branch = builder.createBr(exit);
        builder.positionAtEnd(exit);
        PhiInst phi = builder.createPhi(I32);
        phi.addIncoming(entry, i32(0));
        Value operand = i32(1);
        Instruction x = builder.createBinary(ADD, operand, i32(2));
        Instruction independent = builder.createBinary(ADD, i32(4), i32(5));
        Instruction y = builder.createBinary(MUL, x, x);
        Instruction ret = builder.createRet(y);

        List<Use> users = List.copyOf(x.uses());
        List<Use> operandUses = List.copyOf(operand.uses());
        IREditor.moveBefore(x, y);
        check(exit.instructions().equals(List.of(phi, independent, x, y, ret)), "move later in the same block");
        IREditor.moveBefore(x, y);
        IREditor.moveBefore(x, x);
        check(exit.instructions().equals(List.of(phi, independent, x, y, ret)), "adjacent and self moves");
        IREditor.moveBefore(x, independent);
        check(exit.instructions().equals(List.of(phi, x, independent, y, ret)), "move earlier in the same block");

        IREditor.moveBefore(x, branch);
        check(entry.instructions().equals(List.of(x, branch)) && x.parent() == entry, "move to another block");
        check(exit.instructions().equals(List.of(phi, independent, y, ret)), "remove from the old block");
        check(List.copyOf(x.uses()).equals(users) && List.copyOf(operand.uses()).equals(operandUses)
                && y.operand(0) == x && y.operand(1) == x, "preserve the original Use objects");

        Function otherFunction = module.addFunction("g", I32, List.of());
        IRBuilder otherBuilder = new IRBuilder(otherFunction);
        otherBuilder.positionAtEnd(otherFunction.addBlock("entry"));
        Instruction foreignRet = otherBuilder.createRet(i32(0));
        builder.positionBefore(ret);
        Instruction erased = builder.createBinary(ADD, i32(1), i32(2));
        erased.eraseFromParent();

        IRPrinter printer = new IRPrinter();
        String beforeRejectedEdits = printer.print(module);
        expect(IllegalArgumentException.class, () -> IREditor.moveBefore(x, foreignRet));
        expect(IllegalArgumentException.class, () -> IREditor.moveBefore(x, phi));
        expect(IllegalArgumentException.class, () -> IREditor.moveBefore(phi, x));
        expect(IllegalArgumentException.class, () -> IREditor.moveBefore(ret, x));
        expect(IllegalStateException.class, () -> IREditor.moveBefore(x, erased));
        expect(IllegalStateException.class, () -> IREditor.moveBefore(erased, x));
        String afterRejectedEdits = printer.print(module);
        check(afterRejectedEdits.equals(beforeRejectedEdits), "failed moves must leave the IR unchanged");
        System.out.print(afterRejectedEdits);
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
