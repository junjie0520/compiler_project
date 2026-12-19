package impl.opt.arith; // 算术优化包

import impl.analysis.CFGraph;
import impl.analysis.DominatorTree;
import impl.ir.BasicBlock; // 基本块定义
import impl.ir.ConstantInt; // 整型常量
import impl.ir.Function; // 函数定义
import impl.ir.IRBuilder; // IR构造器
import impl.ir.IRModule; // IR模块
import impl.ir.Instruction; // 指令定义
import impl.ir.Value; // 值基类
import impl.ir.WideConstantInt;
import impl.opt.loop.LoopInfo;
import impl.opt.scalar.IntFold; // 整数常量求值

import java.util.ArrayList; // 动态数组
import java.util.List; // 列表接口

import static impl.ir.IRType.Scalar.I32; // 三十二位整型

public final class ArithmeticLowering { // 常量除法与取模改写
    private static final int MAX_SMALL_LEAF_INSTRUCTIONS = 5;

    private enum Rule { // 改写规则
        CONST, IDENTITY, ZERO, NEGATE, RANGE_IDENT, RANGE_MOD, POW2_DIV, POW2_REM, MAGIC_DIV, MAGIC_REM, CONSTANT_POWER
    } // 结束规则定义

    private record Rewrite(Instruction old, Rule rule, Value replacement, // 改写计划
                           int immediate, int shift, long magnitude, boolean nonnegative) {
        Rewrite(Instruction old, Rule rule, Value replacement, int immediate, int shift, long magnitude) {
            this(old, rule, replacement, immediate, shift, magnitude, false);
        }
    } // 除数或指数、移位量与绝对值

    public boolean run(IRModule module) { // 遍历模块函数
        boolean changed = false; // 记录总体变化
        for (Function function : module.functions()) { // 遍历全部函数
            if (function.isDeclaration()) continue; // 跳过函数声明
            changed |= runFunction(function); // 改写单个函数
        } // 结束函数遍历
        return changed; // 返回改写结果
    } // 结束入口方法

    private boolean runFunction(Function function) { // 处理单个函数
        List<Rewrite> plans = new ArrayList<>(); // 收集改写计划
        collectPlans(function, plans); // 分析全部候选指令
        boolean changed = false; // 记录实际改写
        for (Rewrite plan : plans) { // 执行每个计划
            changed |= apply(function, plan); // 应用单条改写
        } // 结束计划执行
        return changed; // 返回改写结果
    } // 结束单函数处理

