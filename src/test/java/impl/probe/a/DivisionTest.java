package impl.probe.a; // A组探针包

import impl.ir.BasicBlock; // 基本块定义
import impl.ir.ConstantInt; // 整型常量
import impl.ir.Function; // 函数定义
import impl.ir.IRBuilder; // IR构造器
import impl.ir.IRModule; // IR模块
import impl.ir.Instruction; // 指令定义
import impl.ir.Value; // 值基类
import impl.opt.arith.ArithmeticLowering; // 算术下探
import impl.opt.arith.DivisionPlan; // 除数方案

import java.util.List; // 列表接口

import static impl.ir.IRType.Scalar.I32; // 三十二位整型

public final class DivisionTest { // 除法与取模测试
    private DivisionTest() {} // 禁止实例化

    public static void main(String[] args) { // 测试入口
        testPlanClassification(); // 除数分类测试
        testPlanArithmetic(); // 参考商余测试
        testLoweringBasic(); // 基础改写测试
        testShortLeafArithmetic();
        testChainedRewrite(); // 链式改写测试
        testLoweringBounded(); // 有界取模测试
        testLoweringNegOneProof(); // 负一证明测试
        testLoweringUnchanged(); // 保留场景测试
        System.out.println("[PASS] division and remainder"); // 输出通过标记
    } // 结束测试入口

    private static void testPlanClassification() { // 测试除数分类
        int[] divisors = {0, 1, -1, 2, -2, 3, -3, 8, -8, 97, -97, // 常规除数集合
                100003, -100003, Integer.MAX_VALUE, Integer.MIN_VALUE}; // 边界除数
        for (int divisor : divisors) { // 遍历全部除数
            ReferenceDivision plan = ReferenceDivision.forDivisor(divisor); // 创建分类方案
            check(plan.divisor() == divisor, "divisor kept"); // 检查原始除数
            long magnitude = divisor == 0 ? 0 // 零除数绝对值
                    : divisor == Integer.MIN_VALUE ? 1L << 31 : Math.abs((long) divisor); // 计算绝对值
            check(plan.magnitude() == magnitude, "magnitude matches"); // 检查绝对值
            ReferenceDivision.Kind expected; // 期望分类
            if (divisor == 0) { // 零除数
                expected = ReferenceDivision.Kind.ZERO; // 零种类
            } else if (divisor == 1) { // 正一
                expected = ReferenceDivision.Kind.ONE; // 一种类
            } else if (divisor == -1) { // 负一
                expected = ReferenceDivision.Kind.NEG_ONE; // 负一种类
            } else if (divisor == Integer.MIN_VALUE) { // 最小负数
                expected = ReferenceDivision.Kind.INT_MIN; // 最小数种类
            } else if ((magnitude & (magnitude - 1)) == 0) { // 二的幂
                expected = ReferenceDivision.Kind.POWER_OF_TWO; // 二次幂种类
            } else { // 其他常量
                expected = ReferenceDivision.Kind.OTHER; // 其他种类
            } // 结束分类判断
            check(plan.kind() == expected, "kind matches " + divisor); // 检查分类
            check(plan.isPowerOfTwo() == (expected == ReferenceDivision.Kind.POWER_OF_TWO), // 检查幂判断
                    "power flag matches"); // 检查幂标记
            if (expected == ReferenceDivision.Kind.POWER_OF_TWO) { // 二次幂方案
                check(plan.shift() == Long.numberOfTrailingZeros(magnitude), // 移位量正确
                        "shift matches"); // 检查移位
                check(plan.multiplier() == 0, "power has no multiplier"); // 无乘数
            } else if (expected == ReferenceDivision.Kind.OTHER) { // 其他常量方案
                check(plan.shift() == -1, "other has no shift"); // 无移位
                check(plan.multiplier() == (1L << 32) / magnitude, // 乘数正确
                        "multiplier matches"); // 检查乘数
            } else { // 特殊除数
                check(plan.shift() == -1 && plan.multiplier() == 0, // 无移位乘数
                        "special plan empty"); // 检查特殊字段
            } // 结束分类字段检查
        } // 结束除数遍历
    } // 结束分类测试

