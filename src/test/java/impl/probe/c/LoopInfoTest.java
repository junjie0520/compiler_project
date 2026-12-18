package impl.probe.c;

import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.IRBuilder;
import impl.ir.IRModule;
import impl.ir.IRPrinter;
import impl.opt.loop.LoopInfo;
import impl.opt.loop.LoopInfo.Edge;
import impl.opt.loop.LoopInfo.Loop;

import java.util.List;
import java.util.Set;

import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I1;
import static impl.ir.IRType.Scalar.I32;

public final class LoopInfoTest {
    public static void main(String[] args) {
        IRModule module = new IRModule();
        recognizeSelfEdge(module);
        uniteBackEdges(module);
        findNestedLoops(module);
        trackEarlyReturn(module);
        keepUnreachableEntryEdge(module);
        ignoreIrreducibleRegion(module);
        check(new LoopInfo(module.addFunction("external", I32, List.of())).loops().isEmpty(), "skip declarations");
        System.out.print(new IRPrinter().print(module));
    }

    private static void recognizeSelfEdge(IRModule module) {
        Function f = newFunction(module, "self_edge");
        BasicBlock entry = f.addBlock("entry");
        BasicBlock header = f.addBlock("loop");
        BasicBlock exit = f.addBlock("exit");
        IRBuilder b = new IRBuilder(f);
        jump(b, entry, header);
        branch(b, header, header, exit);
        finish(b, exit);
        Loop loop = onlyLoop(f);
        check(loop.header() == header && loop.members().equals(Set.of(header)), "single-block self loop");
        check(loop.backEdges().equals(List.of(new Edge(header, 0, header))), "self back edge");
        check(loop.entries().equals(List.of(new Edge(entry, 0, header))) && loop.preheader() == entry, "preheader");
        check(loop.exits().equals(List.of(new Edge(header, 1, exit))) && !loop.hasEarlyReturn(), "ordinary header exit");
    }

    private static void uniteBackEdges(IRModule module) {
        Function f = newFunction(module, "many_back_edges");
        BasicBlock entry = f.addBlock("entry");
        BasicBlock header = f.addBlock("loop");
        BasicBlock left = f.addBlock("left");
        BasicBlock right = f.addBlock("right");
        BasicBlock exit = f.addBlock("exit");
        IRBuilder b = new IRBuilder(f);
        jump(b, entry, header);
        branch(b, header, left, right);
        branch(b, left, header, exit);
        branch(b, right, header, header);
        finish(b, exit);
        Loop loop = onlyLoop(f);
        check(loop.members().equals(Set.of(header, left, right)), "unite paths from different latches");
        check(loop.backEdges().size() == 3 && loop.backEdges().containsAll(List.of(
                new Edge(left, 0, header), new Edge(right, 0, header), new Edge(right, 1, header))),
                "retain parallel back edges and their original slots");
    }

    private static void findNestedLoops(IRModule module) {
        Function f = newFunction(module, "nested");
        BasicBlock entry = f.addBlock("entry");
        BasicBlock outer = f.addBlock("outer");
        BasicBlock innerPre = f.addBlock("inner.pre");
        BasicBlock inner = f.addBlock("inner");
        BasicBlock innerBody = f.addBlock("inner.body");
        BasicBlock outerLatch = f.addBlock("outer.latch");
        BasicBlock exit = f.addBlock("exit");
        IRBuilder b = new IRBuilder(f);
        jump(b, entry, outer);
        branch(b, outer, innerPre, exit);
        jump(b, innerPre, inner);
        branch(b, inner, innerBody, outerLatch);
        jump(b, innerBody, inner);
        jump(b, outerLatch, outer);
        finish(b, exit);
        LoopInfo info = new LoopInfo(f);
        check(info.loops().size() == 2, "recognize both loops");
        Loop child = info.loops().get(0);
        Loop parent = info.loops().get(1);
        check(child.header() == inner && child.members().equals(Set.of(inner, innerBody))
                && child.preheader() == innerPre, "inner loop first");
        check(parent.header() == outer && parent.members().equals(Set.of(outer, innerPre, inner, innerBody, outerLatch))
                && parent.preheader() == entry, "outer loop membership");
        check(info.parentOf(child) == parent && info.parentOf(parent) == null, "nearest parent");
    }

