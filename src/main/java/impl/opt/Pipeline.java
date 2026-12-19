package impl.opt;

import impl.ir.IRModule;
import impl.opt.arith.ArithmeticLowering;
import impl.opt.call.Inliner;
import impl.opt.call.TailRecursion;
import impl.opt.cfg.DCE;
import impl.opt.cfg.SimplifyCFG;
import impl.opt.loop.LICM;
import impl.opt.loop.LoopCanonicalize;
import impl.opt.loop.LoopUnroll;
import impl.opt.memory.DSE;
import impl.opt.memory.GlobalPromotion;
import impl.opt.memory.LoadElimination;
import impl.opt.memory.LoopMemoryPromotion;
import impl.opt.scalar.GVN;
import impl.opt.scalar.InstCombine;
import impl.opt.scalar.SCCP;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

/** 各组开关只决定是否执行，执行顺序由数据依赖决定。 */
public final class Pipeline {
    private static final Set<String> KNOWN =
            Set.of("scalar", "cfg", "call", "memory", "global", "loop", "arith");

    public void run(IRModule module) {
        optimize(module);
    }

    public boolean optimize(IRModule module) {
        String groups = System.getProperty("spl.opt",
                "scalar,cfg,call,memory,global,loop,arith");
        List<String> enabled = Arrays.stream(groups.split(","))
                .map(String::trim)
                .filter(group -> !group.isEmpty())
                .toList();
        if (enabled.contains("none")) return false;
        for (String group : enabled) {
            if (!KNOWN.contains(group)) {
                throw new IllegalArgumentException("unknown optimization group: " + group);
            }
        }
        boolean scalar = enabled.contains("scalar");
        boolean cfg = enabled.contains("cfg");
        boolean call = enabled.contains("call");
        boolean memory = enabled.contains("memory");
        boolean global = enabled.contains("global");
        boolean loop = enabled.contains("loop");
        boolean arith = enabled.contains("arith");

        // 内联和访存转发会暴露新的常量、公共表达式和不可达分支。
        boolean changed = false;
        if (scalar) changed |= runScalar(module);
        if (cfg) changed |= runCfg(module);
        if (call) changed |= runCall(module);
        if (scalar) changed |= runScalar(module);
        if (memory) changed |= runMemory(module);
        if (cfg) changed |= runCfg(module);
        if (global) changed |= new GlobalPromotion().run(module);

        // DCE 可能留下空分支。先简化 CFG，再匹配计数循环。
        if (cfg && loop) changed |= runCfg(module);
        boolean loopsChanged = loop && runLoop(module, scalar);
        changed |= loopsChanged;
        if (loopsChanged && memory) runMemory(module);
        if (arith) changed |= new ArithmeticLowering().run(module);

        // 展开后相邻迭代位于同一块。先用 GVN 合并地址，再提升循环内存状态。
        boolean cleanup = call || memory || global || loop || arith;
        if (cleanup && scalar) changed |= runScalar(module);
        if (loopsChanged && memory && !Boolean.getBoolean("spl.disableLoopMemory")) {
            changed |= new LoopMemoryPromotion().run(module);
        }
        if (cleanup && cfg) changed |= runCfg(module);
        return changed;
    }

    // 用 |= 累计是否有变化，避免短路求值跳过后续 Pass。
    private boolean runScalar(IRModule module) {
        boolean changed = new SCCP().run(module);
        changed |= new InstCombine().run(module);
        changed |= new GVN().run(module);
        return changed;
    }

    private boolean runCfg(IRModule module) {
        boolean changed = new SimplifyCFG().run(module);
        changed |= new DCE().run(module);
        return changed;
    }

    private boolean runCall(IRModule module) {
        boolean changed = new TailRecursion().run(module);
        changed |= new Inliner().run(module);
        return changed;
    }

    private boolean runMemory(IRModule module) {
        boolean changed = new LoadElimination().run(module);
        changed |= new DSE().run(module);
        return changed;
    }

    private boolean runLoop(IRModule module, boolean scalar) {
        boolean changed = new LoopCanonicalize().run(module);
        boolean moved = new LICM().run(module);
        changed |= moved;
        // 外提后的相同地址可在展开前合并，使同址读写能被归约识别。
        if (moved && scalar) changed |= new GVN().run(module);
        changed |= new LoopUnroll().runWithReductions(module);
        return changed;
    }
}
