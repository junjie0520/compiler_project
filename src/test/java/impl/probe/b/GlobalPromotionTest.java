package impl.probe.b;

import generated.SplLexer;
import generated.Splc;
import impl.Lowering;
import impl.analysis.Mem2Reg;
import impl.ir.IRModule;
import impl.ir.IRPrinter;
import impl.opt.memory.GlobalPromotion;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;

public final class GlobalPromotionTest {
    public static void main(String[] args) {
        checkUnchanged("""
                int counter;
                int recurse(int n) {
                    if (n <= 0) { return counter; }
                    counter = counter + 1;
                    int result = recurse(n - 1);
                    return result + counter;
                }
                """, "recursive global access");

        checkUnchanged("""
                int counter;
                int update(int n) {
                    int i = 0;
                    while (i < n) {
                        if (i % 2 == 0) { counter = counter + i; }
                        i = i + 1;
                    }
                    return counter;
                }
                """, "failed slot promotion must restore the original accesses");

        IRModule module = lower("""
                int counter;
                int update(int n) {
                    while (n > 0) { counter = counter + 1; n = n - 1; }
                    return counter;
                }
                int caller(int n) { return update(n) + counter; }
                """);
        if (!new GlobalPromotion().run(module)) throw new AssertionError("global used by multiple functions can be promoted");
        String ir = new IRPrinter().print(module);
        String caller = ir.substring(ir.indexOf("define i32 @caller"));
        int call = caller.indexOf("call i32 @update");
        if (call < 0 || caller.indexOf("load i32, ptr @counter") <= call) {
            throw new AssertionError("the caller must read the globally visible value after update");
        }
        System.out.println("[PASS] global promotion, call effects, and rollback");
    }

    private static void checkUnchanged(String source, String scenario) {
        IRModule module = lower(source);
        IRPrinter printer = new IRPrinter();
        String before = printer.print(module);
        if (new GlobalPromotion().run(module) || !printer.print(module).equals(before)) {
            throw new AssertionError(scenario);
        }
    }

    private static IRModule lower(String source) {
        SplLexer lexer = new SplLexer(CharStreams.fromString(source));
        Splc parser = new Splc(new CommonTokenStream(lexer));
        IRModule module = new Lowering().lower(parser.program());
        if (parser.getNumberOfSyntaxErrors() != 0) throw new AssertionError("invalid test input");
        new Mem2Reg().run(module);
        return module;
    }
}