    private static void trackEarlyReturn(IRModule module) {
        Function f = newFunction(module, "early_return");
        BasicBlock entry = f.addBlock("entry");
        BasicBlock header = f.addBlock("loop");
        BasicBlock body = f.addBlock("body");
        BasicBlock latch = f.addBlock("latch");
        BasicBlock early = f.addBlock("early");
        BasicBlock earlyReturn = f.addBlock("early.return");
        BasicBlock normalReturn = f.addBlock("normal.return");
        IRBuilder b = new IRBuilder(f);
        branch(b, entry, header, normalReturn);
        branch(b, header, body, normalReturn);
        branch(b, body, latch, early);
        jump(b, latch, header);
        jump(b, early, earlyReturn);
        finish(b, earlyReturn);
        finish(b, normalReturn);
        Loop loop = onlyLoop(f);
        check(loop.members().equals(Set.of(header, body, latch)), "return arm is not a natural-loop member");
        check(loop.entries().equals(List.of(new Edge(entry, 0, header))) && loop.preheader() == null,
                "conditional predecessor needs a dedicated preheader");
        check(loop.exits().containsAll(List.of(new Edge(header, 1, normalReturn), new Edge(body, 1, early)))
                && loop.returnBlocks().equals(Set.of(earlyReturn)) && loop.hasEarlyReturn(),
                "recognize an indirect early return without confusing the ordinary exit");
    }

    private static void keepUnreachableEntryEdge(IRModule module) {
        Function f = newFunction(module, "unreachable_entry");
        BasicBlock entry = f.addBlock("entry");
        BasicBlock dead = f.addBlock("dead");
        BasicBlock header = f.addBlock("loop");
        BasicBlock body = f.addBlock("body");
        BasicBlock exit = f.addBlock("exit");
        IRBuilder b = new IRBuilder(f);
        jump(b, entry, header);
        jump(b, dead, header);
        branch(b, header, body, exit);
        jump(b, body, header);
        finish(b, exit);
        Loop loop = onlyLoop(f);
        check(loop.members().equals(Set.of(header, body)) && loop.entries().equals(List.of(
                new Edge(entry, 0, header), new Edge(dead, 0, header))) && loop.preheader() == null,
                "keep the unreachable incoming edge for Phi repair without including its block");
    }

    private static void ignoreIrreducibleRegion(IRModule module) {
        Function f = newFunction(module, "irreducible");
        BasicBlock entry = f.addBlock("entry");
        BasicBlock a = f.addBlock("a");
        BasicBlock b = f.addBlock("b");
        BasicBlock exit = f.addBlock("exit");
        IRBuilder builder = new IRBuilder(f);
        branch(builder, entry, a, b);
        jump(builder, a, b);
        branch(builder, b, a, exit);
        finish(builder, exit);
        check(new LoopInfo(f).loops().isEmpty(), "do not treat a two-entry cycle as a natural loop");
    }

    private static Function newFunction(IRModule module, String name) {
        return module.addFunction(name, I32, List.of(I1));
    }

    private static Loop onlyLoop(Function f) {
        LoopInfo info = new LoopInfo(f);
        check(info.loops().size() == 1, "expected one loop in " + f.name());
        Loop loop = info.loops().get(0);
        check(info.parentOf(loop) == null, "single loop has no parent");
        return loop;
    }

    private static void jump(IRBuilder builder, BasicBlock from, BasicBlock to) {
        builder.positionAtEnd(from);
        builder.createBr(to);
    }

    private static void branch(IRBuilder builder, BasicBlock from, BasicBlock ifTrue, BasicBlock ifFalse) {
        builder.positionAtEnd(from);
        builder.createCondBr(from.function().parameters().get(0), ifTrue, ifFalse);
    }

    private static void finish(IRBuilder builder, BasicBlock block) {
        builder.positionAtEnd(block);
        builder.createRet(i32(0));
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
