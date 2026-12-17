package impl.cfg;

import impl.analysis.CFGraph;
import impl.ir.BasicBlock;
import impl.ir.ConstantInt;
import impl.ir.Function;
import impl.ir.IRBuilder;
import impl.ir.IRModule;
import impl.ir.IRPrinter;
import impl.ir.Instruction;
import impl.ir.PhiInst;
import impl.ir.Use;
import impl.ir.Value;

import java.util.List;

import static impl.ir.ConstantInt.i1;
import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I1;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.Instruction.Opcode.ADD;

public final class CFGSimplifierTest {
    public static void main(String[] args) {
        IRModule module = new IRModule();
        foldLiteralComparison(module);
        foldFalseEdgeToLiveTarget(module);
        foldParallelEdges(module);
        bypassEmptyJump(module, false);
        bypassEmptyJump(module, true);
        preserveEmptySelfLoop(module);
        mergeLinearPair(module);
        mergeLoopLatch(module);
        rejectMergeWithAnotherPredecessor(module);
        System.out.print(new IRPrinter().print(module));
    }

    private static void foldLiteralComparison(IRModule module) {
        Function function = module.addFunction("constant", I32, List.of());
        BasicBlock entry = function.addBlock("entry");
        BasicBlock kept = function.addBlock("kept");
        BasicBlock removed = function.addBlock("removed");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        Value condition = builder.createICmp(Instruction.Predicate.NE, i32(1), i32(0));
        builder.createCondBr(condition, kept, removed);
        builder.positionAtEnd(kept);
        builder.createRet(i32(7));
        builder.positionAtEnd(removed);
        PhiInst phi = builder.createPhi(I32);
        phi.addIncoming(entry, i32(8));
        builder.createRet(phi);

        new CFGSimplifier(new CFGraph(function)).foldConstBranch(entry);
        checkUnconditionalTarget(entry, kept);
        check(function.blocks().equals(List.of(entry, kept)) && phi.parent() == null,
                "remove a block that lost its only predecessor");
    }

    private static void foldFalseEdgeToLiveTarget(IRModule module) {
        Function function = module.addFunction("false_edge", I32, List.of(I1));
        BasicBlock entry = function.addBlock("entry");
        BasicBlock from = function.addBlock("from");
        BasicBlock other = function.addBlock("other");
        BasicBlock removed = function.addBlock("removed");
        BasicBlock kept = function.addBlock("kept");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        Instruction entryBranch = builder.createCondBr(function.parameters().get(0), from, other);
        builder.positionAtEnd(from);
        builder.createCondBr(i1(false), removed, kept);
        builder.positionAtEnd(other);
        builder.createBr(removed);
        builder.positionAtEnd(removed);
        PhiInst phi = builder.createPhi(I32);
        Value dropped = i32(10);
        Value preserved = i32(20);
        phi.addIncoming(from, dropped);
        phi.addIncoming(other, preserved);
        builder.createRet(phi);
        builder.positionAtEnd(kept);
        builder.createRet(i32(30));

        CFGSimplifier simplifier = new CFGSimplifier(new CFGraph(function));
        simplifier.foldSameTarget(entry);
        simplifier.foldConstBranch(entry);
        check(entry.terminator() == entryBranch, "leave an unknown condition with distinct targets");
        simplifier.foldConstBranch(from);
        checkUnconditionalTarget(from, kept);
        check(function.blocks().contains(removed) && phi.operandCount() == 1 && phi.incomingBlock(0) == other
                && phi.operand(0) == preserved && dropped.uses().isEmpty(), "remove only the lost Phi input");
    }

