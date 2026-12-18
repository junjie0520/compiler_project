package impl.probe.c;

import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.GlobalVariable;
import impl.ir.IRBuilder;
import impl.ir.IRModule;
import impl.ir.IRPrinter;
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
        Function small = buildLoop(module, "small", 3, false, null, true);
        Function zero = buildLoop(module, "zero", 0, false, null, true);
        Function early = earlyReturn(module);
        IRPrinter printer = new IRPrinter();
        if (args[0].equals("before")) {
            System.out.print(printer.print(module));
            return;
        }

        int factor = Integer.parseInt(args[0]);
        BasicBlock oldSumHeader = new LoopInfo(sum).loops().get(0).header();
        Instruction oldEarlyBranch = early.blocks().get(1).terminator();
        LoopUnroll pass = new LoopUnroll(factor);
        check(pass.run(module), "expected loop transformations");
        check(new LoopInfo(sum).loops().size() == 2 && sum.blocks().contains(oldSumHeader), "retain a remainder loop");
        check(sum.blocks().stream().anyMatch(block -> block.nameHint().endsWith(".unroll.body")
                && block.instructions().size() == 2 * factor + 1), "clone the requested number of iterations");
        check(new LoopInfo(chain).loops().size() == 2 && new LoopInfo(memory).loops().size() == 2,
                "unroll loops with multiple states and ordered memory");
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
        if (memory != null) b.createStore(i32(0), memory);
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
        if (memory != null) {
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
