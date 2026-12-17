package impl.probe.c;

import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.IRBuilder;
import impl.ir.IRModule;
import impl.ir.IRPrinter;
import impl.ir.Instruction;
import impl.ir.PhiInst;
import impl.ir.Value;

import java.util.List;

import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.Instruction.Opcode.ADD;
import static impl.ir.Instruction.Opcode.MUL;

/** Prints the positive fixture for LLVM verification after checking insertion invariants. */
public final class PositionBeforeTest {
    public static void main(String[] args) {
        rejectInvalidInsertionsBeforeRegisteringUses();
        System.out.print(new IRPrinter().print(buildPositiveFixture()));
    }

    private static IRModule buildPositiveFixture() {
        IRModule module = new IRModule();
        Function function = module.addFunction("f", I32, List.of());
        BasicBlock entry = function.addBlock("entry");
        BasicBlock exit = function.addBlock("exit");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        builder.createBr(exit);
        builder.positionAtEnd(exit);
        Instruction ret = builder.createRet(i32(0));

        IRBuilder anchored = new IRBuilder(function);
        anchored.positionAtEnd(entry);
        anchored.positionBefore(ret);
        Instruction x = anchored.createBinary(ADD, i32(1), i32(2));
        Instruction y = anchored.createBinary(MUL, x, x);
        PhiInst phi = anchored.createPhi(I32);
        phi.addIncoming(entry, i32(4));
        ret.setOperand(0, y);

        check(anchored.insertionBlock() == exit && x.parent() == exit, "insertion switched blocks");
        check(exit.instructions().equals(List.of(phi, x, y, ret)), "Phi prefix and insertion order");
        check(x.uses().size() == 2 && exit.terminator() == ret, "Use links and terminator");
        expect(IllegalStateException.class, () -> builder.createBinary(ADD, i32(1), i32(1)));
        return module;
    }

    private static void rejectInvalidInsertionsBeforeRegisteringUses() {
        IRModule module = new IRModule();
        Function function = module.addFunction("invalid", I32, List.of());
        BasicBlock entry = function.addBlock("entry");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        PhiInst phi = builder.createPhi(I32);
        expect(IllegalArgumentException.class, () -> builder.positionBefore(phi));

        Instruction anchor = builder.createBinary(ADD, i32(1), i32(2));
        builder.positionBefore(anchor);
        Value input = i32(5);
        expect(IllegalStateException.class, () -> builder.createRet(input));
        expect(IllegalStateException.class, () -> builder.createBr(entry));
        check(entry.instructions().equals(List.of(phi, anchor)) && input.uses().isEmpty(),
                "reject inserted terminators without side effects");

        anchor.eraseFromParent();
        expect(IllegalStateException.class, () -> builder.createBinary(ADD, input, input));
        check(entry.instructions().equals(List.of(phi)) && input.uses().isEmpty(),
                "reject a deleted anchor without leaking Uses");

        builder.positionAtEnd(entry);
        Instruction ret = builder.createRet(input);
        check(entry.terminator() == ret && input.uses().size() == 1, "end positioning clears the anchor");
    }

    private static void expect(Class<? extends RuntimeException> type, Runnable action) {
        try {
            action.run();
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
