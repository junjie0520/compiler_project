package impl.opt.cfg;

import impl.ir.IRModule;

/** Public entry point for local dead code elimination. */
public final class DCE {
    public boolean run(IRModule module) {
        return new DCEliminator().run(module);
    }
}
