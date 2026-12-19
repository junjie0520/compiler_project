package impl.opt.arith; // 算术优化包

import impl.analysis.CFGraph; // 控制流图
import impl.analysis.DominatorTree; // 支配树
import impl.ir.BasicBlock; // 基本块定义
import impl.ir.ConstantInt; // 整型常量
import impl.ir.Function; // 函数定义
import impl.ir.Instruction; // 指令定义
import impl.ir.PhiInst; // φ指令
import impl.ir.Value; // 值基类
import impl.ir.ZeroInitializer; // 零初始化值

import java.util.Collections; // 集合工具
import java.util.IdentityHashMap; // 身份映射
import java.util.List; // 列表接口
import java.util.Map; // 映射接口
import java.util.Set; // 集合接口

import static impl.ir.IRType.Scalar.I1; // 一位整型
import static impl.ir.IRType.Scalar.I32; // 三十二位整型

public final class RangeAnalysis { // 保守有符号区间分析
    public static final long MIN_I32 = Integer.MIN_VALUE; // i32最小值
    public static final long MAX_I32 = Integer.MAX_VALUE; // i32最大值
    public static final Interval FULL = new Interval(MIN_I32, MAX_I32); // 完整区间

    public record Interval(long lo, long hi) { // 闭区间表示
        public Interval { // 检查区间合法
            if (lo > hi) throw new IllegalArgumentException("empty interval"); // 拒绝空区间
        } // 结束区间检查

        public boolean isFull() { // 判断完整区间
            return lo == MIN_I32 && hi == MAX_I32; // 比较上下界
        } // 结束完整判断

        public long size() { // 计算区间宽度
            return hi - lo + 1; // 返回元素个数
        } // 结束宽度计算
    } // 结束区间定义

    private final Function function; // 所属函数
    private final CFGraph cfg; // 函数控制流图
    private final DominatorTree dom; // 函数支配树
    private final Map<Instruction, IdentityHashMap<Value, Interval>> cache = // 查询缓存
            new IdentityHashMap<>(); // 按使用点缓存
    private final Set<Value> visiting = // 递归访问标记
            Collections.newSetFromMap(new IdentityHashMap<>()); // 防止循环递归

    public RangeAnalysis(Function function) { // 构造单函数分析
        this.function = function; // 保存目标函数
        this.cfg = new CFGraph(function); // 构建控制流图
        this.dom = new DominatorTree(cfg); // 构建支配树
    } // 结束构造方法

    public Interval rangeAt(Value value, Instruction use) { // 查询使用点区间
        if (value == null || use == null || use.parent() == null) return FULL; // 检查输入有效
        if (!value.type().equals(I32) && !value.type().equals(I1)) return FULL; // 仅支持整数
        cache.clear(); // 清除旧查询缓存
        visiting.clear(); // 清除访问标记
        return intervalOf(value, use); // 计算该点区间
    } // 结束区间查询

    private Interval intervalOf(Value value, Instruction context) { // 递归计算区间
        if (context == null || context.parent() == null) return FULL; // 无效使用点
        IdentityHashMap<Value, Interval> contextCache = cache.get(context); // 读取使用点缓存
        if (contextCache == null) { // 首次查询该使用点
            contextCache = new IdentityHashMap<>(); // 创建缓存表
            cache.put(context, contextCache); // 记录缓存表
        } // 结束缓存创建
        Interval cached = contextCache.get(value); // 查询缓存结果
        if (cached != null) return cached; // 命中缓存直接返回
        if (!visiting.add(value)) return FULL; // 循环依赖取全范围
        Interval base = baseInterval(value, context); // 计算结构区间
        Interval refined = refine(value, context, base); // 叠加分支事实
        visiting.remove(value); // 移除访问标记
        contextCache.put(value, refined); // 写入缓存结果
        return refined; // 返回最终区间
    } // 结束区间计算

