package impl.probe.a; // A组探针包

import impl.ir.BasicBlock; // 基本块定义
import impl.ir.ConstantInt; // 整型常量
import impl.ir.Function; // 函数定义
import impl.ir.IRBuilder; // IR构造器
import impl.ir.IRModule; // IR模块
import impl.ir.IRPrinter; // IR打印器
import impl.ir.Instruction; // 指令定义
import impl.ir.PhiInst;
import impl.ir.Value; // 值基类
import impl.opt.arith.ArithmeticLowering;
import impl.opt.arith.RangeAnalysis; // 范围分析

import java.util.List; // 列表接口

import static impl.ir.IRType.Scalar.I32; // 三十二位整型

public final class RangeTest { // 范围分析测试
    private RangeTest() {} // 禁止实例化

    public static void main(String[] args) { // 测试入口
        testNestedRange(); // 嵌套分支范围
        testJoinNoLeak(); // 汇合不泄漏
        testRemainderRange(); // 余数区间计算
        testCounter(true);
        testCounter(false);
        testNoIrMutation(); // 分析不改IR
        System.out.println("[PASS] range analysis"); // 输出通过标记
    } // 结束测试入口

    private static void testCounter(boolean roundDown) {
        IRModule module = new IRModule();
        Function f = module.addFunction("counter", I32, List.of(I32));
        BasicBlock entry = f.addBlock("entry");
        BasicBlock body = f.addBlock("body");
        BasicBlock exit = f.addBlock("exit");
        IRBuilder b = new IRBuilder(f);
        b.positionAtEnd(entry);
        Value n = f.parameters().get(0);
        Value limit = roundDown ? b.createBinary(Instruction.Opcode.AND, n, ConstantInt.i32(-4)) : n;
        b.createBr(body);
        b.positionAtEnd(body);
        PhiInst i = b.createPhi(I32);
        i.addIncoming(entry, ConstantInt.i32(0));
        Instruction rem = b.createBinary(Instruction.Opcode.SREM, i, ConstantInt.i32(-8));
        Value next = b.createBinary(Instruction.Opcode.ADD, i, ConstantInt.i32(4));
        i.addIncoming(body, next);
        b.createCondBr(b.createICmp(Instruction.Predicate.SLT, next, limit), body, exit);
        b.positionAtEnd(exit);
        b.createRet(rem);

        // With an arbitrary limit near INT_MAX, the next addition can wrap to a negative i32.
        RangeAnalysis.Interval range = new RangeAnalysis(f).rangeAt(i, rem);
        check((range.lo() >= 0) == roundDown, "a positive step alone does not prove a nonnegative counter");
        new ArithmeticLowering().run(module);
        Value result = exit.terminator().operand(0);
        check((result instanceof Instruction instruction && instruction.opcode() == Instruction.Opcode.AND)
                == roundDown, "mask a signed remainder only for nonnegative counters");
    }

    private static void testNestedRange() { // 测试嵌套范围细化
        IRModule module = new IRModule(); // 新建模块
        Function read = module.addFunction("read", I32, List.of()); // 声明读取函数
        Function function = module.addFunction("nested", I32, List.of()); // 被测函数
        BasicBlock entry = function.addBlock("entry"); // 入口块
        BasicBlock t1 = function.addBlock("t1"); // 外层真块
        BasicBlock f1 = function.addBlock("f1"); // 外层假块
        BasicBlock t2 = function.addBlock("t2"); // 内层真块
        BasicBlock f2 = function.addBlock("f2"); // 内层假块
        IRBuilder builder = new IRBuilder(function); // 创建构造器
        builder.positionAtEnd(entry); // 定位入口块
        Value x = builder.createCall(read, List.of()); // 读取运行时值
        Value outer = builder.createICmp(Instruction.Predicate.SGE, // 外层条件
                x, ConstantInt.i32(0)); // x大于等于零
        builder.createCondBr(outer, t1, f1); // 条件跳转
        builder.positionAtEnd(t1); // 定位外层真块
        Value inner = builder.createICmp(Instruction.Predicate.SGT, // 内层条件
                ConstantInt.i32(194), x); // 194大于x
        Value cast = builder.createZExt(inner); // 转为整数
        Value again = builder.createICmp(Instruction.Predicate.NE, // 恢复条件
                cast, ConstantInt.i32(0)); // 是否非零
        builder.createCondBr(again, t2, f2); // 条件跳转
        builder.positionAtEnd(t2); // 定位内层真块
        Instruction rem = builder.createBinary(Instruction.Opcode.SREM, // 取模指令
                x, ConstantInt.i32(97)); // x模九十七
        Instruction plus = builder.createBinary(Instruction.Opcode.ADD, // 后续使用
                rem, ConstantInt.i32(1)); // 余数加一
        builder.createRet(plus); // 返回结果
        builder.positionAtEnd(f2); // 定位内层假块
        builder.createRet(x); // 返回原值
        builder.positionAtEnd(f1); // 定位外层假块
        builder.createRet(x); // 返回原值
        RangeAnalysis analysis = new RangeAnalysis(function); // 创建范围分析
        RangeAnalysis.Interval xRange = analysis.rangeAt(x, rem); // 查询余数点范围
        check(xRange.equals(new RangeAnalysis.Interval(0, 193)), // 期望区间零到一百九十三
                "nested range should be [0,193], got " + xRange); // 检查结果
        RangeAnalysis.Interval remRange = analysis.rangeAt(rem, plus); // 查询余数范围
        check(remRange.equals(new RangeAnalysis.Interval(0, 96)), // 余数应在零到九十六
                "remainder range should be [0,96]"); // 检查余数区间
    } // 结束嵌套范围测试

