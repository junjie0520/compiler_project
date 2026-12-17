package impl.opt.cfg;

import impl.ir.IRModule;

/** Public pipeline entry for the CFG simplification pass. */
public final class SimplifyCFG {
    public boolean run(IRModule module) {
        return new CFGSimplifier().run(module);
    }
}
