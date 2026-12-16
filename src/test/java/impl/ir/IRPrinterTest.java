package impl.ir;

import java.util.List;

import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.IRType.Scalar.VOID;
import static impl.ir.Instruction.Opcode.ADD;
import static impl.ir.Instruction.Opcode.MUL;
import static impl.ir.Instruction.Opcode.SDIV;
import static impl.ir.Instruction.Opcode.SREM;
import static impl.ir.Instruction.Opcode.SUB;

/** Prints a module to stdout for LLVM verification and execution. */
public final class IRPrinterTest {
    public static void main(String[] args) {
        IRModule module = StructuredIRTest.buildFunctionWithLoopAndMemory();
        IRType.Struct pair = new IRType.Struct("Pair");

        Function zeroPair = module.addFunction("zeroPair", pair, List.of());
        IRBuilder builder = atEntry(zeroPair);
        builder.createRet(new ZeroInitializer(pair));

        Function noOp = module.addFunction("noOp", VOID, List.of());
        atEntry(noOp).createRetVoid();

        Function fill = module.functions().stream()
                .filter(function -> function.name().equals("fill")).findFirst().orElseThrow();
        Function main = module.addFunction("main0", I32, List.of());
        builder = atEntry(main);
        builder.createCall(noOp, List.of());
        builder.createCall(zeroPair, List.of());
        Value difference = builder.createBinary(SUB, i32(8), i32(2));
        Value product = builder.createBinary(MUL, difference, i32(3));
        Value quotient = builder.createBinary(SDIV, product, i32(2));
        Value remainder = builder.createBinary(SREM, quotient, i32(6));
        Value comparison = builder.createICmp(Instruction.Predicate.EQ, remainder, i32(0));
        Value limit = builder.createBinary(ADD, remainder, builder.createZExt(comparison));
        builder.createCall(fill, List.of(limit));
        builder.createRet(i32(0));

        IRPrinter printer = new IRPrinter();
        String ir = printer.print(module);
        if (!printer.print(module).equals(ir)) throw new AssertionError("printing must be deterministic");
        requireLine(ir, "declare i32 @write(i32)");
        requireLine(ir, "%struct.Pair = type { i32, [4 x i32] }");
        requireLine(ir, "@pair = global %struct.Pair zeroinitializer");
        requireLine(ir, "define i32 @fill(i32 %p0) {");
        requireLine(ir, "entry:");
        requireLine(ir, "  %t0 = alloca i32");
        requireLine(ir, "  br label %bb0");
        requireLine(ir, "bb0:");
        requireLine(ir, "  %t3 = phi i32 [ 0, %entry ], [ %t6, %bb1 ]");
        requireLine(ir, "  ret %struct.Pair zeroinitializer");
        requireLine(ir, "  call void @noOp()");
        System.out.print(ir);
    }

    private static IRBuilder atEntry(Function function) {
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(function.addBlock("entry"));
        return builder;
    }

    private static void requireLine(String ir, String expected) {
        if (ir.lines().noneMatch(expected::equals)) throw new AssertionError("missing line " + expected);
    }
}