    private static void testPlanArithmetic() { // 测试参考商余
        int[] divisors = {1, -1, 2, -2, 3, -3, 8, -8, 97, -97, // 测试除数集合
                100003, -100003, Integer.MAX_VALUE, Integer.MIN_VALUE}; // 大除数
        for (int divisor : divisors) { // 遍历除数
            ReferenceDivision plan = ReferenceDivision.forDivisor(divisor); // 创建方案
            long abs = divisor == Integer.MIN_VALUE // 计算绝对值
                    ? 1L << 31 : Math.abs((long) divisor); // 绝对值上界
            long[] candidates = {0, 1, -1, abs - 1, -(abs - 1), abs, -abs, // 基本候选值
                    2 * abs, -2 * abs, 3 * abs, -3 * abs, // 整数倍两侧
                    Integer.MIN_VALUE, Integer.MAX_VALUE, // 边界值
                    Integer.MIN_VALUE + 1, Integer.MAX_VALUE - 1}; // 近边界值
            for (long candidate : candidates) { // 遍历候选值
                if (candidate < Integer.MIN_VALUE || candidate > Integer.MAX_VALUE) continue; // 跳过越界值
                int value = (int) candidate; // 转为三十二位值
                if (divisor == -1 && value == Integer.MIN_VALUE) { // 未定义溢出组合
                    expectArithmetic(() -> plan.divide(value)); // 参考除法应抛错
                    expectArithmetic(() -> plan.remainder(value)); // 参考取模应抛错
                    expectArithmetic(() -> ReferenceDivision.multiplyDivide(value, divisor)); // 静态除法抛错
                    continue; // 跳过非法组合
                } // 结束溢出检查
                int quotient = value / divisor; // Java参考商
                int remainder = value % divisor; // Java参考余数
                if (plan.kind() == ReferenceDivision.Kind.OTHER) {
                    DivisionPlan magic = DivisionPlan.forDivisor(divisor);
                    check(magic.magnitude() == abs, "magic divisor magnitude");
                    long positiveDivisorQuotient = ((value * magic.signedMultiplier()) >> magic.signedShift())
                            + (value < 0 ? 1 : 0);
                    long signedQuotient = divisor < 0 ? -positiveDivisorQuotient : positiveDivisorQuotient;
                    check(signedQuotient == quotient, "signed multiply-high quotient matches");
                    check(value - positiveDivisorQuotient * abs == remainder, "signed multiply-high remainder matches");
                }
                check(plan.divide(value) == quotient, "plan quotient matches d=" + divisor + " x=" + value); // 检查方案商
                check(plan.remainder(value) == remainder, "plan remainder matches"); // 检查方案余
                check(ReferenceDivision.multiplyDivide(value, divisor) == quotient, // 静态商正确
                        "static quotient matches"); // 检查静态商
                check(ReferenceDivision.multiplyRemainder(value, divisor) == remainder, // 静态余正确
                        "static remainder matches"); // 检查静态余
                long q = quotient; // 扩宽商
                check(q * divisor + remainder == value, "q*d+r equals x"); // 检查恒等式
                check(Math.abs((long) remainder) < abs, "remainder abs bounded"); // 检查余数界
                check(remainder == 0 || (remainder > 0) == (value > 0), // 检查余数符号
                        "remainder sign follows dividend"); // 检查符号
            } // 结束候选值遍历
        } // 结束除数遍历
        expectArithmetic(() -> ReferenceDivision.multiplyDivide(7, 0)); // 零除抛错
        expectArithmetic(() -> ReferenceDivision.multiplyRemainder(7, 0)); // 取模零抛错
        ReferenceDivision zero = ReferenceDivision.forDivisor(0); // 零除数方案
        expectArithmetic(() -> zero.divide(1)); // 方案零除抛错
    } // 结束参考商余测试