    private void collectPlans(Function function, List<Rewrite> plans) { // 收集减法计划
        RangeAnalysis ranges = new RangeAnalysis(function); // 创建范围分析
        List<LoopInfo.Loop> loops = null;
        DominatorTree dominators = null;
        boolean smallLeaf = function.blocks().size() == 1
                && function.entry().instructions().size() <= MAX_SMALL_LEAF_INSTRUCTIONS
                && function.entry().instructions().stream().noneMatch(i -> i.opcode() == Instruction.Opcode.CALL);
        for (BasicBlock block : List.copyOf(function.blocks())) { // 遍历块快照
            for (Instruction instruction : List.copyOf(block.instructions())) { // 遍历指令快照
                if (instruction.parent() == null) continue; // 跳过已删指令
                if (instruction instanceof Instruction.Call call && call.callee().isDeclaration()
                        && call.callee().name().equals("__spl_pow")) {
                    Integer exponent = IntFold.asI32(call.operand(1));
                    if (exponent != null) plans.add(new Rewrite(call, Rule.CONSTANT_POWER, null, exponent, -1, 0));
                    continue;
                }
                Instruction.Opcode opcode = instruction.opcode(); // 读取操作码
                if (opcode != Instruction.Opcode.SDIV // 仅处理有符号除
                        && opcode != Instruction.Opcode.SREM) continue; // 仅处理有符号模
                if (!instruction.type().equals(I32) || instruction.operandCount() != 2) continue; // 仅处理i32二元
                Value left = instruction.operand(0); // 读取被除数
                Value right = instruction.operand(1); // 读取除数
                if (!left.type().equals(I32) || !right.type().equals(I32)) continue; // 检查操作数类型
                Integer divisor = IntFold.asI32(right); // 读取常量除数
                if (divisor == null || divisor == 0) continue; // 跳过变量与零除
                boolean remainder = opcode == Instruction.Opcode.SREM; // 是否为取模
                ConstantInt folded = IntFold.evaluateBinary(opcode, left, right); // 尝试常量折叠
                if (folded != null) { // 双常量安全求值
                    plans.add(new Rewrite(instruction, Rule.CONST, folded, divisor, -1, 0)); // 直接替换常量
                    continue; // 继续下一条
                } // 结束常量折叠
                if (divisor == 1) { // 除数为一
                    if (remainder) { // 取模一
                        plans.add(new Rewrite(instruction, Rule.ZERO, null, divisor, -1, 0)); // 结果恒为零
                    } else { // 除以一
                        plans.add(new Rewrite(instruction, Rule.IDENTITY, null, divisor, -1, 0)); // 结果等于被除数
                    } // 结束模一判断
                    continue; // 继续下一条
                } // 结束除数一处理
                if (divisor == -1) { // 除数为负一
                    RangeAnalysis.Interval range = ranges.rangeAt(left, instruction); // 查询被除数范围
                    if (range.lo() <= RangeAnalysis.MIN_I32) continue; // 可能溢出则保留
                    Rule rule = remainder ? Rule.ZERO : Rule.NEGATE; // 选择取模或取反
                    plans.add(new Rewrite(instruction, rule, null, divisor, -1, 0)); // 记录安全改写
                    continue; // 继续下一条
                } // 结束负一处理
                if (divisor == Integer.MIN_VALUE) continue; // 最小负数路径保留
                long magnitude = Math.abs((long) divisor); // 计算除数绝对值
                RangeAnalysis.Interval range = ranges.rangeAt(left, instruction);
                boolean nonnegative = range.lo() >= 0;
                if (nonnegative && range.hi() < magnitude) {
                    plans.add(new Rewrite(instruction, remainder ? Rule.RANGE_IDENT : Rule.ZERO,
                            null, divisor, -1, magnitude));
                    continue;
                }
                if (remainder && nonnegative && range.hi() < 2L * magnitude
                        && (magnitude & (magnitude - 1)) != 0) {
                    plans.add(new Rewrite(instruction, Rule.RANGE_MOD, null, (int) magnitude, -1, magnitude));
                    continue;
                }
                if ((magnitude & (magnitude - 1)) == 0) { // 绝对值为二次幂
                    int shift = Long.numberOfTrailingZeros(magnitude); // 计算移位量
                    if (shift >= 1 && shift <= 30) { // 允许的移位范围
                        Rule rule = remainder ? Rule.POW2_REM : Rule.POW2_DIV; // 选择商或余数
                        plans.add(new Rewrite(instruction, rule, null, divisor, shift, magnitude, nonnegative)); // 记录二次幂改写
                    } // 结束移位范围判断
                } else {
                    if (remainder && smallLeaf && returnsComputedRemainder(instruction, block)) continue;
                    if (loops == null) {
                        loops = new LoopInfo(function).loops();
                        dominators = new DominatorTree(new CFGraph(function));
                    }
                    if (!profitableMagicBlock(block, loops, dominators)) continue;
                    Rule rule = remainder ? Rule.MAGIC_REM : Rule.MAGIC_DIV;
                    plans.add(new Rewrite(instruction, rule, null, divisor, -1, magnitude, nonnegative));
                } // 结束二次幂处理
            } // 结束指令遍历
        } // 结束块遍历
    } // 结束计划收集

