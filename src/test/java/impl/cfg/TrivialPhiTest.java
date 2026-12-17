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
import impl.ir.Value;

import java.util.List;

import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I1;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.Instruction.Opcode.ADD;

public final class TrivialPhiTest {
    public static void main(String[] args) {
        IRModule module = new IRModule();
        foldDominatingInstruction(module);
        foldEqualConstants(module);
        foldSelfReferencesAndRevisitUsers(module);
        preserveSelfOnlyPhi(module);
        rejectNonDominatingReplacement();
        System.out.print(new IRPrinter().print(module));
    }

    private static void foldDominatingInstruction(IRModule module) {
        Function function = module.addFunction("one_input", I32, List.of());
        BasicBlock entry = function.addBlock("entry");
        BasicBlock join = function.addBlock("join");
        BasicBlock exit = function.addBlock("exit");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        Instruction initial = builder.createBinary(ADD, i32(3), i32(4));
        builder.createBr(join);
        builder.positionAtEnd(join);
        PhiInst single = builder.createPhi(I32);
        single.addIncoming(entry, initial);
        builder.createBr(exit);
        builder.positionAtEnd(exit);
        PhiInst next = builder.createPhi(I32);
        next.addIncoming(join, single);
        Instruction ret = builder.createRet(next);

        CFGSimplifier simplifier = new CFGSimplifier(new CFGraph(function));
        check(simplifier.simplifyTrivialPhis(join), "fold a single dominating input");
        check(single.parent() == null && next.operand(0) == initial && next.incomingBlock(0) == join,
                "replace downstream Phi value while preserving the predecessor");
        check(simplifier.simplifyTrivialPhis(exit) && ret.operand(0) == initial, "update ordinary users");
        check(!simplifier.simplifyTrivialPhis(exit), "second run does not report a change");
    }

    private static void foldEqualConstants(IRModule module) {
        Function function = module.addFunction("equal_inputs", I32, List.of(I1));
        BasicBlock entry = function.addBlock("entry");
        BasicBlock left = function.addBlock("left");
        BasicBlock right = function.addBlock("right");
        BasicBlock join = function.addBlock("join");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        builder.createCondBr(function.parameters().get(0), left, right);
        builder.positionAtEnd(left);
        builder.createBr(join);
        builder.positionAtEnd(right);
        builder.createBr(join);
        builder.positionAtEnd(join);
        PhiInst phi = builder.createPhi(I32);
        Value first = i32(7);
        phi.addIncoming(left, first);
        phi.addIncoming(right, i32(7));
        Instruction ret = builder.createRet(phi);

        check(new CFGSimplifier(new CFGraph(function)).simplifyTrivialPhis(join),
                "distinct constant objects with equal values fold");
        check(phi.parent() == null && ret.operand(0) == first, "kept one equivalent value");
    }

    private static void foldSelfReferencesAndRevisitUsers(IRModule module) {
        Function function = module.addFunction("self_input", I32, List.of(I1));
        BasicBlock entry = function.addBlock("entry");
        BasicBlock header = function.addBlock("header");
        BasicBlock exit = function.addBlock("exit");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        builder.createBr(header);
        builder.positionAtEnd(header);
        PhiInst dependent = builder.createPhi(I32);
        PhiInst invariant = builder.createPhi(I32);
        PhiInst counter = builder.createPhi(I32);
        dependent.addIncoming(entry, i32(7));
        dependent.addIncoming(header, invariant);
        invariant.addIncoming(entry, i32(7));
        invariant.addIncoming(header, invariant);
        counter.addIncoming(entry, i32(0));
        Instruction next = builder.createBinary(ADD, counter, i32(1));
        counter.addIncoming(header, next);
        builder.createCondBr(function.parameters().get(0), header, exit);
        builder.positionAtEnd(exit);
        Instruction ret = builder.createRet(builder.createBinary(ADD, dependent, counter));

        check(new CFGSimplifier(new CFGraph(function)).simplifyTrivialPhis(header), "fold invariant Phi");
        check(invariant.parent() == null && dependent.parent() == null, "revisit an earlier Phi user");
        check(counter.parent() == header && counter.operand(1) == next, "keep genuinely varying Phi");
        Instruction sum = (Instruction) ret.operand(0);
        check(sum.operand(0) instanceof ConstantInt constant && constant.value() == 7
                && sum.operand(1) == counter, "rewrite uses of the dependent Phi");
    }

    private static void preserveSelfOnlyPhi(IRModule module) {
        Function function = module.addFunction("self_only", I32, List.of());
        BasicBlock entry = function.addBlock("entry");
        BasicBlock dead = function.addBlock("dead");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        builder.createRet(i32(0));
        builder.positionAtEnd(dead);
        PhiInst phi = builder.createPhi(I32);
        phi.addIncoming(dead, phi);
        builder.createBr(dead);

        check(!new CFGSimplifier(new CFGraph(function)).simplifyTrivialPhis(dead)
                && phi.operand(0) == phi, "keep an unreachable self-only Phi");
    }

    private static void rejectNonDominatingReplacement() {
        Function function = new IRModule().addFunction("invalid_dominance", I32, List.of(I1));
        BasicBlock entry = function.addBlock("entry");
        BasicBlock left = function.addBlock("left");
        BasicBlock right = function.addBlock("right");
        BasicBlock join = function.addBlock("join");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        builder.createCondBr(function.parameters().get(0), left, right);
        builder.positionAtEnd(left);
        Instruction value = builder.createBinary(ADD, i32(1), i32(2));
        builder.createBr(join);
        builder.positionAtEnd(right);
        builder.createBr(join);
        builder.positionAtEnd(join);
        PhiInst phi = builder.createPhi(I32);
        phi.addIncoming(left, value);
        phi.addIncoming(right, value);
        Instruction ret = builder.createRet(phi);

        check(!new CFGSimplifier(new CFGraph(function)).simplifyTrivialPhis(join)
                && ret.operand(0) == phi, "reject a non-dominating replacement without editing");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
