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
import impl.opt.loop.LoopInfo;
import impl.opt.loop.LoopUnroll;

import java.util.List;

import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I1;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.Instruction.Opcode.ADD;
import static impl.ir.Instruction.Opcode.MUL;

public final class LoopUnrollTest {
    public static void main(String[] args) {
        IRModule module = new IRModule();
        GlobalVariable global = module.addGlobal("g", I32);
        Function sum = buildLoop(module, "sum", null, false, null, false);
        Function chain = buildLoop(module, "chain", null, true, null, false);
        Function memory = buildLoop(module, "mem", null, false, global, false);
        GlobalVariable array = module.addGlobal("values", new IRType.Array(48, I32));
        Function reduce = buildLoop(module, "reduce", 48, false, array, true);
        Function small = buildLoop(module, "small", 3, false, null, true);
        Function zero = buildLoop(module, "zero", 0, false, null, true);
        Function exact = buildLoop(module, "exact", 48, true, null, true);
        Function odd = buildLoop(module, "odd", 13, true, null, true);
        Function early = earlyReturn(module);
        IRPrinter printer = new IRPrinter();
        if (args[0].equals("before")) {
            System.out.print(printer.print(module));
            return;
        }

        boolean adaptive = args[0].equals("adaptive");
        int factor = adaptive ? 4 : Integer.parseInt(args[0]);
        BasicBlock oldSumHeader = new LoopInfo(sum).loops().get(0).header();
        Instruction oldEarlyBranch = early.blocks().get(1).terminator();
        LoopUnroll pass = adaptive ? new LoopUnroll() : new LoopUnroll(factor);
        check(pass.run(module), "expected loop transformations");
        check(new LoopInfo(sum).loops().size() == 2 && sum.blocks().contains(oldSumHeader), "retain a remainder loop");
        check(sum.blocks().stream().anyMatch(block -> block.nameHint().endsWith(".unroll.body")
                && block.instructions().stream().filter(i -> i.opcode() == ADD).count() == 2 * factor
                && ((Instruction.Branch) block.terminator()).targets().get(0) == block),
                "clone the requested number of iterations and test at the bottom");
        check(new LoopInfo(chain).loops().size() == 2 && new LoopInfo(memory).loops().size() == 2,
                "unroll loops with multiple states and ordered memory");
        int memoryFactor = adaptive ? 2 : factor;
        check(memory.blocks().stream().anyMatch(block -> block.nameHint().endsWith(".unroll.body")
                && block.instructions().stream().filter(i -> i.opcode() == Instruction.Opcode.STORE).count() == memoryFactor),
                "limit adaptive expansion of memory loops");
        int readFactor = adaptive ? 8 : factor;
        BasicBlock group = new LoopInfo(reduce).loops().get(0).header();
        check(group.instructions().stream().filter(inst -> inst instanceof Instruction.Gep gep
                && gep.sourceType() == I32 && gep.operandCount() == 2).count() == readFactor - 1,
                "reuse the first array address with element offsets for subsequent reads");
        check(new LoopInfo(exact).loops().size() == 1 && new LoopInfo(exact).loops().get(0).members().size() == 1,
                "a divisible constant bound needs only a rotated group loop");
        check(new LoopInfo(odd).loops().size() == 2, "an odd bound still needs the tail");
        check(new LoopInfo(small).loops().isEmpty() && new LoopInfo(zero).loops().isEmpty(),
                "fully unroll small constant and zero-trip loops");
        check(early.blocks().size() == 6 && early.blocks().get(1).terminator() == oldEarlyBranch,
                "skip a loop with an early return");
        String after = printer.print(module);
        check(!pass.run(module) && after.equals(printer.print(module)), "avoid recursively unrolling the generated loops");
        System.out.print(after);
    }

    private static Function buildLoop(IRModule module, String name, Integer trips, boolean dependentSum,
                                      GlobalVariable memory, boolean withExitPhi) {
        Function function = module.addFunction(name, I32, withExitPhi ? List.of(I1) : List.of(I32));
        BasicBlock entry = function.addBlock("entry");
        BasicBlock pre = withExitPhi ? function.addBlock("pre") : entry;
        BasicBlock other = withExitPhi ? function.addBlock("other") : null;
        BasicBlock header = function.addBlock("header");
        BasicBlock body = function.addBlock("body");
        BasicBlock exit = function.addBlock("exit");
        IRBuilder b = new IRBuilder(function);
        if (withExitPhi) {
            b.positionAtEnd(entry);
            b.createCondBr(function.parameters().get(0), pre, other);
            b.positionAtEnd(other);
            b.createBr(exit);
        }
        b.positionAtEnd(pre);
        if (memory != null && memory.storedType() == I32) b.createStore(i32(0), memory);
        b.createBr(header);
        b.positionAtEnd(header);
        PhiInst i = b.createPhi(I32);
        PhiInst sum = b.createPhi(I32);
        Value bound = trips == null ? function.parameters().get(0) : i32(trips);
        Value comparison = b.createICmp(Instruction.Predicate.SLT, i, bound);
        Value widened = b.createZExt(comparison);
        b.createCondBr(b.createICmp(Instruction.Predicate.NE, widened, i32(0)), body, exit);
        b.positionAtEnd(body);
        Value next = b.createBinary(ADD, i, i32(1));
        Value accumulator = dependentSum ? b.createBinary(MUL, sum, i32(3)) : sum;
        Value addition = i;
        if (memory != null && memory.storedType() instanceof IRType.Array array) {
            addition = b.createLoad(I32, b.createGep(array, memory, List.of(i32(0), i)));
        } else if (memory != null) {
            Value previous = b.createLoad(I32, memory);
            addition = b.createBinary(ADD, previous, i);
            b.createStore(addition, memory);
        }
        Value result = b.createBinary(ADD, accumulator, addition);
        b.createBr(header);
        // Use both incoming orders to ensure matching is by predecessor.
        i.addIncoming(body, next);
        i.addIncoming(pre, i32(0));
        sum.addIncoming(pre, i32(0));
        sum.addIncoming(body, result);
        b.positionAtEnd(exit);
        if (withExitPhi) {
            PhiInst resultPhi = b.createPhi(I32);
            resultPhi.addIncoming(other, i32(41));
            resultPhi.addIncoming(header, sum);
            b.createRet(resultPhi);
        } else {
            b.createRet(sum);
        }
        return function;
    }

    private static Function earlyReturn(IRModule module) {
        Function f = module.addFunction("early_return", I32, List.of(I32));
        BasicBlock entry = f.addBlock("entry");
        BasicBlock header = f.addBlock("header");
        BasicBlock body = f.addBlock("body");
        BasicBlock latch = f.addBlock("latch");
        BasicBlock early = f.addBlock("early");
        BasicBlock exit = f.addBlock("exit");
        IRBuilder b = new IRBuilder(f);
        b.positionAtEnd(entry);
        b.createBr(header);
        b.positionAtEnd(header);
        PhiInst index = b.createPhi(I32);
        index.addIncoming(entry, i32(0));
        b.createCondBr(b.createICmp(Instruction.Predicate.SLT, index, f.parameters().get(0)), body, exit);
        b.positionAtEnd(body);
        b.createCondBr(b.createICmp(Instruction.Predicate.EQ, index, i32(2)), early, latch);
        b.positionAtEnd(latch);
        index.addIncoming(latch, b.createBinary(ADD, index, i32(1)));
        b.createBr(header);
        b.positionAtEnd(early);
        b.createRet(i32(99));
        b.positionAtEnd(exit);
        b.createRet(index);
        return f;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
