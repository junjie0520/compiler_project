package impl.opt; // 优化流水线包

import impl.ir.IRModule; // IR模块
import impl.opt.arith.ArithmeticLowering; // 算术下探
import impl.opt.cfg.DCE; // 死代码消除
import impl.opt.cfg.SimplifyCFG; // 控制流简化
import impl.opt.loop.LICM; // 循环不变量外提
import impl.opt.loop.LoopCanonicalize; // 循环规范化
import impl.opt.loop.LoopStrengthReduce; // 循环强度削弱
import impl.opt.loop.LoopUnroll; // 循环展开
import impl.opt.scalar.GVN; // 全局值编号
import impl.opt.scalar.InstCombine; // 局部指令化简
import impl.opt.scalar.SCCP; // 稀疏常量传播

import java.util.Arrays; // 数组工具
import java.util.List; // 列表接口
import java.util.Set; // 集合接口

public final class Pipeline { // 优化流水线入口
    private static final Set<String> KNOWN = Set.of("scalar", "cfg", "loop", "arith"); // 已注册组

    public void run(IRModule module) { // 执行优化流水线
        optimize(module); // 忽略变化结果
    } // 结束流水线入口

    public boolean optimize(IRModule module) { // 执行并报告变化
        String groups = System.getProperty("spl.opt", "scalar,cfg,loop,arith"); // 读取组开关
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
        if (enabled.contains("loop")) changed |= runLoop(module); // 循环优化组
        if (enabled.contains("arith")) changed |= new ArithmeticLowering().run(module); // 算术下探
        boolean cleanup = enabled.contains("loop") || enabled.contains("arith"); // 是否需要末轮清理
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

    private boolean runLoop(IRModule module) { // 执行循环组
        boolean changed = false; // 记录组内变化
        changed |= new LoopCanonicalize().run(module); // 规范化循环
        changed |= new LICM().run(module); // 外提不变量
        //changed |= new LoopStrengthReduce().run(module); // 削弱归纳变量
        changed |= new LoopUnroll().run(module); // 展开循环
        return changed; // 返回变化结果
    } // 结束循环组
} // 结束流水线
