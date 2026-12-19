package impl.opt; // 优化流水线包

import impl.ir.IRModule; // IR模块
import impl.opt.arith.ArithmeticLowering; // 算术下探
import impl.opt.call.Inliner; // 函数内联
import impl.opt.call.TailRecursion; // 尾递归消除
import impl.opt.cfg.DCE; // 死代码消除
import impl.opt.cfg.SimplifyCFG; // 控制流简化
import impl.opt.loop.LICM; // 循环不变量外提
import impl.opt.loop.LoopCanonicalize; // 循环规范化
import impl.opt.loop.LoopStrengthReduce; // 循环强度削弱
import impl.opt.loop.LoopUnroll; // 循环展开
import impl.opt.memory.DSE; // 死存储消除
import impl.opt.memory.GlobalPromotion; // 全局变量提升
import impl.opt.memory.LoadElimination; // 冗余加载消除
import impl.opt.scalar.GVN; // 全局值编号
import impl.opt.scalar.InstCombine; // 局部指令化简
import impl.opt.scalar.SCCP; // 稀疏常量传播

import java.util.Arrays; // 数组工具
import java.util.List; // 列表接口
import java.util.Set; // 集合接口

public final class Pipeline { // 优化流水线入口
    private static final Set<String> KNOWN =
            Set.of("scalar", "cfg", "call", "memory", "global", "loop", "arith"); // 已注册组

    public void run(IRModule module) { // 执行优化流水线
        optimize(module); // 忽略变化结果
    } // 结束流水线入口

    public boolean optimize(IRModule module) { // 执行并报告变化
        String groups = System.getProperty("spl.opt",
                "scalar,cfg,call,memory,global,loop,arith"); // 读取组开关
        List<String> enabled = Arrays.stream(groups.split(",")) // 拆分开关
                .map(String::trim) // 去除空白
                .filter(group -> !group.isEmpty()) // 过滤空项
                .toList(); // 转为列表
        if (enabled.contains("none")) return false; // 关闭全部优化
        for (String group : enabled) { // 校验组名称
            if (!KNOWN.contains(group)) { // 遇到未注册组
                throw new IllegalArgumentException("unknown optimization group: " + group); // 报告缺失组
            } // 结束组校验
        } // 结束名称遍历
        boolean changed = false; // 累计实际变化
        if (enabled.contains("scalar")) changed |= runScalar(module); // 首轮标量优化
        if (enabled.contains("cfg")) changed |= runCfg(module); // 首轮控制流优化
        if (enabled.contains("call")) changed |= runCall(module); // 尾递归与内联
        if (enabled.contains("scalar")) changed |= runScalar(module); // 调用改写后的标量清理
        if (enabled.contains("memory")) changed |= runMemory(module); // 访存转发与死存储
        if (enabled.contains("cfg")) changed |= runCfg(module); // 访存改写后的控制流清理
        if (enabled.contains("global")) changed |= new GlobalPromotion().run(module); // 全局标量提升
        if (enabled.contains("loop") && runLoop(module)) {
            changed = true;
            // 展开后相邻迭代位于同一块，原来跨迭代的写后读现在可以直接转发。
            if (enabled.contains("memory")) runMemory(module);
        }
        if (enabled.contains("arith")) changed |= new ArithmeticLowering().run(module); // 算术下探
        boolean cleanup = enabled.contains("call") || enabled.contains("memory")
                || enabled.contains("global") || enabled.contains("loop")
                || enabled.contains("arith"); // 是否需要末轮清理
        if (cleanup && enabled.contains("scalar")) changed |= runScalar(module); // 末轮标量清理
        if (cleanup && enabled.contains("cfg")) changed |= runCfg(module); // 末轮控制流清理
        return changed; // 返回变化标记
    } // 结束流水线执行

    private boolean runScalar(IRModule module) { // 执行标量组
        boolean changed = false; // 记录组内变化
        changed |= new SCCP().run(module); // 条件常量传播
        changed |= new InstCombine().run(module); // 局部代数化简
        changed |= new GVN().run(module); // 全局值编号
        return changed; // 返回变化结果
    } // 结束标量组

    private boolean runCfg(IRModule module) { // 执行控制流组
        boolean changed = false; // 记录组内变化
        changed |= new SimplifyCFG().run(module); // 简化控制流图
        changed |= new DCE().run(module); // 删除无用指令
        return changed; // 返回变化结果
    } // 结束控制流组

    private boolean runCall(IRModule module) { // 执行调用组
        boolean changed = false; // 记录组内变化
        changed |= new TailRecursion().run(module); // 直接尾递归转循环
        changed |= new Inliner().run(module); // 小函数内联
        return changed; // 返回变化结果
    } // 结束调用组

    private boolean runMemory(IRModule module) { // 执行访存组
        boolean changed = false; // 记录组内变化
        changed |= new LoadElimination().run(module); // 转发与冗余加载消除
        changed |= new DSE().run(module); // 删除被覆盖的写
        return changed; // 返回变化结果
    } // 结束访存组

    private boolean runLoop(IRModule module) { // 执行循环组
        boolean changed = false; // 记录组内变化
        changed |= new LoopCanonicalize().run(module); // 规范化循环
        changed |= new LICM().run(module); // 外提不变量
        //changed |= new LoopStrengthReduce().run(module); // 削弱归纳变量
        changed |= new LoopUnroll().run(module); // 展开循环
        return changed; // 返回变化结果
    } // 结束循环组
} // 结束流水线
