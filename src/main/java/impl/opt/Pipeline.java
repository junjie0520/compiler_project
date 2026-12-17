package impl.opt;

import impl.ir.IRModule;
import impl.opt.cfg.SimplifyCFG;

import java.util.Arrays;

/** Runs the optimization groups available after Mem2Reg. */
public final class Pipeline {
    public void run(IRModule module) {
        String groups = System.getProperty("spl.opt", "cfg");
        if (Arrays.stream(groups.split(",")).map(String::trim).anyMatch("cfg"::equals)) {
            new SimplifyCFG().run(module);
        }
    }
}