    private static boolean returnsComputedRemainder(Instruction remainder, BasicBlock block) {
        // Keep a short scalar helper compact when its last computation is a remainder.
        Instruction exit = block.terminator();
        return remainder.operand(0) instanceof Instruction && remainder.uses().size() == 1
                && exit != null && exit.opcode() == Instruction.Opcode.RET && exit.operandCount() == 1
                && exit.operand(0) == remainder;
    }

    private static boolean profitableMagicBlock(BasicBlock block, List<LoopInfo.Loop> loops,
                                                DominatorTree dominators) {
        for (LoopInfo.Loop loop : loops) {
            if (!loop.members().contains(block)) continue;
            // Avoid expanding division on optional paths inside the innermost loop.
            return loop.backEdges().stream().allMatch(edge -> dominators.dominates(block, edge.from()));
        }
        return true;
    }

    private boolean apply(Function function, Rewrite plan) { // 执行单条改写
        Instruction old = plan.old(); // 读取旧指令
        if (old.parent() == null) return false; // 跳过已删指令
        Value replacement = switch (plan.rule()) { // 按规则生成替换
            case CONST -> plan.replacement(); // 直接使用常量
            case IDENTITY -> old.operand(0); // 读取当前被除数
            case ZERO -> ConstantInt.i32(0); // 生成零常量
            case NEGATE -> { // 生成取反
                IRBuilder builder = builderBefore(function, old); // 创建前置构造器
                yield builder.createBinary(Instruction.Opcode.SUB, // 零减被除数
                        ConstantInt.i32(0), old.operand(0)); // 得到相反数
            } // 结束取反生成
            case RANGE_IDENT -> old.operand(0); // 读取当前被除数
            case RANGE_MOD -> buildRangeMod(function, old, plan.immediate()); // 生成比较减法
            case POW2_DIV -> buildPow2Divide(function, old, plan); // 生成二次幂除法
            case POW2_REM -> buildPow2Remainder(function, old, plan); // 生成二次幂取模
            case MAGIC_DIV, MAGIC_REM -> buildMagicDivision(function, old, plan);
            case CONSTANT_POWER -> buildPower(function, old, plan.immediate());
        }; // 结束规则分派
        if (replacement == null || replacement == old) return false; // 检查替换值有效
        if (!old.type().equals(replacement.type())) return false; // 检查类型一致
        old.replaceAllUsesWith(replacement); // 重定向全部使用
        old.eraseFromParent(); // 删除旧指令
        return true; // 报告改写成功
    } // 结束单条改写

    private static IRBuilder builderBefore(Function function, Instruction anchor) { // 创建前置构造器
        IRBuilder builder = new IRBuilder(function); // 新建IR构造器
        builder.positionBefore(anchor); // 定位到锚点之前
        return builder; // 返回已定位构造器
    } // 结束构造器创建

    private static Value buildMagicDivision(Function function, Instruction old, Rewrite rewrite) {
        IRBuilder builder = builderBefore(function, old);
        DivisionPlan division = DivisionPlan.forDivisor(rewrite.immediate());
        Value x = old.operand(0);
        Value wide = builder.createSExt(x);
        Value product = builder.createBinary(Instruction.Opcode.MUL, wide, new WideConstantInt(division.signedMultiplier()));
        Value high = builder.createBinary(Instruction.Opcode.ASHR, product, new WideConstantInt(division.signedShift()));
        Value quotient = builder.createTrunc(high);
        // Rounding the reciprocal up makes the signed shift round negative quotients one below truncation.
        if (!rewrite.nonnegative()) {
            Value signMask = builder.createBinary(Instruction.Opcode.ASHR, x, ConstantInt.i32(31));
            quotient = builder.createBinary(Instruction.Opcode.SUB, quotient, signMask);
        }
        if (rewrite.rule() == Rule.MAGIC_REM) {
            Value multiple = builder.createBinary(Instruction.Opcode.MUL, quotient, ConstantInt.i32((int) division.magnitude()));
            return builder.createBinary(Instruction.Opcode.SUB, x, multiple);
        }
        if (rewrite.immediate() > 0) return quotient;
        return builder.createBinary(Instruction.Opcode.SUB, ConstantInt.i32(0), quotient);
    }