    private Interval baseInterval(Value value, Instruction context) { // 计算结构区间
        if (value instanceof ConstantInt constant) { // 处理整型常量
            if (constant.type().equals(I32) || constant.type().equals(I1)) { // 支持整数类型
                return new Interval(constant.value(), constant.value()); // 单点区间
            } // 结束类型判断
            return FULL; // 其他类型未知
        } // 结束常量处理
        if (value instanceof ZeroInitializer zero) { // 处理零初始化
            if (zero.type().equals(I32) || zero.type().equals(I1)) { // 支持整数类型
                return new Interval(0, 0); // 零单点区间
            } // 结束类型判断
            return FULL; // 其他类型未知
        } // 结束零值处理
        if (value instanceof Function.Parameter) return FULL; // 形参未知
        if (!(value instanceof Instruction instruction)) return FULL; // 非指令未知
        return switch (instruction.opcode()) { // 按指令操作码计算
            case PHI -> phiInterval((PhiInst) instruction, context); // 合并全部输入
            case ADD, SUB, MUL -> arithmeticInterval(instruction, context); // 区间算术
            case SDIV -> divideInterval(instruction, context); // 有符号除法
            case SREM -> remainderInterval(instruction, context); // 有符号取模
            case ICMP -> new Interval(0, 1); // 布尔结果范围
            case ZEXT -> instruction.operand(0).type().equals(I1) // 零扩展布尔
                    ? new Interval(0, 1) : FULL; // 其他类型未知
            default -> FULL; // 访存调用等未知
        }; // 结束操作码分派
    } // 结束结构区间

    private Interval arithmeticInterval(Instruction instruction, Instruction context) { // 计算算术区间
        if (!instruction.type().equals(I32)) return FULL; // 仅处理i32
        Interval left = intervalOf(instruction.operand(0), context); // 左操作数区间
        Interval right = intervalOf(instruction.operand(1), context); // 右操作数区间
        return switch (instruction.opcode()) { // 按操作码计算
            case ADD -> add(left, right); // 计算加法区间
            case SUB -> subtract(left, right); // 计算减法区间
            case MUL -> multiply(left, right); // 计算乘法区间
            default -> FULL; // 其他返回全范围
        }; // 结束算术分派
    } // 结束算术区间

    private Interval divideInterval(Instruction instruction, Instruction context) { // 计算除法区间
        if (!instruction.type().equals(I32)) return FULL; // 仅处理i32
        Interval left = intervalOf(instruction.operand(0), context); // 被除数区间
        Interval right = intervalOf(instruction.operand(1), context); // 除数区间
        if (right.lo() != right.hi()) return FULL; // 仅支持常量除数
        long divisor = right.lo(); // 读取除数常量
        if (divisor <= 0) return FULL; // 仅支持正除数
        if (left.lo() >= 0) { // 非负被除数
            return new Interval(left.lo() / divisor, left.hi() / divisor); // 非负整除
        } // 结束非负判断
        if (left.hi() <= 0) { // 非正被除数
            return new Interval(left.lo() / divisor, left.hi() / divisor); // 向零截断
        } // 结束非正判断
        return FULL; // 跨零被除数保守处理
    } // 结束除法区间

    private Interval remainderInterval(Instruction instruction, Instruction context) { // 计算取模区间
        if (!instruction.type().equals(I32)) return FULL; // 仅处理i32
        Interval left = intervalOf(instruction.operand(0), context); // 被除数区间
        Interval right = intervalOf(instruction.operand(1), context); // 除数区间
        if (right.lo() != right.hi()) return FULL; // 仅支持常量除数
        long divisor = right.lo(); // 读取除数常量
        if (divisor <= 0) return FULL; // 仅支持正除数
        if (divisor == 1) return new Interval(0, 0); // 模一恒为零
        long bound = divisor - 1; // 最大绝对值余数
        if (left.lo() >= 0) return new Interval(0, bound); // 非负余数
        if (left.hi() < 0) return new Interval(-bound, 0); // 非正余数
        return new Interval(-bound, bound); // 符号未知余数
    } // 结束取模区间

