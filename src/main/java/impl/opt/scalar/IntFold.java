package impl.opt.scalar; // 标量优化包

import impl.ir.ConstantInt; // 整型常量
import impl.ir.IRType; // IR类型
import impl.ir.Instruction; // 指令定义
import impl.ir.Value; // 值基类
import impl.ir.ZeroInitializer; // 零初始化值

import static impl.ir.IRType.Scalar.I1; // 一位整数类型
import static impl.ir.IRType.Scalar.I32; // 三十二位整数类型
import static impl.ir.Instruction.Opcode.ADD; // 加法操作码
import static impl.ir.Instruction.Opcode.AND;
import static impl.ir.Instruction.Opcode.ASHR; // 算术右移操作码
import static impl.ir.Instruction.Opcode.MUL; // 乘法操作码
import static impl.ir.Instruction.Opcode.SDIV; // 有符号除法操作码
import static impl.ir.Instruction.Opcode.SREM; // 有符号取模操作码
import static impl.ir.Instruction.Opcode.SUB; // 减法操作码

public final class IntFold { // 纯整数常量求值
    private IntFold() {} // 禁止实例化

    public static Integer asI32(Value value) { // 读取i32常量值
        if (value instanceof ConstantInt constant && constant.type().equals(I32)) { // 检查i32常量
            return constant.value(); // 返回常量值
        } // 结束常量判断
        if (value instanceof ZeroInitializer zero && zero.type().equals(I32)) { // 检查i32零值
            return 0; // 返回零值
        } // 结束零值判断
        return null; // 非常量返回空
    } // 结束i32读取

    public static Integer asI1(Value value) { // 读取i1常量值
        if (value instanceof ConstantInt constant && constant.type().equals(I1)) { // 检查i1常量
            return constant.value() == 0 ? 0 : 1; // 规范化布尔值
        } // 结束常量判断
        if (value instanceof ZeroInitializer zero && zero.type().equals(I1)) { // 检查i1零值
            return 0; // 返回假
        } // 结束零值判断
        return null; // 非常量返回空
    } // 结束i1读取

    public static boolean isZeroI32(Value value) { // 判断i32零值
        Integer bits = asI32(value); // 读取常量位
        return bits != null && bits == 0; // 比较零值
    } // 结束零值判断

    public static boolean isOneI32(Value value) { // 判断i32一值
        Integer bits = asI32(value); // 读取常量位
        return bits != null && bits == 1; // 比较一值
    } // 结束一值判断

    public static boolean isIntConstant(Value value) { // 判断整型常量
        return asI32(value) != null || asI1(value) != null; // 任一整数常量
    } // 结束常量判断

    public static boolean sameConstant(Value left, Value right) { // 比较常量等价
        if (!left.type().equals(right.type())) return false; // 类型不同
        if (left instanceof ConstantInt a && right instanceof ConstantInt b) { // 两个整型常量
            return a.value() == b.value(); // 比较位模式
        } // 结束常量比较
        if (left instanceof ZeroInitializer && right instanceof ZeroInitializer) { // 两个零初始化
            return true; // 类型相同即等价
        } // 结束零值比较
        if (left instanceof ZeroInitializer && right instanceof ConstantInt b) { // 零初始化与常量
            return b.value() == 0; // 仅零等价
        } // 结束左零比较
        if (left instanceof ConstantInt a && right instanceof ZeroInitializer) { // 常量与零初始化
            return a.value() == 0; // 仅零等价
        } // 结束右零比较
        return false; // 其余不相等
    } // 结束常量等价

    public static ConstantInt evaluateBinary(Instruction.Opcode opcode, Value left, Value right) { // 求值二元运算
        if (opcode != ADD && opcode != SUB && opcode != MUL && opcode != SDIV // 检查操作码
                && opcode != SREM && opcode != AND && opcode != ASHR) { // 仅支持整数算术
            return null; // 不支持返回空
        } // 结束操作码判断
        Integer a = asI32(left); // 读取左操作数
        Integer b = asI32(right); // 读取右操作数
        if (a == null || b == null) return null; // 非双常量退出
        if (opcode == ADD) return ConstantInt.i32(a + b); // 低三十二位加法
        if (opcode == SUB) return ConstantInt.i32(a - b); // 低三十二位减法
        if (opcode == MUL) return ConstantInt.i32(a * b); // 低三十二位乘法
        if (opcode == AND) return ConstantInt.i32(a & b);
        if (opcode == ASHR) { // 处理算术右移
            if (b < 0 || b > 31) return null; // 移位量越界
            return ConstantInt.i32(a >> b); // 按位算术右移
        } // 结束移位处理
        if (b == 0) return null; // 排除除零
        if (a == Integer.MIN_VALUE && b == -1) return null; // 排除溢出组合
        if (opcode == SDIV) return ConstantInt.i32(a / b); // 计算有符号商
        return ConstantInt.i32(a % b); // 计算有符号余数
    } // 结束二元求值

    public static ConstantInt evaluateCompare(Instruction.Predicate predicate, Value left, Value right) { // 求值比较
        Integer a = asI32(left); // 读取左操作数
        Integer b = asI32(right); // 读取右操作数
        if (a == null || b == null) return null; // 非双常量退出
        int order = Integer.compare(a, b); // 比较有符号大小
        boolean result = switch (predicate) { // 按谓词判断
            case EQ -> order == 0; // 相等判断
            case NE -> order != 0; // 不等判断
            case SLT -> order < 0; // 小于判断
            case SLE -> order <= 0; // 小于等于判断
            case SGT -> order > 0; // 大于判断
            case SGE -> order >= 0; // 大于等于判断
        }; // 结束谓词判断
        return ConstantInt.i1(result); // 返回布尔常量
    } // 结束比较求值

    public static ConstantInt evaluateZExt(Value condition) { // 求值零扩展
        Integer bit = asI1(condition); // 读取布尔常量
        if (bit == null) return null; // 非布尔常量退出
        return ConstantInt.i32(bit == 0 ? 0 : 1); // 扩展为零或一
    } // 结束零扩展求值

    public static Instruction.Predicate flip(Instruction.Predicate predicate) { // 反转比较谓词
        return switch (predicate) { // 枚举对应反转
            case EQ -> Instruction.Predicate.NE; // 相等变不等
            case NE -> Instruction.Predicate.EQ; // 不等变相等
            case SLT -> Instruction.Predicate.SGE; // 小转变大等
            case SLE -> Instruction.Predicate.SGT; // 小等变大
            case SGT -> Instruction.Predicate.SLE; // 大转变小等
            case SGE -> Instruction.Predicate.SLT; // 大等变小
        }; // 结束谓词反转
    } // 结束谓词翻转

    public static boolean isFoldedOpcode(Instruction.Opcode opcode) { // 判断可折叠操作
        return opcode == ADD || opcode == SUB || opcode == MUL // 判断基础算术
                || opcode == SDIV || opcode == SREM || opcode == AND || opcode == ASHR; // 整数算术白名单
    } // 结束折叠判断
} // 结束求值工具
