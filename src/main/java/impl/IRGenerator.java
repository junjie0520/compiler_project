package impl;

import generated.Splc;
import impl.ir.IRModule;
import impl.ir.IRPrinter;

/** Framework entry point for compiling a parsed SPL program to LLVM IR. */
public class IRGenerator {
    public String generate(Splc.ProgramContext tree) {
        IRModule module = new Lowering().lower(tree);
        return new IRPrinter().print(module);
    }
}