    /** Recognize a zero-based increasing counter only when the back edge proves no wrap. */
    private Interval counterInterval(PhiInst phi) {
        if (phi.type() != I32 || phi.operandCount() != 2) return null;
        int back = isZeroI32(phi.operand(0)) ? 1 : 0;
        if (!isZeroI32(phi.operand(1 - back))
                || !(phi.operand(back) instanceof Instruction next)
                || next.opcode() != Instruction.Opcode.ADD || next.operand(0) != phi) return null;
        Long step = asI32(next.operand(1));
        if (step == null || step <= 0) return null;

        BasicBlock header = phi.parent();
        BasicBlock latch = phi.incomingBlock(back);
        if (!(header.terminator() instanceof Instruction.Branch br) || br.operandCount() != 1
                || br.targets().get(0) != latch || br.targets().get(1) == latch) return null;
        Instruction.Compare test = branchCompare(br.operand(0));
        if (test == null || test.predicate() != Instruction.Predicate.SLT) return null;
        Value bound = test.operand(1);
        Long constant = asI32(bound);
        long maxBound = constant == null ? MAX_I32 : constant;

        if (header == latch && test.operand(0) == next) {
            // Rotated loop: the first group starts at zero, subsequent groups at next < limit.
            if (bound instanceof Instruction and && and.opcode() == Instruction.Opcode.AND) {
                Long mask = asI32(and.operand(1));
                if (mask != null) maxBound = mask & MAX_I32;
            }
            long last = Math.max(0, maxBound - 1);
            if (last + step <= MAX_I32) return new Interval(0, last);
        } else if (test.operand(0) == phi && step == 1
                && cfg.predecessors(latch).equals(List.of(header))) {
            // The increment executes only on i < bound. The exit value may equal bound.
            return new Interval(0, Math.max(0, maxBound));
        }
        return null;
    }

    private Interval phiInterval(PhiInst phi, Instruction context) { // 计算φ区间
        Interval counter = counterInterval(phi);
        if (counter != null) return counter;
        Interval result = null; // 尚无输入区间
        for (int i = 0; i < phi.operandCount(); i++) { // 遍历全部输入
            BasicBlock predecessor = phi.incomingBlock(i); // 读取前驱块
            Instruction edgeContext = predecessor.terminator() != null // 优先前驱终结
                    ? predecessor.terminator() : context; // 回退当前上下文
            Interval input = intervalOf(phi.operand(i), edgeContext); // 计算输入区间
            result = result == null ? input : envelope(result, input); // 合并输入区间
            if (result.isFull()) break; // 已达全范围
        } // 结束输入遍历
        return result == null ? FULL : result; // 无输入取全范围
    } // 结束φ区间

    private static Interval envelope(Interval left, Interval right) { // 计算区间包络
        return new Interval(Math.min(left.lo(), right.lo()), // 最小下界
                Math.max(left.hi(), right.hi())); // 最大上界
    } // 结束包络计算

    private static Interval add(Interval left, Interval right) { // 计算加法区间
        long lo = left.lo() + right.lo(); // 最小可能和
        long hi = left.hi() + right.hi(); // 最大可能和
        if (lo < MIN_I32 || hi > MAX_I32) return FULL; // 可能越过i32界限
        return new Interval(lo, hi); // 返回安全区间
    } // 结束加法区间

    private static Interval subtract(Interval left, Interval right) { // 计算减法区间
        long lo = left.lo() - right.hi(); // 最小可能差
        long hi = left.hi() - right.lo(); // 最大可能差
        if (lo < MIN_I32 || hi > MAX_I32) return FULL; // 可能越过i32界限
        return new Interval(lo, hi); // 返回安全区间
    } // 结束减法区间