    private static void testLoweringBasic() { // 测试基础改写
        IRModule module = new IRModule(); // 新建模块
        Function div8 = binaryFunction(module, "div8", Instruction.Opcode.SDIV, // 除以八
                true, 0, false, 8); // 参数除八
        Function rem8 = binaryFunction(module, "rem8", Instruction.Opcode.SREM, // 模八
                true, 0, false, 8); // 参数模八
        Function divNeg8 = binaryFunction(module, "divNeg8", Instruction.Opcode.SDIV, // 除以负八
                true, 0, false, -8); // 参数除负八
        Function remNeg8 = binaryFunction(module, "remNeg8", Instruction.Opcode.SREM, // 模负八
                true, 0, false, -8); // 参数模负八
        Function divOne = binaryFunction(module, "divOne", Instruction.Opcode.SDIV, // 除以一
                true, 0, false, 1); // 参数除一
        Function remOne = binaryFunction(module, "remOne", Instruction.Opcode.SREM, // 模一
                true, 0, false, 1); // 参数模一
        Function constDiv = binaryFunction(module, "constDiv", Instruction.Opcode.SDIV, // 常量除法
                false, 7, false, 2); // 七除二
        Function constRem = binaryFunction(module, "constRem", Instruction.Opcode.SREM, // 常量取模
                false, -7, false, 2); // 负七模二
        Function magicDiv = binaryFunction(module, "magicDiv", Instruction.Opcode.SDIV, // 其他除数
                true, 0, false, 3); // 参数除三
        Function keepMin = binaryFunction(module, "keepMin", Instruction.Opcode.SDIV, // 最小除数
                true, 0, false, Integer.MIN_VALUE); // 参数除最小负数
        boolean changed = new ArithmeticLowering().run(module); // 运行算术下探
        check(changed, "lowering reports rewrite"); // 应发生改写
        Value div8Value = retOf(div8); // 读取除八结果
        check(div8Value instanceof Instruction q && q.opcode() == Instruction.Opcode.ASHR, // 商为右移
                "div8 becomes ashr"); // 检查商结构
        check(count(div8, Instruction.Opcode.SDIV) == 0, "div8 sdiv removed"); // 除法已移除
        check(count(div8, Instruction.Opcode.AND) == 1
                && count(div8, Instruction.Opcode.MUL) == 0
                && count(div8, Instruction.Opcode.ADD) == 1 // 一个加法
                && count(div8, Instruction.Opcode.ASHR) == 2, "div8 uses sign bias and quotient shift");
        Value rem8Value = retOf(rem8); // 读取模八结果
        check(rem8Value instanceof Instruction r && r.opcode() == Instruction.Opcode.SUB, // 余数为减法
                "rem8 becomes sub"); // 检查余数结构
        check(count(rem8, Instruction.Opcode.SREM) == 0, "rem8 srem removed"); // 取模已移除
        check(count(rem8, Instruction.Opcode.ASHR) == 1 // 一个右移
                && count(rem8, Instruction.Opcode.AND) == 2
                && count(rem8, Instruction.Opcode.MUL) == 0
                && count(rem8, Instruction.Opcode.SUB) == 1, "rem8 expansion complete"); // 检查展开
        Value divNegValue = retOf(divNeg8); // 读取负八商
        check(divNegValue instanceof Instruction neg && neg.opcode() == Instruction.Opcode.SUB // 商取反
                && neg.operand(0) instanceof ConstantInt zero && zero.value() == 0, // 零减商
                "divNeg8 negates quotient"); // 检查负除数
        check(count(divNeg8, Instruction.Opcode.ASHR) == 2, "divNeg8 uses sign bias and quotient shift");
        Value remNegValue = retOf(remNeg8); // 读取负八余数
        check(remNegValue instanceof Instruction negRem && negRem.opcode() == Instruction.Opcode.SUB, // 余数减法
                "remNeg8 becomes sub"); // 检查负除数取模
        check(count(remNeg8, Instruction.Opcode.ASHR) == 1, "remNeg8 has ashr"); // 检查右移
        check(retOf(divOne) == divOne.parameters().get(0), "div one returns x"); // 除一恒等
        check(retOf(remOne) instanceof ConstantInt zero && zero.value() == 0, // 模一为零
                "rem one returns zero"); // 检查模一
        check(retOf(constDiv) instanceof ConstantInt three && three.value() == 3, // 七除二得三
                "constant division folded"); // 检查常量除
        check(retOf(constRem) instanceof ConstantInt minusOne && minusOne.value() == -1, // 负七模二得负一
                "constant remainder folded"); // 检查常量模
        check(count(magicDiv, Instruction.Opcode.SDIV) == 0
                && count(magicDiv, Instruction.Opcode.SEXT) == 1
                && count(magicDiv, Instruction.Opcode.TRUNC) == 1, "non-power-of-two division uses a wide product");
        check(retOf(keepMin) instanceof Instruction keptMin && keptMin.opcode() == Instruction.Opcode.SDIV, // 最小除数保留
                "int min divisor preserved"); // 检查保留
        check(!new ArithmeticLowering().run(module), "lowering idempotent"); // 幂等检查
    } // 结束基础改写测试

