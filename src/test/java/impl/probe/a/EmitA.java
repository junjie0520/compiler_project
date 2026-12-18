package impl.probe.a; // A组探针包

import generated.SplLexer; // 词法分析器
import generated.Splc; // 语法分析器
import impl.Lowering; // 语法树下探
import impl.analysis.Mem2Reg; // 内存提升
import impl.ir.IRModule; // IR模块
import impl.ir.IRPrinter; // IR打印器
import impl.opt.Pipeline; // 优化流水线
import impl.opt.arith.ArithmeticLowering; // 算术下探
import impl.opt.scalar.GVN; // 全局值编号
import impl.opt.scalar.InstCombine; // 局部化简
import impl.opt.scalar.SCCP; // 常量传播
import org.antlr.v4.runtime.BailErrorStrategy; // 快速失败策略
import org.antlr.v4.runtime.CharStreams; // 字符流
import org.antlr.v4.runtime.CommonTokenStream; // 公共词法流

import java.nio.file.Path; // 文件路径

public final class EmitA { // 导出优化前后IR
    private EmitA() {} // 禁止实例化

    private static boolean optimize(IRModule module) { // 选择探针优化模式
        String pass = System.getProperty("spl.probe.pass", "pipeline"); // 读取模式开关
        return switch (pass) { // 按模式分派
            case "none" -> false; // 不执行优化
            case "sccp" -> new SCCP().run(module); // 仅运行常量传播
            case "instcombine" -> new InstCombine().run(module); // 仅运行局部化简
            case "gvn" -> new GVN().run(module); // 仅运行值编号
            case "scalar" -> { // 运行标量优化组
                boolean changed = new SCCP().run(module); // 执行常量传播
                changed |= new InstCombine().run(module); // 执行局部化简
                changed |= new GVN().run(module); // 执行值编号
                yield changed; // 返回变化结果
            } // 结束标量模式
            case "arith" -> new ArithmeticLowering().run(module); // 仅运行算术下探
            case "pipeline" -> new Pipeline().optimize(module); // 运行完整流水线
            default -> throw new IllegalArgumentException("unknown probe pass: " + pass); // 拒绝未知模式
        }; // 结束模式分派
    } // 结束优化选择

    public static void main(String[] args) throws Exception { // 探针入口
        var lexer = new SplLexer(CharStreams.fromPath(Path.of(args[1]))); // 读取源文件
        var parser = new Splc(new CommonTokenStream(lexer)); // 创建语法分析器
        parser.setErrorHandler(new BailErrorStrategy()); // 启用快速失败
        var module = new Lowering().lower(parser.program()); // 生成初始IR
        new Mem2Reg().run(module); // 提升内存槽
        if (args[0].equals("after")) { // 优化后模式
            boolean changed = optimize(module); // 执行所选优化
            System.err.println("changed=" + changed); // 报告是否改写
            if (Boolean.getBoolean("expectChange") && !changed) { // 期望发生改写
                throw new AssertionError("expected a rewrite"); // 未改写则失败
            } // 结束变化断言
        } else if (!args[0].equals("before")) { // 非法模式检查
            throw new IllegalArgumentException("before or after"); // 拒绝参数
        } // 结束模式判断
        System.out.print(new IRPrinter().print(module)); // 打印最终IR
    } // 结束探针入口
} // 结束探针工具