    private static void foldParallelEdges(IRModule module) {
        Function function = module.addFunction("parallel", I32, List.of(I1));
        BasicBlock entry = function.addBlock("entry");
        BasicBlock join = function.addBlock("join");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        builder.createCondBr(function.parameters().get(0), join, join);
        builder.positionAtEnd(join);
        PhiInst phi = builder.createPhi(I32);
        Value value = i32(7);
        phi.addIncoming(entry, value);
        phi.addIncoming(entry, value);
        builder.createRet(phi);

        CFGSimplifier simplifier = new CFGSimplifier(new CFGraph(function));
        simplifier.foldSameTarget(entry);
        checkUnconditionalTarget(entry, join);
        Instruction folded = entry.terminator();
        simplifier.foldSameTarget(entry);
        check(entry.terminator() == folded, "leave an unconditional branch unchanged");
        check(phi.operandCount() == 1 && phi.incomingBlock(0) == entry && phi.operand(0) == value
                && value.uses().size() == 1, "keep one of two parallel edges and Phi inputs");
    }

    private static void checkUnconditionalTarget(BasicBlock from, BasicBlock to) {
        check(from.terminator() instanceof Instruction.Branch branch
                && branch.operandCount() == 0 && branch.targets().equals(List.of(to)), "unconditional branch target");
    }

    private static void bypassEmptyJump(IRModule module, boolean conflictingInput) {
        Function function = module.addFunction(conflictingInput ? "conflicting_jump" : "empty_jump", I32, List.of(I1));
        BasicBlock entry = function.addBlock("entry");
        BasicBlock left = function.addBlock("left");
        BasicBlock right = function.addBlock("right");
        BasicBlock empty = function.addBlock("empty");
        BasicBlock join = function.addBlock("join");
        IRBuilder builder = new IRBuilder(function);
        Value condition = function.parameters().get(0);
        builder.positionAtEnd(entry);
        builder.createCondBr(condition, left, right);
        builder.positionAtEnd(left);
        builder.createCondBr(condition, empty, empty);
        builder.positionAtEnd(right);
        builder.createCondBr(condition, empty, join);
        builder.positionAtEnd(empty);
        builder.createBr(join);
        builder.positionAtEnd(join);
        PhiInst phi = builder.createPhi(I32);
        phi.addIncoming(empty, i32(7));
        phi.addIncoming(right, i32(conflictingInput ? 8 : 7));
        builder.createRet(phi);

        CFGSimplifier simplifier = new CFGSimplifier(new CFGraph(function));
        IRPrinter printer = new IRPrinter();
        String before = printer.print(module);
        boolean changed = simplifier.bypassEmptyJumpBlock(empty);
        if (conflictingInput) {
            check(!changed && before.equals(printer.print(module)), "Phi conflict rejects the entire edit");
            return;
        }

        check(changed && !function.blocks().contains(empty), "removed the bypassed block");
        check(((Instruction.Branch) left.terminator()).targets().equals(List.of(join, join)), "retargeted both left edges");
        check(((Instruction.Branch) right.terminator()).targets().equals(List.of(join, join)), "retargeted the right edge");
        int leftInputs = 0;
        int rightInputs = 0;
        for (int i = 0; i < phi.operandCount(); i++) {
            check(phi.operand(i) instanceof ConstantInt value && value.value() == 7, "preserved Phi value");
            if (phi.incomingBlock(i) == left) leftInputs++;
            if (phi.incomingBlock(i) == right) rightInputs++;
        }
        check(phi.operandCount() == 4 && leftInputs == 2 && rightInputs == 2, "one Phi input per edge");
    }

    private static void preserveEmptySelfLoop(IRModule module) {
        Function function = module.addFunction("self_loop", I32, List.of());
        BasicBlock entry = function.addBlock("entry");
        BasicBlock loop = function.addBlock("loop");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        builder.createBr(loop);
        builder.positionAtEnd(loop);
        builder.createBr(loop);
        CFGSimplifier simplifier = new CFGSimplifier(new CFGraph(function));
        check(!simplifier.bypassEmptyJumpBlock(entry) && !simplifier.bypassEmptyJumpBlock(loop),
                "keep the entry and a block that jumps to itself");
    }