    private static void testShortLeafArithmetic() {
        IRModule module = new IRModule();
        Function remainder = returningComputedArithmetic(module, "shortRem", Instruction.Opcode.SREM, 97);
        Function pow2 = returningComputedArithmetic(module, "shortPow2", Instruction.Opcode.SREM, 8);
        Function quotient = returningComputedArithmetic(module, "shortDiv", Instruction.Opcode.SDIV, 97);
        check(new ArithmeticLowering().run(module), "power-of-two remainder and general quotient still lower");
        check(count(remainder, Instruction.Opcode.SREM) == 0 && count(remainder, Instruction.Opcode.SEXT) == 1,
                "lower general remainder in a short leaf");
        check(count(pow2, Instruction.Opcode.SREM) == 0 && count(pow2, Instruction.Opcode.ASHR) == 1,
                "keep the compact power-of-two rule enabled in short leaves");
        check(count(quotient, Instruction.Opcode.SDIV) == 0 && count(quotient, Instruction.Opcode.SEXT) == 1,
                "lower general quotient in a short leaf");
    }

    private static Function returningComputedArithmetic(IRModule module, String name,
                                                        Instruction.Opcode opcode, int divisor) {
        Function function = module.addFunction(name, I32, List.of(I32));
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(function.addBlock("entry"));
        Value input = builder.createBinary(Instruction.Opcode.ADD, function.parameters().get(0), ConstantInt.i32(7));
        builder.createRet(builder.createBinary(opcode, input, ConstantInt.i32(divisor)));
        return function;
    }

    private static void testChainedRewrite() { // 测试链式恒等改写
        IRModule module = new IRModule(); // 新建模块
        Function function = module.addFunction("chain", I32, List.of(I32)); // 被测函数
        BasicBlock entry = function.addBlock("entry"); // 入口块
        IRBuilder builder = new IRBuilder(function); // 创建构造器
        builder.positionAtEnd(entry); // 定位入口块
        Value x = function.parameters().get(0); // 读取参数
        Instruction first = builder.createBinary(Instruction.Opcode.SDIV, // 第一层除一
                x, ConstantInt.i32(1)); // 被除数为参数
        Instruction second = builder.createBinary(Instruction.Opcode.SDIV, // 第二层除一
                first, ConstantInt.i32(1)); // 复用上一层结果
        builder.createRet(second); // 返回第二层结果
        boolean changed = new ArithmeticLowering().run(module); // 运行算术下探
        check(changed, "chained identities rewritten"); // 应发生改写
        check(entry.terminator().operand(0) == x, "chain returns parameter"); // 应直接返回参数
        check(first.parent() == null && second.parent() == null, // 两层指令均删
                "chained divisions removed"); // 检查删除结果
        check(!new ArithmeticLowering().run(module), "chain idempotent"); // 幂等检查
    } // 结束链式改写测试

