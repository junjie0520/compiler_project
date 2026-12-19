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
import impl.opt.loop.LICM;
import impl.opt.loop.LoopCanonicalize;
import impl.opt.loop.LoopUnroll;
import impl.opt.memory.LoopMemoryPromotion;
import impl.opt.scalar.GVN;
import impl.opt.scalar.InstCombine;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;

import static impl.ir.Instruction.Opcode.*;

public final class LoopPromotionTest {
    public static void main(String[] args) {
        String source = """
                int nested(int n) {
                    int i=0; int j=0; int s=0;
                    while(i<n){j=0; while(j<31){s=s+i+j; j=j+1;} i=i+1;}
                    return s;
                }
                int sparse(int n) {
                    int i=0; int s=0;
                    while(i<n){if(i%3==0){s=s+i;} i=i+1;}
                    return s;
                }
                int update(int a[32], int k, int n) {
                    int i=0;
                    while(i<n){a[k]=a[k]+i; i=i+1;}
                    return i;
                }
                int aliasing(int a[32], int b[32], int n) {
                    int i=0;
                    while(i<n){a[0]=a[0]+b[i]; i=i+1;}
                    return i;
                }
                int safe(int x, int n) {
                    int i=0; int s=0;
                    while(i<n){s=s+x/7+x%11; i=i+1;}
                    return s;
                }
                int unsafe(int x, int n) {
                    int i=0; int s=0;
                    while(i<n){s=s+x/(-1)+x%n; i=i+1;}
                    return s;
                }
                int main0(){return 0;}
                """;
        var parser = new Splc(new CommonTokenStream(new SplLexer(CharStreams.fromString(source))));
        IRModule module = new Lowering().lower(parser.program());
        new Mem2Reg().run(module);
        check(count(find(module, "nested").entry(), ALLOCA) == 0, "promote nested accumulator");
        check(count(find(module, "sparse").entry(), ALLOCA) == 1, "keep sparse update in memory");
        new InstCombine().run(module);
        new LoopCanonicalize().run(module);
        new LICM().run(module);
        BasicBlock safe = find(module, "safe").entry();
        BasicBlock unsafe = find(module, "unsafe").entry();
        check(count(safe, SDIV) == 1 && count(safe, SREM) == 1, "hoist safe invariant arithmetic");
        check(count(unsafe, SDIV) == 0 && count(unsafe, SREM) == 0, "do not speculate overflow or zero division");
        new LoopUnroll().run(module);
        new GVN().run(module);
        Function update = find(module, "update");
        check(count(group(update), STORE) == 2, "expected two stores before promotion");
        check(new LoopMemoryPromotion().run(module), "missing promotion");
        check(count(group(update), STORE) == 0 && count(group(update), LOAD) == 0, "cache updated element");
        check(count(update.entry(), LOAD) == 0 && count(update.entry(), STORE) == 0, "respect zero trips");
        check(count(group(find(module, "aliasing")), STORE) == 2, "parameters might alias");
        System.out.print(new IRPrinter().print(module));
    }

    private static Function find(IRModule module, String name) {
        return module.functions().stream().filter(f -> f.name().equals(name)).findFirst().orElseThrow();
    }

    private static BasicBlock group(Function f) {
        return f.blocks().stream().filter(b -> b.nameHint().endsWith(".unroll.body")).findFirst().orElseThrow();
    }

    private static long count(BasicBlock block, Instruction.Opcode opcode) {
        return block.instructions().stream().filter(i -> i.opcode() == opcode).count();
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
