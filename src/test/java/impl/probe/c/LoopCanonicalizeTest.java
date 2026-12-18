package impl.probe.c;

import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.IRBuilder;
import impl.ir.IRModule;
import impl.ir.IRPrinter;
import impl.ir.Instruction;
import impl.ir.PhiInst;
import impl.ir.Value;
import impl.opt.loop.LoopCanonicalize;
import impl.opt.loop.LoopInfo;
import impl.opt.loop.LoopInfo.Loop;

import java.util.List;

import static impl.ir.ConstantInt.i1;
import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I1;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.Instruction.Opcode.ADD;

public final class LoopCanonicalizeTest {
    public static void main(String[] args) {
        IRModule module = new IRModule();
        module.addFunction("declaration", I32, List.of());
        Function choices = twoInitialValues(module);
        Function guard = conditionalEntry(module);
        Function nested = nestedLoops(module);
        Function dead = unreachableEntry(module);
        IRPrinter printer = new IRPrinter();
        if (args.length == 1 && args[0].equals("before")) {
            System.out.print(printer.print(module));
            return;
        }

        List<BasicBlock> deadBlocks = List.copyOf(dead.blocks());
        LoopCanonicalize pass = new LoopCanonicalize();
        check(pass.run(module), "expected a change");
        checkChoices(choices);
        checkGuard(guard);
        List<Loop> loops = new LoopInfo(nested).loops();
        check(loops.size() == 2 && loops.stream().allMatch(loop -> loop.preheader() != null)
                && loops.get(1).members().contains(loops.get(0).preheader()), "canonicalized nested loops");
        check(dead.blocks().equals(deadBlocks) && onlyLoop(dead).preheader() == null, "leave unreachable entry intact");
        String after = printer.print(module);
        check(!pass.run(module) && after.equals(printer.print(module)), "idempotent");
        System.out.print(after);
    }

    private static Function twoInitialValues(IRModule module) {
        Function f = module.addFunction("choices", I32, List.of(I1, I32));
        BasicBlock entry = f.addBlock("entry");
        BasicBlock left = f.addBlock("left");
        BasicBlock right = f.addBlock("right");
        BasicBlock header = f.addBlock("header");
        BasicBlock latch = f.addBlock("latch");
        BasicBlock exit = f.addBlock("exit");
        IRBuilder b = new IRBuilder(f);
        Value chooseLeft = f.parameters().get(0);
        b.positionAtEnd(entry);
        b.createCondBr(chooseLeft, left, right);
        b.positionAtEnd(left);
        b.createCondBr(chooseLeft, header, header);
        jump(b, right, header);
        b.positionAtEnd(header);
        PhiInst value = b.createPhi(I32);
        value.addIncoming(left, i32(5));
        value.addIncoming(right, i32(8));
        value.addIncoming(left, i32(5));
        PhiInst count = b.createPhi(I32);
        count.addIncoming(left, i32(0));
        count.addIncoming(left, i32(0));
        count.addIncoming(right, i32(0));
        b.createCondBr(b.createICmp(Instruction.Predicate.SLT, count, f.parameters().get(1)), latch, exit);
        b.positionAtEnd(latch);
        value.addIncoming(latch, b.createBinary(ADD, value, i32(1)));
        count.addIncoming(latch, b.createBinary(ADD, count, i32(1)));
        b.createBr(header);
        b.positionAtEnd(exit);
        b.createRet(value);
        return f;
    }

    private static void checkChoices(Function f) {
        Loop loop = onlyLoop(f);
        BasicBlock preheader = loop.preheader();
        check(preheader != null && preheader.instructions().size() == 2, "one merge Phi and a jump");
        PhiInst initial = (PhiInst) preheader.instructions().get(0);
        BasicBlock left = f.blocks().get(1);
        BasicBlock right = f.blocks().get(2);
        check(initial.operandCount() == 3 && incomingValue(initial, left, 0) == 5
                && incomingValue(initial, left, 1) == 5 && incomingValue(initial, right, 0) == 8,
                "preserve choice and parallel input multiplicity");
        PhiInst value = (PhiInst) loop.header().instructions().get(0);
        PhiInst count = (PhiInst) loop.header().instructions().get(1);
        BasicBlock latch = loop.backEdges().get(0).from();
        check(value.operandCount() == 2 && value.incomingBlock(0) == latch
                && value.incomingBlock(1) == preheader && value.operand(1) == initial, "keep the original back edge");
        check(count.operandCount() == 2 && incomingValue(count, preheader, 0) == 0,
                "reuse equal initial values without a new Phi");
    }