    private static void testLoweringBounded() { // 测试有界取模
        IRModule module = new IRModule(); // 新建模块
        Function boundedMod = module.addFunction("boundedMod", I32, List.of(I32)); // 比较减法函数
        BasicBlock modEntry = boundedMod.addBlock("entry"); // 入口块
        BasicBlock modT1 = boundedMod.addBlock("t1"); // 外层真块
        BasicBlock modF1 = boundedMod.addBlock("f1"); // 外层假块
        BasicBlock modT2 = boundedMod.addBlock("t2"); // 内层真块
        BasicBlock modF2 = boundedMod.addBlock("f2"); // 内层假块
        IRBuilder builder = new IRBuilder(boundedMod); // 创建构造器
        builder.positionAtEnd(modEntry); // 定位入口块
        Value modX = boundedMod.parameters().get(0); // 读取参数
        Value outer = builder.createICmp(Instruction.Predicate.SGE, // 外层条件
                modX, ConstantInt.i32(0)); // 大于等于零
        builder.createCondBr(outer, modT1, modF1); // 条件跳转
        builder.positionAtEnd(modT1); // 定位外层真块
        Value inner = builder.createICmp(Instruction.Predicate.SLT, // 内层条件
                modX, ConstantInt.i32(194)); // 小于一九四
        builder.createCondBr(inner, modT2, modF2); // 条件跳转
        builder.positionAtEnd(modT2); // 定位内层真块
        Value bounded = builder.createBinary(Instruction.Opcode.MUL, builder.createZExt(inner), ConstantInt.i32(193));
        Instruction modRem = builder.createBinary(Instruction.Opcode.SREM, // 取模指令
                bounded, ConstantInt.i32(97)); // 模九十七
        builder.createRet(modRem); // 返回余数
        builder.positionAtEnd(modF2); // 定位内层假块
        builder.createRet(modX); // 返回原值
        builder.positionAtEnd(modF1); // 定位外层假块
        builder.createRet(modX); // 返回原值
        Function boundedIdentity = module.addFunction("boundedIdentity", I32, List.of(I32)); // 恒等函数
        BasicBlock idEntry = boundedIdentity.addBlock("entry"); // 入口块
        BasicBlock idT1 = boundedIdentity.addBlock("t1"); // 外层真块
        BasicBlock idF1 = boundedIdentity.addBlock("f1"); // 外层假块
        BasicBlock idT2 = boundedIdentity.addBlock("t2"); // 内层真块
        BasicBlock idF2 = boundedIdentity.addBlock("f2"); // 内层假块
        IRBuilder idBuilder = new IRBuilder(boundedIdentity); // 创建构造器
        idBuilder.positionAtEnd(idEntry); // 定位入口块
        Value idX = boundedIdentity.parameters().get(0); // 读取参数
        Value idOuter = idBuilder.createICmp(Instruction.Predicate.SGE, // 外层条件
                idX, ConstantInt.i32(0)); // 大于等于零
        idBuilder.createCondBr(idOuter, idT1, idF1); // 条件跳转
        idBuilder.positionAtEnd(idT1); // 定位外层真块
        Value idInner = idBuilder.createICmp(Instruction.Predicate.SLT, // 内层条件
                idX, ConstantInt.i32(50)); // 小于五十
        idBuilder.createCondBr(idInner, idT2, idF2); // 条件跳转
        idBuilder.positionAtEnd(idT2); // 定位内层真块
        Value bit = idBuilder.createZExt(idInner);
        Instruction idRem = idBuilder.createBinary(Instruction.Opcode.SREM, // 取模指令
                bit, ConstantInt.i32(97)); // 模九十七
        idBuilder.createRet(idRem); // 返回余数
        idBuilder.positionAtEnd(idF2); // 定位内层假块
        idBuilder.createRet(idX); // 返回原值
        idBuilder.positionAtEnd(idF1); // 定位外层假块
        idBuilder.createRet(idX); // 返回原值
        Function unbounded = binaryFunction(module, "unbounded", Instruction.Opcode.SREM, // 无界取模
                true, 0, false, 97); // 参数模九十七
        boolean changed = new ArithmeticLowering().run(module); // 运行算术下探
        check(changed, "bounded lowering rewrites"); // 应发生改写
        Value boundedValue = modT2.terminator().operand(0); // 读取内层真块结果
        check(boundedValue instanceof Instruction sub && sub.opcode() == Instruction.Opcode.SUB, // 结果为减法
                "bounded mod becomes compare subtract"); // 检查比较减法
        check(count(boundedMod, Instruction.Opcode.SREM) == 0, "bounded mod removed"); // 取模移除
        check(count(boundedMod, Instruction.Opcode.ICMP) == 3, "extra compare inserted"); // 新增比较
        check(count(boundedMod, Instruction.Opcode.ZEXT) == 2, "zext inserted"); // 新增扩展
        check(count(boundedMod, Instruction.Opcode.MUL) == 2, "mul inserted"); // 新增乘法
        check(count(boundedMod, Instruction.Opcode.SUB) == 1, "sub inserted"); // 新增减法
        check(idT2.terminator().operand(0) == bit, // 恒等返回原操作数
                "bounded identity returns x"); // 检查恒等
        check(count(boundedIdentity, Instruction.Opcode.SREM) == 0, // 取模已移除
                "bounded identity srem removed"); // 检查移除
        check(count(unbounded, Instruction.Opcode.SREM) == 0 && count(unbounded, Instruction.Opcode.SEXT) == 1,
                "unbounded constant remainder uses a wide product");
        check(!new ArithmeticLowering().run(module), "bounded lowering idempotent"); // 幂等检查
    } // 结束有界取模测试

