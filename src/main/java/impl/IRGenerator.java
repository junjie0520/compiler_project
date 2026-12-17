package impl;

import generated.Splc;
import impl.analysis.Mem2Reg;
import impl.ir.IRModule;
import impl.ir.IRPrinter;
import impl.opt.Pipeline;

/** Framework entry point for compiling a parsed SPL program to LLVM IR. */
public class IRGenerator {
    public String generate(Splc.ProgramContext tree) {
        IRModule module = new Lowering().lower(tree);
        new Mem2Reg().run(module);
        new Pipeline().run(module);
        return new IRPrinter().print(module);
    }
}