    private static Interval multiply(Interval left, Interval right) { // 计算乘法区间
        long p1 = left.lo() * right.lo(); // 端点积一
        long p2 = left.lo() * right.hi(); // 端点积二
        long p3 = left.hi() * right.lo(); // 端点积三
        long p4 = left.hi() * right.hi(); // 端点积四
        long lo = Math.min(Math.min(p1, p2), Math.min(p3, p4)); // 最小积
        long hi = Math.max(Math.max(p1, p2), Math.max(p3, p4)); // 最大积
        if (lo < MIN_I32 || hi > MAX_I32) return FULL; // 可能越过i32界限
        return new Interval(lo, hi); // 返回安全区间
    } // 结束乘法区间

    private Interval refine(Value value, Instruction context, Interval base) { // 叠加分支事实
        if (!value.type().equals(I32)) return base; // 仅细化i32值
        BasicBlock useBlock = context.parent(); // 读取使用点所在块
        Interval result = base; // 从结构区间开始
        BasicBlock block = dom.immediateDominator(useBlock); // 从严格支配块向上
        while (block != null) { // 遍历全部支配祖先
            result = refineFromBlock(value, block, useBlock, result); // 应用该块分支
            block = dom.immediateDominator(block); // 继续向上查找
        } // 结束祖先遍历
        return result; // 返回细化结果
    } // 结束分支细化

    private Interval refineFromBlock(Value value, BasicBlock branchBlock, // 应用单块事实
                                     BasicBlock useBlock, Interval base) { // 目标值与当前区间
        if (!(branchBlock.terminator() instanceof Instruction.Branch branch)) return base; // 必须是分支块
        if (branch.operandCount() != 1) return base; // 跳过无条件跳转
        List<BasicBlock> targets = branch.targets(); // 读取分支目标
        if (targets.size() != 2) return base; // 仅处理条件分支
        BasicBlock trueTarget = targets.get(0); // 真目标块
        BasicBlock falseTarget = targets.get(1); // 假目标块
        if (trueTarget == falseTarget) return base; // 同目标无约束
        int slot = -1; // 记录命中槽位
        if (dom.dominates(trueTarget, useBlock) // 真边支配使用点
                && cfg.predecessors(trueTarget).equals(List.of(branchBlock))) { // 真目标单入边
            slot = 0; // 命中真边
        } else if (dom.dominates(falseTarget, useBlock) // 假边支配使用点
                && cfg.predecessors(falseTarget).equals(List.of(branchBlock))) { // 假目标单入边
            slot = 1; // 命中假边
        } // 结束目标判断
        if (slot < 0) return base; // 没有可用边
        Instruction.Compare compare = branchCompare(branch.operand(0)); // 解包比较条件
        if (compare == null) return base; // 无比较条件
        return applyCompareFact(compare, value, slot == 0, base); // 应用比较约束
    } // 结束单块事实

    private static Instruction.Compare branchCompare(Value condition) { // 解包分支条件
        if (!(condition instanceof Instruction.Compare outer)) return null; // 必须是比较
        if (outer.predicate() == Instruction.Predicate.NE // 检查外层不等
                && outer.operandCount() == 2) { // 检查操作数
            boolean leftZero = isZeroI32(outer.operand(0)); // 左侧是否为零
            boolean rightZero = isZeroI32(outer.operand(1)); // 右侧是否为零
            if (leftZero != rightZero) { // 恰有一侧为零
                Value other = leftZero ? outer.operand(1) : outer.operand(0); // 取另一侧
                if (other instanceof Instruction cast // 另一侧必须是指令
                        && cast.opcode() == Instruction.Opcode.ZEXT // 必须是零扩展
                        && cast.operandCount() == 1) { // 检查操作数个数
                    Value inner = cast.operand(0); // 读取内部条件
                    if (inner instanceof Instruction.Compare compare) return compare; // 返回内部比较
                    return null; // 内部非比较则跳过
                } // 结束扩展判断
            } // 结束外壳判断
        } // 结束包装判断
        return outer; // 直接返回比较
    } // 结束条件解包