    private static void testLoweringNegOneProof() { // 测试负一除数证明
        IRModule module = new IRModule(); // 新建模块
        Function function = module.addFunction("negOne", I32, List.of(I32)); // 被测函数
        BasicBlock entry = function.addBlock("entry"); // 入口块
        BasicBlock safe = function.addBlock("safe"); // 安全块
        BasicBlock other = function.addBlock("other"); // 其他块
        IRBuilder builder = new IRBuilder(function); // 创建构造器
        builder.positionAtEnd(entry); // 定位入口块
        Value x = function.parameters().get(0); // 读取参数
        Value condition = builder.createICmp(Instruction.Predicate.SGE, // 条件
                x, ConstantInt.i32(0)); // 非负
        builder.createCondBr(condition, safe, other); // 条件跳转
        builder.positionAtEnd(safe); // 定位安全块
        Value safeValue = builder.createZExt(condition);
        Instruction quotient = builder.createBinary(Instruction.Opcode.SDIV, // 除以负一
                safeValue, ConstantInt.i32(-1)); // 安全除法
        Instruction remainder = builder.createBinary(Instruction.Opcode.SREM, // 模负一
                safeValue, ConstantInt.i32(-1)); // 安全取模
        Instruction sum = builder.createBinary(Instruction.Opcode.ADD, // 商余相加
                quotient, remainder); // 合并结果
        builder.createRet(sum); // 返回结果
        builder.positionAtEnd(other); // 定位其他块
        builder.createRet(x); // 返回原值
        boolean changed = new ArithmeticLowering().run(module); // 运行算术下探
        check(changed, "proved neg one rewritten"); // 应发生改写
        check(count(function, Instruction.Opcode.SDIV) == 0 // 除法已移除
                && count(function, Instruction.Opcode.SREM) == 0, "neg one ops removed"); // 取模已移除
        check(sum.operand(0) instanceof Instruction neg && neg.opcode() == Instruction.Opcode.SUB, // 商取反
                "neg one division becomes sub"); // 检查取反
        check(sum.operand(1) instanceof ConstantInt zero && zero.value() == 0, // 余数为零
                "neg one remainder becomes zero"); // 检查余数
        check(!new ArithmeticLowering().run(module), "neg one proof idempotent"); // 幂等检查
    } // 结束负一证明测试

