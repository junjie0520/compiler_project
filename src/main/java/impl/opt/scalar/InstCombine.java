package impl.opt.scalar; // 标量优化包

import impl.ir.BasicBlock; // 基本块定义
import impl.ir.ConstantInt; // 整型常量
import impl.ir.Function; // 函数定义
import impl.ir.IRBuilder; // IR构造器
import impl.ir.IRModule; // IR模块
import impl.ir.Instruction; // 指令定义
import impl.ir.Value; // 值基类

import java.util.List; // 列表接口

import static impl.ir.IRType.Scalar.I1; // 一位整型
import static impl.ir.IRType.Scalar.I32; // 三十二位整型

public final class InstCombine { // 局部整数指令化简
    public boolean run(IRModule module) { // 遍历模块函数
        boolean changed = false; // 记录总体变化
        for (Function function : module.functions()) { // 遍历全部函数
            if (function.isDeclaration()) continue; // 跳过函数声明
            changed |= runFunction(function); // 化简单个函数
        } // 结束函数遍历
        return changed; // 返回改写结果
    } // 结束入口方法

    private boolean runFunction(Function function) { // 迭代化简单函数
        boolean changed = false; // 记录函数变化
        boolean round; // 本轮是否改写
        do { // 反复扫描至稳定
            round = false; // 重置本轮标记
            for (BasicBlock block : List.copyOf(function.blocks())) { // 遍历块快照
                for (Instruction instruction : List.copyOf(block.instructions())) { // 遍历指令快照
                    if (instruction.parent() == null) continue; // 跳过已删除指令
                    round |= simplify(instruction); // 尝试局部规则
                } // 结束指令遍历
            } // 结束块遍历
            changed |= round; // 累计总变化
        } while (round); // 直到不存在改写
        return changed; // 返回函数变化
    } // 结束单函数化简

    private static boolean simplify(Instruction instruction) { // 化简单条指令
        ConstantInt folded = foldConstant(instruction); // 尝试常量折叠
        if (folded != null) return substitute(instruction, folded); // 替换为常量
        if (simplifyAlgebraic(instruction)) return true; // 尝试代数恒等
        if (simplifyBoolean(instruction)) return true; // 尝试布尔模式
        if (canonicalize(instruction)) return true; // 规范交换顺序
        return reassociate(instruction); // 尝试常量合并
    } // 结束单指令化简

    private static ConstantInt foldConstant(Instruction instruction) { // 求值常量表达式
        return switch (instruction.opcode()) { // 按操作码分派
            case ADD, SUB, MUL, SDIV, SREM, AND, ASHR -> instruction.type().equals(I32) // 仅处理i32算术
                    ? IntFold.evaluateBinary(instruction.opcode(), instruction.operand(0), instruction.operand(1)) // 安全求值
                    : null; // 其他类型跳过
            case ICMP -> IntFold.evaluateCompare(((Instruction.Compare) instruction).predicate(), // 求值比较
                    instruction.operand(0), instruction.operand(1)); // 双常量比较
            case ZEXT -> IntFold.evaluateZExt(instruction.operand(0)); // 扩展布尔常量
            default -> null; // 其余不折叠
        }; // 结束折叠分派
    } // 结束常量折叠

    private static boolean simplifyAlgebraic(Instruction instruction) { // 化简代数恒等式
        Instruction.Opcode opcode = instruction.opcode(); // 读取操作码
        if (opcode != Instruction.Opcode.ADD && opcode != Instruction.Opcode.SUB // 仅三类算术
                && opcode != Instruction.Opcode.MUL) return false; // 其余跳过
        if (!instruction.type().equals(I32)) return false; // 仅处理i32结果
        if (instruction.operandCount() != 2) return false; // 必须有双操作数
        Value left = instruction.operand(0); // 读取左操作数
        Value right = instruction.operand(1); // 读取右操作数
        return switch (opcode) { // 按操作码匹配
            case ADD -> { // 处理加法恒等
                if (IntFold.isZeroI32(left)) yield substitute(instruction, right); // 零加x得x
                if (IntFold.isZeroI32(right)) yield substitute(instruction, left); // x加零得x
                yield false; // 无匹配
            } // 结束加法处理
            case SUB -> { // 处理减法恒等
                if (IntFold.isZeroI32(right)) yield substitute(instruction, left); // x减零得x
                if (left == right) yield substitute(instruction, ConstantInt.i32(0)); // x减x得零
                yield false; // 无匹配
            } // 结束减法处理
            case MUL -> { // 处理乘法恒等
                if (IntFold.isOneI32(left)) yield substitute(instruction, right); // 一乘x得x
                if (IntFold.isOneI32(right)) yield substitute(instruction, left); // x乘一得x
                if (IntFold.isZeroI32(left) || IntFold.isZeroI32(right)) { // 任一为零
                    yield substitute(instruction, ConstantInt.i32(0)); // 结果恒为零
                } // 结束零因子判断
                yield false; // 无匹配
            } // 结束乘法处理
            default -> false; // 其他操作不处理
        }; // 结束代数匹配
    } // 结束代数化简

