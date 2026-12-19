package impl.probe.c;

import generated.SplLexer;
import generated.Splc;
import impl.Lowering;
import impl.analysis.Mem2Reg;
import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.IRModule;
import impl.ir.IRPrinter;
import impl.ir.Instruction;
import impl.opt.loop.LoopUnroll;
import impl.opt.scalar.InstCombine;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;

/** Inspect the unrolled loop before arithmetic lowering obscures the original divisions. */
public final class RemainderUnrollTest {
    public static void main(String[] args) {
        String source = """
                int residues(int n) {
                    int i=0; int s=0;
                    while (i<n) { s=s+i%3+i%(-6)+i%17; i=i+1; }
                    return s;
                }
                int shared(int n) {
                    int i=0; int s=0;
                    while (i<n) { s=s+i/7+i%7+i%8; i=i+1; }
                    return s;
                }
                int carried(int n) {
                    int i=0; int s=0;
                    while (i<n) { s=(s+i%17+i%19)%101; i=i+1; }
                    return s;
                }
                int main0() { return 0; }
                """;
        var parser = new Splc(new CommonTokenStream(new SplLexer(CharStreams.fromString(source))));
        IRModule module = new Lowering().lower(parser.program());
        new Mem2Reg().run(module);
        new InstCombine().run(module);
        new LoopUnroll().run(module);
        BasicBlock residues = group(module, "residues");
        if (count(residues, Instruction.Opcode.SELECT) != 0 || count(residues, Instruction.Opcode.SREM) != 6)
            throw new AssertionError("expected two copies of each remainder");
        BasicBlock shared = group(module, "shared");
        if (count(shared, Instruction.Opcode.SELECT) != 0 || count(shared, Instruction.Opcode.SREM) != 4)
            throw new AssertionError("leave shared quotients and powers of two for arithmetic lowering");
        BasicBlock carried = group(module, "carried");
        if (carried == null || count(carried, Instruction.Opcode.SREM) != 6)
            throw new AssertionError("expected two sequential copies of the dependent chain");
        var remainders = carried.instructions().stream().filter(i -> i.opcode() == Instruction.Opcode.SREM).toList();
        if (!(remainders.get(5).operand(0) instanceof Instruction lastAdd)
                || !(lastAdd.operand(0) instanceof Instruction firstAdd)
                || firstAdd.operand(0) != remainders.get(2))
            throw new AssertionError("second iteration must consume the first iteration's result");
        System.out.print(new IRPrinter().print(module));
    }

    private static BasicBlock group(IRModule module, String name) {
        Function f = module.functions().stream().filter(fn -> fn.name().equals(name)).findFirst().orElseThrow();
        return f.blocks().stream().filter(b -> b.nameHint().endsWith(".unroll.body")).findFirst().orElse(null);
    }

    private static long count(BasicBlock block, Instruction.Opcode opcode) {
        return block.instructions().stream().filter(i -> i.opcode() == opcode).count();
    }
}