    private static void mergeLinearPair(IRModule module) {
        Function function = module.addFunction("merge_pair", I32, List.of(I1));
        BasicBlock entry = function.addBlock("entry");
        BasicBlock next = function.addBlock("next");
        BasicBlock exit = function.addBlock("exit");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        Instruction initial = builder.createBinary(ADD, i32(1), i32(2));
        Instruction oldJump = builder.createBr(next);
        builder.positionAtEnd(next);
        PhiInst single = builder.createPhi(I32);
        single.addIncoming(entry, initial);
        Instruction result = builder.createBinary(ADD, single, i32(4));
        Instruction branch = builder.createCondBr(function.parameters().get(0), exit, exit);
        builder.positionAtEnd(exit);
        PhiInst exitPhi = builder.createPhi(I32);
        exitPhi.addIncoming(next, result);
        exitPhi.addIncoming(next, result);
        builder.createRet(exitPhi);
        List<Use> oldResultUses = List.copyOf(result.uses());

        CFGSimplifier simplifier = new CFGSimplifier(new CFGraph(function));
        check(simplifier.mergeLinearBlocks(entry), "merge a single-predecessor block");
        check(function.blocks().equals(List.of(entry, exit)) && next.instructions().isEmpty(),
                "remove the successor block");
        check(entry.instructions().equals(List.of(initial, result, branch))
                && result.parent() == entry && branch.parent() == entry, "append instructions and update parents");
        check(single.parent() == null && oldJump.parent() == null && result.operand(0) == initial,
                "replace the single-input Phi and erase the old jump");
        check(exitPhi.incomingBlock(0) == entry && exitPhi.incomingBlock(1) == entry
                && List.copyOf(result.uses()).equals(oldResultUses), "relabel both outgoing Phi edges in place");
        check(!simplifier.mergeLinearBlocks(entry), "leave a conditional branch unchanged");
    }

    private static void mergeLoopLatch(IRModule module) {
        Function function = module.addFunction("merge_latch", I32, List.of());
        BasicBlock entry = function.addBlock("entry");
        BasicBlock header = function.addBlock("header");
        BasicBlock latch = function.addBlock("latch");
        BasicBlock exit = function.addBlock("exit");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        builder.createBr(header);
        builder.positionAtEnd(header);
        PhiInst counter = builder.createPhi(I32);
        Value initial = i32(0);
        counter.addIncoming(entry, initial);
        builder.createBr(latch);
        builder.positionAtEnd(latch);
        Instruction next = builder.createBinary(ADD, counter, i32(1));
        counter.addIncoming(latch, next);
        builder.createCondBr(builder.createICmp(Instruction.Predicate.SLT, next, i32(3)), header, exit);
        builder.positionAtEnd(exit);
        builder.createRet(next);

        CFGSimplifier simplifier = new CFGSimplifier(new CFGraph(function));
        check(simplifier.mergeLinearBlocks(header), "merge a latch into its header");
        check(counter.incomingBlock(0) == entry && counter.operand(0) == initial
                && counter.incomingBlock(1) == header && counter.operand(1) == next, "relabel the loop back edge");
        check(!function.blocks().contains(latch) && next.parent() == header, "move the latch body");
    }

    private static void rejectMergeWithAnotherPredecessor(IRModule module) {
        Function function = module.addFunction("merge_rejected", I32, List.of());
        BasicBlock entry = function.addBlock("entry");
        BasicBlock other = function.addBlock("unreachable");
        BasicBlock exit = function.addBlock("exit");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        builder.createBr(exit);
        builder.positionAtEnd(other);
        builder.createBr(exit);
        builder.positionAtEnd(exit);
        PhiInst phi = builder.createPhi(I32);
        phi.addIncoming(entry, i32(1));
        phi.addIncoming(other, i32(2));
        builder.createRet(phi);
        IRPrinter printer = new IRPrinter();
        String before = printer.print(module);
        CFGSimplifier simplifier = new CFGSimplifier(new CFGraph(function));
        check(!simplifier.mergeLinearBlocks(entry) && before.equals(printer.print(module)),
                "another predecessor, even unreachable, prevents a merge");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