    private static Value buildPower(Function function, Instruction call, int exponent) {
        if (exponent <= 0) return ConstantInt.i32(exponent == 0 ? 1 : 0);
        Value base = call.operand(0);
        Integer constant = IntFold.asI32(base);
        if (constant != null) {
            int product = constant;
            for (int bit = Integer.highestOneBit(exponent) >>> 1; bit != 0; bit >>>= 1) {
                product *= product;
                if ((exponent & bit) != 0) product *= constant;
            }
            return ConstantInt.i32(product);
        }

        IRBuilder builder = builderBefore(function, call);
        Value product = base;
        for (int bit = Integer.highestOneBit(exponent) >>> 1; bit != 0; bit >>>= 1) {
            product = builder.createBinary(Instruction.Opcode.MUL, product, product);
            if ((exponent & bit) != 0) product = builder.createBinary(Instruction.Opcode.MUL, product, base);
        }
        return product;
    }

    private static Value buildRangeMod(Function function, Instruction old, int divisor) { // 生成比较减法取模
        IRBuilder builder = builderBefore(function, old); // 创建前置构造器
        Value x = old.operand(0); // 读取被除数
        Value compare = builder.createICmp(Instruction.Predicate.SGE, // 判断是否达到除数
                x, ConstantInt.i32(divisor)); // 比较x与除数
        Value bit = builder.createZExt(compare); // 布尔转整数
        Value product = builder.createBinary(Instruction.Opcode.MUL, // 计算偏移
                bit, ConstantInt.i32(divisor)); // 0或除数
        return builder.createBinary(Instruction.Opcode.SUB, x, product); // 返回余数
    } // 结束比较减法生成

    private static Value buildPow2Divide(Function function, Instruction old, Rewrite plan) { // 生成二次幂除法
        IRBuilder builder = builderBefore(function, old); // 创建前置构造器
        Value biased = biasForTruncation(builder, old.operand(0), plan);
        Value quotient = builder.createBinary(Instruction.Opcode.ASHR, biased, ConstantInt.i32(plan.shift()));
        if (plan.immediate() > 0) return quotient; // 正除数直接使用
        Value zero = ConstantInt.i32(0); // 生成零常量
        return builder.createBinary(Instruction.Opcode.SUB, zero, quotient); // 负除数取反商
    } // 结束二次幂除法生成

    private static Value buildPow2Remainder(Function function, Instruction old, Rewrite plan) { // 生成二次幂取模
        IRBuilder builder = builderBefore(function, old); // 创建前置构造器
        if (plan.nonnegative()) {
            return builder.createBinary(Instruction.Opcode.AND, old.operand(0),
                    ConstantInt.i32((int) plan.magnitude() - 1));
        }
        Value x = old.operand(0);
        Value biased = biasForTruncation(builder, x, plan);
        // Clearing the low bits gives trunc(x / |d|) * |d| without a shift and multiply.
        Value multiple = builder.createBinary(Instruction.Opcode.AND, biased, ConstantInt.i32(-(int) plan.magnitude()));
        return builder.createBinary(Instruction.Opcode.SUB, x, multiple);
    }

    private static Value biasForTruncation(IRBuilder builder, Value x, Rewrite plan) {
        if (plan.nonnegative()) return x;
        // Arithmetic shift rounds down. Add |d|-1 only to negative dividends to round toward zero.
        Value signMask = builder.createBinary(Instruction.Opcode.ASHR, x, ConstantInt.i32(31));
        Value bias = builder.createBinary(Instruction.Opcode.AND, signMask, ConstantInt.i32((int) plan.magnitude() - 1));
        return builder.createBinary(Instruction.Opcode.ADD, x, bias);
    }
} // 结束算术下探
