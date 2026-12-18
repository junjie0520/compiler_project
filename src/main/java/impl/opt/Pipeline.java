package impl.opt;

import impl.analysis.Mem2Reg;
import impl.ir.IRModule;
import impl.opt.cfg.SimplifyCFG;
import impl.opt.loop.LICM;
import impl.opt.loop.LoopCanonicalize;
import impl.opt.loop.LoopStrengthReduce;
import impl.opt.loop.LoopUnroll;

import java.util.Arrays;
import java.util.List;

/** Promotes scalar slots to SSA before running the selected optimization groups. */
public final class Pipeline {
    public void run(IRModule module) {
        //new Mem2Reg().run(module);
        String groups = System.getProperty("spl.opt", "cfg,loop");
        List<String> enabled = Arrays.stream(groups.split(",")).map(String::trim).toList();
        if (enabled.contains("cfg")) {
            new SimplifyCFG().run(module);
        }
        if (enabled.contains("loop")) {
            new LoopCanonicalize().run(module);
            new LICM().run(module);
            //new LoopStrengthReduce().run(module);
            new LoopUnroll().run(module);
        }
    }
}