    private static void testLoweringUnchanged() { // 测试保留场景
        IRModule module = new IRModule(); // 新建模块
        Function negOne = binaryFunction(module, "unsafeNegOne", Instruction.Opcode.SDIV, // 未知负一除法
                true, 0, false, -1); // 参数除负一
        Function negOneRem = binaryFunction(module, "unsafeNegOneRem", Instruction.Opcode.SREM, // 未知负一取模
                true, 0, false, -1); // 参数模负一
        Function variableDiv = binaryFunction(module, "variableDiv", Instruction.Opcode.SDIV,
                true, 0, true, 0);
        Function variableRem = binaryFunction(module, "variableRem", Instruction.Opcode.SREM,
                true, 0, true, 0);
        Function minOverflow = binaryFunction(module, "minOverflow", Instruction.Opcode.SDIV, // 溢出组合
                false, Integer.MIN_VALUE, false, -1); // 最小数除负一
        Function zeroDiv = binaryFunction(module, "zeroDiv", Instruction.Opcode.SDIV, // 零除数
                true, 0, false, 0); // 参数除零
        Function minDiv = binaryFunction(module, "minDiv", Instruction.Opcode.SREM, // 最小除数取模
                true, 0, false, Integer.MIN_VALUE); // 参数模最小数
        boolean changed = new ArithmeticLowering().run(module); // 运行算术下探
        check(!changed, "unsafe cases unchanged"); // 不应改写
        check(retOf(negOne) instanceof Instruction a && a.opcode() == Instruction.Opcode.SDIV, // 负一保留
                "unknown neg one sdiv preserved"); // 检查保留
        check(retOf(negOneRem) instanceof Instruction b && b.opcode() == Instruction.Opcode.SREM, // 负一模保留
                "unknown neg one srem preserved"); // 检查保留
        check(retOf(variableDiv) instanceof Instruction c && c.opcode() == Instruction.Opcode.SDIV,
                "variable sdiv preserved");
        check(retOf(variableRem) instanceof Instruction d && d.opcode() == Instruction.Opcode.SREM,
                "variable srem preserved");
        check(retOf(minOverflow) instanceof Instruction e && e.opcode() == Instruction.Opcode.SDIV, // 溢出保留
                "int min over neg one preserved"); // 检查保留
        check(retOf(zeroDiv) instanceof Instruction f && f.opcode() == Instruction.Opcode.SDIV, // 零除保留
                "zero divisor preserved"); // 检查保留
        check(retOf(minDiv) instanceof Instruction g && g.opcode() == Instruction.Opcode.SREM, // 最小除数保留
                "int min divisor preserved"); // 检查保留
    } // 结束保留场景测试

    private static Function binaryFunction(IRModule module, String name, // 创建二元函数
                                           Instruction.Opcode opcode, // 目标操作码
                                           boolean leftParam, int leftConst, // 左操作数配置
                                           boolean rightParam, int rightConst) { // 右操作数配置
        Function function = module.addFunction(name, I32, List.of(I32)); // 注册函数
        BasicBlock entry = function.addBlock("entry"); // 创建入口块
        IRBuilder builder = new IRBuilder(function); // 创建构造器
        builder.positionAtEnd(entry); // 定位入口块
        Value parameter = function.parameters().get(0); // 读取参数
        Value left = leftParam ? parameter : ConstantInt.i32(leftConst); // 生成左值
        Value right = rightParam ? parameter : ConstantInt.i32(rightConst); // 生成右值
        Value result = builder.createBinary(opcode, left, right); // 创建运算
        builder.createRet(result); // 返回结果
        return function; // 返回函数
    } // 结束二元函数创建

    private static Value retOf(Function function) { // 读取返回操作数
        return function.blocks().stream() // 遍历块
                .filter(block -> block.terminator() != null && block.terminator().opcode() == Instruction.Opcode.RET) // 找到返回
                .findFirst().orElseThrow().terminator().operand(0); // 返回首个操作数
    } // 结束返回读取

    private static int count(Function function, Instruction.Opcode opcode) { // 统计指令数量
        int total = 0; // 初始化计数
        for (BasicBlock block : function.blocks()) { // 遍历块
            for (Instruction instruction : block.instructions()) { // 遍历指令
                if (instruction.opcode() == opcode) total++; // 命中累加
            } // 结束指令遍历
        } // 结束块遍历
        return total; // 返回计数
    } // 结束指令统计

    private static void expectArithmetic(Runnable action) { // 断言算术异常
        try { // 捕获异常
            action.run(); // 执行动作
        } catch (ArithmeticException expected) { // 符合预期
            return; // 正常返回
        } // 结束捕获
        throw new AssertionError("expected ArithmeticException"); // 未抛错则失败
    } // 结束异常断言

    private static void check(boolean condition, String message) { // 断言条件成立
        if (!condition) throw new AssertionError(message); // 失败抛错
    } // 结束断言
} // 结束除法测试