    private static void testJoinNoLeak() { // 测试汇合不泄漏范围
        IRModule module = new IRModule(); // 新建模块
        Function read = module.addFunction("read", I32, List.of()); // 声明读取函数
        Function function = module.addFunction("joinLeak", I32, List.of()); // 被测函数
        BasicBlock entry = function.addBlock("entry"); // 入口块
        BasicBlock t = function.addBlock("t"); // 真分支块
        BasicBlock f = function.addBlock("f"); // 假分支块
        BasicBlock join = function.addBlock("join"); // 汇合块
        IRBuilder builder = new IRBuilder(function); // 创建构造器
        builder.positionAtEnd(entry); // 定位入口块
        Value x = builder.createCall(read, List.of()); // 读取运行时值
        Value condition = builder.createICmp(Instruction.Predicate.SLT, // 条件
                x, ConstantInt.i32(10)); // x小于十
        builder.createCondBr(condition, t, f); // 条件跳转
        builder.positionAtEnd(t); // 定位真分支
        builder.createBr(join); // 跳向汇合
        builder.positionAtEnd(f); // 定位假分支
        builder.createBr(join); // 跳向汇合
        builder.positionAtEnd(join); // 定位汇合块
        Instruction rem = builder.createBinary(Instruction.Opcode.SREM, // 汇合后取模
                x, ConstantInt.i32(3)); // x模三
        builder.createRet(rem); // 返回结果
        RangeAnalysis analysis = new RangeAnalysis(function); // 创建范围分析
        RangeAnalysis.Interval joinRange = analysis.rangeAt(x, rem); // 查询汇合点范围
        check(joinRange.equals(RangeAnalysis.FULL), // 汇合处应恢复全范围
                "branch fact must not leak to join"); // 检查不泄漏
    } // 结束汇合测试

    private static void testRemainderRange() { // 测试负数余数区间
        IRModule module = new IRModule(); // 新建模块
        Function function = module.addFunction("negBound", I32, List.of(I32)); // 被测函数
        BasicBlock entry = function.addBlock("entry"); // 入口块
        IRBuilder builder = new IRBuilder(function); // 创建构造器
        builder.positionAtEnd(entry); // 定位入口块
        Value x = function.parameters().get(0); // 读取参数
        Instruction rem = builder.createBinary(Instruction.Opcode.SREM, // 取模指令
                x, ConstantInt.i32(4)); // x模四
        Instruction plus = builder.createBinary(Instruction.Opcode.ADD, // 使用余数
                rem, ConstantInt.i32(0)); // 占位加法
        builder.createRet(plus); // 返回结果
        RangeAnalysis analysis = new RangeAnalysis(function); // 创建范围分析
        check(analysis.rangeAt(x, rem).equals(RangeAnalysis.FULL), // 参数为全范围
                "parameter remains full range"); // 检查参数范围
        RangeAnalysis.Interval remRange = analysis.rangeAt(rem, plus); // 查询余数范围
        check(remRange.equals(new RangeAnalysis.Interval(-3, 3)), // 余数在负三到三
                "signed remainder spans [-3,3]"); // 检查余数区间
    } // 结束余数区间测试

    private static void testNoIrMutation() { // 测试分析只读
        IRModule module = new IRModule(); // 新建模块
        Function function = module.addFunction("readonly", I32, List.of(I32)); // 被测函数
        BasicBlock entry = function.addBlock("entry"); // 入口块
        IRBuilder builder = new IRBuilder(function); // 创建构造器
        builder.positionAtEnd(entry); // 定位入口块
        Value x = function.parameters().get(0); // 读取参数
        Instruction rem = builder.createBinary(Instruction.Opcode.SREM, // 取模指令
                x, ConstantInt.i32(5)); // x模五
        builder.createRet(rem); // 返回结果
        String before = new IRPrinter().print(module); // 记录分析前IR
        RangeAnalysis analysis = new RangeAnalysis(function); // 创建范围分析
        RangeAnalysis.Interval first = analysis.rangeAt(rem, rem); // 首次查询
        RangeAnalysis.Interval second = analysis.rangeAt(rem, rem); // 再次查询
        String after = new IRPrinter().print(module); // 记录分析后IR
        check(first.equals(second), "queries are stable"); // 检查查询稳定
        check(before.equals(after), "analysis leaves IR unchanged"); // 检查IR未变
    } // 结束只读测试

    private static void check(boolean condition, String message) { // 断言条件成立
        if (!condition) throw new AssertionError(message); // 失败抛错
    } // 结束断言
} // 结束范围测试