    private static Interval applyCompareFact(Instruction.Compare compare, Value value, // 应用比较事实
                                             boolean truth, Interval base) { // 真假与基础区间
        if (compare.operandCount() != 2) return base; // 检查操作数个数
        if (!compare.operand(0).type().equals(I32) // 左操作数必须i32
                || !compare.operand(1).type().equals(I32)) return base; // 右操作数必须i32
        Value left = compare.operand(0); // 读取左操作数
        Value right = compare.operand(1); // 读取右操作数
        Instruction.Predicate predicate = compare.predicate(); // 读取比较谓词
        Long limit; // 保存常量界值
        if (left == value) { // 比较左侧是目标值
            limit = asI32(right); // 读取右侧常量
        } else if (right == value) { // 比较右侧是目标值
            limit = asI32(left); // 读取左侧常量
            predicate = swap(predicate); // 交换比较方向
        } else { // 比较未涉及目标值
            return base; // 不施加约束
        } // 结束方向判断
        if (limit == null) return base; // 另一侧非常量退出
        if (!truth) predicate = flip(predicate); // 取假边时反转谓词
        long lo = base.lo(); // 当前下界
        long hi = base.hi(); // 当前上界
        switch (predicate) { // 按谓词收紧区间
            case EQ -> { // 相等约束
                lo = Math.max(lo, limit); // 提升下界
                hi = Math.min(hi, limit); // 降低上界
            } // 结束相等约束
            case SLT -> hi = Math.min(hi, limit - 1); // 小于约束
            case SLE -> hi = Math.min(hi, limit); // 小于等于约束
            case SGT -> lo = Math.max(lo, limit + 1); // 大于约束
            case SGE -> lo = Math.max(lo, limit); // 大于等于约束
            case NE -> { // 不等无法单区间表示
                return base; // 保持原区间
            } // 结束不等约束
        } // 结束谓词处理
        if (lo > hi) return base; // 冲突时保守处理
        return new Interval(lo, hi); // 返回收紧区间
    } // 结束比较事实

    private static Instruction.Predicate swap(Instruction.Predicate predicate) { // 交换左右操作数
        return switch (predicate) { // 枚举对应交换
            case EQ -> Instruction.Predicate.EQ; // 相等不变
            case NE -> Instruction.Predicate.NE; // 不等不变
            case SLT -> Instruction.Predicate.SGT; // 小于变大于
            case SLE -> Instruction.Predicate.SGE; // 小等变大等
            case SGT -> Instruction.Predicate.SLT; // 大于变小于
            case SGE -> Instruction.Predicate.SLE; // 大等变小等
        }; // 结束谓词交换
    } // 结束操作数交换

    private static Instruction.Predicate flip(Instruction.Predicate predicate) { // 反转比较真假
        return switch (predicate) { // 枚举对应反转
            case EQ -> Instruction.Predicate.NE; // 相等变不等
            case NE -> Instruction.Predicate.EQ; // 不等变相等
            case SLT -> Instruction.Predicate.SGE; // 小转变大等
            case SLE -> Instruction.Predicate.SGT; // 小等变大
            case SGT -> Instruction.Predicate.SLE; // 大转变小等
            case SGE -> Instruction.Predicate.SLT; // 大等变小
        }; // 结束谓词反转
    } // 结束谓词翻转

    private static Long asI32(Value value) { // 读取i32常量
        if (value instanceof ConstantInt constant && constant.type().equals(I32)) { // 检查i32常量
            return (long) constant.value(); // 返回常量值
        } // 结束常量判断
        if (value instanceof ZeroInitializer zero && zero.type().equals(I32)) { // 检查i32零值
            return 0L; // 返回零
        } // 结束零值判断
        return null; // 非常量返回空
    } // 结束i32读取

    private static boolean isZeroI32(Value value) { // 判断i32零值
        Long bits = asI32(value); // 读取常量值
        return bits != null && bits == 0; // 比较是否为零
    } // 结束零值判断
} // 结束区间分析
