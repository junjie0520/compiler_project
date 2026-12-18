package impl.opt.arith; // 算术优化包

public final class DivisionPlan { // 除数分类与乘数方案
    public enum Kind { ZERO, ONE, NEG_ONE, INT_MIN, POWER_OF_TWO, OTHER } // 除数种类

    private final int divisor; // 原始除数
    private final Kind kind; // 分类结果
    private final long magnitude; // 除数绝对值
    private final int shift; // 二次幂移位量
    private final long multiplier; // 倒数乘数

    private DivisionPlan(int divisor) { // 构造除数方案
        this.divisor = divisor; // 保存原始除数
        if (divisor == 0) { // 除数为零
            this.kind = Kind.ZERO; // 标记零除数
            this.magnitude = 0; // 无绝对值
            this.shift = -1; // 无移位量
            this.multiplier = 0; // 无乘数
        } else { // 非零除数
            long mag = divisor == Integer.MIN_VALUE ? 1L << 31 : Math.abs((long) divisor); // 计算绝对值
            this.magnitude = mag; // 保存绝对值
            if (divisor == 1) { // 除数是一
                this.kind = Kind.ONE; // 标记正一
            } else if (divisor == -1) { // 除数是负一
                this.kind = Kind.NEG_ONE; // 标记负一
            } else if (divisor == Integer.MIN_VALUE) { // 最小负数
                this.kind = Kind.INT_MIN; // 标记最小负数
            } else if ((mag & (mag - 1)) == 0) { // 二的幂
                this.kind = Kind.POWER_OF_TWO; // 标记二次幂
            } else { // 其他常量
                this.kind = Kind.OTHER; // 标记其他常量
            } // 结束分类判断
            this.shift = this.kind == Kind.POWER_OF_TWO // 仅二次幂计算移位
                    ? Long.numberOfTrailingZeros(mag) : -1; // 保存移位量
            this.multiplier = this.kind == Kind.OTHER // 仅其他常量计算乘数
                    ? (1L << 32) / mag : 0; // 保存倒数乘数
        } // 结束非零分支
    } // 结束构造方法

    public static DivisionPlan forDivisor(int divisor) { // 创建除数方案
        return new DivisionPlan(divisor); // 返回新方案
    } // 结束方案创建

    public int divisor() { // 读取原始除数
        return divisor; // 返回除数
    } // 结束除数读取

    public Kind kind() { // 读取分类结果
        return kind; // 返回种类
    } // 结束分类读取

    public long magnitude() { // 读取绝对值
        return magnitude; // 返回绝对值
    } // 结束绝对值读取

    public int shift() { // 读取移位量
        return shift; // 返回移位量
    } // 结束移位读取

    public long multiplier() { // 读取倒数乘数
        return multiplier; // 返回乘数
    } // 结束乘数读取

    /** Shift for the signed, rounded-up reciprocal of a non-power-of-two divisor. */
    public int signedShift() {
        if (kind != Kind.OTHER) throw new IllegalStateException("expected a non-power-of-two divisor");
        int limit = 31 + Long.SIZE - Long.numberOfLeadingZeros(magnitude);
        for (int shift = 32; shift < limit; shift++) {
            long scale = 1L << shift;
            long error = ((scale + magnitude - 1) / magnitude) * magnitude - scale;
            // Even at |x| = 2^31, rounding up must add less than one unit of the division remainder.
            if (error < (1L << (shift - 31))) return shift;
        }
        return limit;
    }

    public long signedMultiplier() {
        long scale = 1L << signedShift();
        return (scale + magnitude - 1) / magnitude;
    }

    public boolean isPowerOfTwo() { // 判断是否二次幂
        return kind == Kind.POWER_OF_TWO; // 比较分类结果
    } // 结束二次幂判断

    public int divide(int value) { // 计算参考商
        return multiplyDivide(value, divisor); // 复用静态除法
    } // 结束参考商计算

    public int remainder(int value) { // 计算参考余数
        return multiplyRemainder(value, divisor); // 复用静态取模
    } // 结束参考余数计算

    public static int multiplyDivide(int value, int divisor) { // 乘法倒数参考除法
        if (divisor == 0) throw new ArithmeticException("divide by zero"); // 拒绝零除
        if (value == Integer.MIN_VALUE && divisor == -1) { // 检查溢出组合
            throw new ArithmeticException("overflow"); // 拒绝溢出除法
        } // 结束溢出检查
        long u = Math.abs((long) value); // 扩宽取绝对值
        long d = divisor == Integer.MIN_VALUE // 处理最小负数
                ? 1L << 31 : Math.abs((long) divisor); // 除数绝对值
        if (d == 1) return divisor > 0 ? value : -value; // 绝对值一直接求商
        long m = (1L << 32) / d; // 计算倒数乘数
        long q0 = (u * m) >> 32; // 取得高位初商
        long t = u - q0 * d; // 计算余差
        long qAbs = q0 + (t >= d ? 1 : 0); // 最多修正一次
        boolean negative = (value < 0) != (divisor < 0); // 判断商符号
        long q = negative ? -qAbs : qAbs; // 恢复商符号
        return (int) q; // 返回低三十二位
    } // 结束参考除法

    public static int multiplyRemainder(int value, int divisor) { // 乘法倒数参考取模
        int q = multiplyDivide(value, divisor); // 取得参考商
        return (int) ((long) value - (long) q * divisor); // 按定义求余
    } // 结束参考取模
} // 结束除数方案