    private static boolean simplifyBoolean(Instruction instruction) { // 化简比较布尔模式
        if (!(instruction instanceof Instruction.Compare compare)) return false; // 仅处理比较
        if (compare.operand(0) == compare.operand(1)) { // 同值比较
            boolean truth = switch (compare.predicate()) { // 判断恒真谓词
                case EQ, SLE, SGE -> true; // 恒真谓词
                default -> false; // 恒假谓词
            }; // 结束恒值判断
            return substitute(compare, ConstantInt.i1(truth)); // 替换为布尔常量
        } // 结束同值比较
        if (compare.predicate() != Instruction.Predicate.NE) return false; // 仅处理不等外壳
        Value left = compare.operand(0); // 读取左操作数
        Value right = compare.operand(1); // 读取右操作数
        Value cast = isZextBool(left) ? left : isZextBool(right) ? right : null; // 查找布尔扩展
        if (cast == null) return false; // 未找到扩展
        Value other = cast == left ? right : left; // 读取另一侧操作数
        if (!IntFold.isZeroI32(other)) return false; // 另一侧必须为零
        Value inner = ((Instruction) cast).operand(0); // 读取内部条件
        if (!(inner instanceof Instruction.Compare)) return false; // 内部必须是比较
        return substitute(compare, inner); // 复用到内部比较
    } // 结束布尔化简

    private static boolean isZextBool(Value value) { // 判断布尔零扩展
        if (!(value instanceof Instruction instruction)) return false; // 必须是指令
        if (instruction.opcode() != Instruction.Opcode.ZEXT) return false; // 必须是零扩展
        if (instruction.operandCount() != 1) return false; // 检查操作数个数
        return instruction.operand(0).type().equals(I1) && instruction.type().equals(I32); // 类型匹配
    } // 结束扩展判断

    private static boolean canonicalize(Instruction instruction) { // 规范化可交换操作
        if (instruction.opcode() != Instruction.Opcode.ADD // 检查左操作码
                && instruction.opcode() != Instruction.Opcode.MUL) return false; // 仅加减乘
        if (!instruction.type().equals(I32)) return false; // 仅处理i32
        Value left = instruction.operand(0); // 读取左操作数
        Value right = instruction.operand(1); // 读取右操作数
        if (!IntFold.isIntConstant(left) || IntFold.isIntConstant(right)) return false; // 仅左常量右变量
        instruction.setOperand(0, right); // 交换左操作数
        instruction.setOperand(1, left); // 交换右操作数
        return true; // 报告已规范化
    } // 结束规范化

    private static boolean reassociate(Instruction instruction) { // 合并连续常量加法
        if (instruction.opcode() != Instruction.Opcode.ADD) return false; // 仅处理加法
        if (!instruction.type().equals(I32)) return false; // 仅处理i32
        Instruction inner = null; // 保存内层加法
        Value outerConstant = null; // 保存外层常量
        if (instruction.operand(0) instanceof Instruction candidate // 左操作数是加法
                && candidate.opcode() == Instruction.Opcode.ADD // 确认操作码
                && IntFold.isIntConstant(instruction.operand(1))) { // 右操作数是常量
            inner = candidate; // 记录内层加法
            outerConstant = instruction.operand(1); // 记录外层常量
        } else if (instruction.operand(1) instanceof Instruction candidate // 右操作数是加法
                && candidate.opcode() == Instruction.Opcode.ADD // 确认操作码
                && IntFold.isIntConstant(instruction.operand(0))) { // 左操作数是常量
            inner = candidate; // 记录内层加法
            outerConstant = instruction.operand(0); // 记录外层常量
        } // 结束内层查找
        if (inner == null || inner.parent() == null) return false; // 检查内层有效
        if (!inner.type().equals(I32)) return false; // 内层必须是i32
        Integer second = IntFold.asI32(outerConstant); // 读取外层常量
        if (second == null) return false; // 非i32常量退出
        Value innerLeft = inner.operand(0); // 读取内层左操作数
        Value innerRight = inner.operand(1); // 读取内层右操作数
        Value variable; // 保存变量操作数
        Integer first; // 保存内层常量
        if (IntFold.isIntConstant(innerLeft) && !IntFold.isIntConstant(innerRight)) { // 左常量右变量
            variable = innerRight; // 记录变量
            first = IntFold.asI32(innerLeft); // 记录常量
        } else if (IntFold.isIntConstant(innerRight) && !IntFold.isIntConstant(innerLeft)) { // 右常量左变量
            variable = innerLeft; // 记录变量
            first = IntFold.asI32(innerRight); // 记录常量
        } else { // 内层不是变量加常量
            return false; // 保持原样
        } // 结束内层模式判断
        int sum = first + second; // 合并常量偏移
        Value replacement; // 保存替换结果
        if (sum == 0) { // 常量相互抵消
            replacement = variable; // 直接使用变量
        } else { // 需要生成新加法
            IRBuilder builder = new IRBuilder(instruction.parent().function()); // 创建构造器
            builder.positionBefore(instruction); // 插入到旧指令前
            replacement = builder.createBinary(Instruction.Opcode.ADD, variable, ConstantInt.i32(sum)); // 创建合并加法
        } // 结束新指令生成
        return substitute(instruction, replacement); // 替换并删除外层
    } // 结束常量合并

    private static boolean substitute(Instruction instruction, Value replacement) { // 替换并删除旧指令
        if (instruction.parent() == null || replacement == instruction) return false; // 跳过无效情况
        if (!instruction.type().equals(replacement.type())) return false; // 检查类型一致
        instruction.replaceAllUsesWith(replacement); // 重定向全部使用
        instruction.eraseFromParent(); // 删除旧指令
        return true; // 报告改写成功
    } // 结束替换
} // 结束局部化简
