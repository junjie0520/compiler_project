package impl;

import generated.Splc;
import impl.analysis.Mem2Reg; // 标量槽提升SSA
import impl.ir.IRModule;
import impl.ir.IRPrinter;
import impl.opt.Pipeline;

/** Framework entry point for compiling a parsed SPL program to LLVM IR. */
public class IRGenerator {
    public String generate(Splc.ProgramContext tree) {
        IRModule module = new Lowering().lower(tree);
        new Mem2Reg().run(module); // 提升标量槽为SSA
        new Pipeline().run(module);
        return new IRPrinter().print(module);
    }
}