    private static Function conditionalEntry(IRModule module) {
        Function f = module.addFunction("guarded", I32, List.of(I1));
        BasicBlock entry = f.addBlock("entry");
        BasicBlock header = f.addBlock("header");
        BasicBlock skipped = f.addBlock("skipped");
        BasicBlock exit = f.addBlock("exit");
        IRBuilder b = new IRBuilder(f);
        b.positionAtEnd(entry);
        b.createCondBr(f.parameters().get(0), header, skipped);
        b.positionAtEnd(header);
        PhiInst value = b.createPhi(I32);
        value.addIncoming(entry, i32(4));
        value.addIncoming(header, value);
        b.createCondBr(i1(false), header, exit);
        b.positionAtEnd(skipped);
        b.createRet(i32(9));
        b.positionAtEnd(exit);
        b.createRet(value);
        return f;
    }

    private static void checkGuard(Function f) {
        Loop loop = onlyLoop(f);
        BasicBlock preheader = loop.preheader();
        Instruction.Branch entryBranch = (Instruction.Branch) f.entry().terminator();
        check(preheader != null && preheader.instructions().size() == 1, "split conditional entry edge only");
        check(entryBranch.targets().equals(List.of(preheader, f.blocks().get(2))), "preserve the skip edge");
        PhiInst value = (PhiInst) loop.header().instructions().get(0);
        check(incomingValue(value, preheader, 0) == 4 && value.operand(0) == value,
                "reuse single initial value, preserving the self edge");
    }

    private static Function nestedLoops(IRModule module) {
        Function f = module.addFunction("nested", I32, List.of(I1));
        BasicBlock entry = f.addBlock("entry");
        BasicBlock outer = f.addBlock("outer");
        BasicBlock inner = f.addBlock("inner");
        BasicBlock innerLatch = f.addBlock("inner.latch");
        BasicBlock outerLatch = f.addBlock("outer.latch");
        BasicBlock exit = f.addBlock("exit");
        IRBuilder b = new IRBuilder(f);
        Value cond = f.parameters().get(0);
        b.positionAtEnd(entry);
        b.createCondBr(cond, outer, exit);
        b.positionAtEnd(outer);
        b.createCondBr(cond, inner, exit);
        b.positionAtEnd(inner);
        b.createCondBr(cond, innerLatch, outerLatch);
        jump(b, innerLatch, inner);
        jump(b, outerLatch, outer);
        b.positionAtEnd(exit);
        b.createRet(i32(0));
        return f;
    }

    private static Function unreachableEntry(IRModule module) {
        Function f = module.addFunction("dead_entry", I32, List.of());
        BasicBlock entry = f.addBlock("entry");
        BasicBlock dead = f.addBlock("dead");
        BasicBlock header = f.addBlock("header");
        IRBuilder b = new IRBuilder(f);
        jump(b, entry, header);
        jump(b, dead, header);
        jump(b, header, header);
        return f;
    }

    private static Loop onlyLoop(Function f) {
        List<Loop> loops = new LoopInfo(f).loops();
        check(loops.size() == 1, "expected one loop in " + f.name());
        return loops.get(0);
    }

    private static int incomingValue(PhiInst phi, BasicBlock predecessor, int occurrence) {
        for (int i = 0; i < phi.operandCount(); i++) {
            if (phi.incomingBlock(i) == predecessor && occurrence-- == 0) {
                return ((impl.ir.ConstantInt) phi.operand(i)).value();
            }
        }
        throw new AssertionError("missing Phi input from " + predecessor.nameHint());
    }

    private static void jump(IRBuilder builder, BasicBlock from, BasicBlock to) {
        builder.positionAtEnd(from);
        builder.createBr(to);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
