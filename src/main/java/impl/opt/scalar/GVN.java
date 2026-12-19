package impl.opt.scalar; // 标量优化包

import impl.analysis.CFGraph; // 控制流图
import impl.analysis.DominatorTree; // 支配树
import impl.ir.BasicBlock; // 基本块定义
import impl.ir.ConstantInt; // 整型常量
import impl.ir.WideConstantInt;
import impl.ir.Function; // 函数定义
import impl.ir.IRModule; // IR模块
import impl.ir.IRType; // IR类型
import impl.ir.Instruction; // 指令定义
import impl.ir.Value; // 值基类
import impl.ir.ZeroInitializer; // 零初始化值

import java.util.ArrayDeque; // 双端队列
import java.util.ArrayList; // 动态数组
import java.util.Collections; // 集合工具
import java.util.Deque; // 双端队列接口
import java.util.HashMap; // 哈希映射
import java.util.IdentityHashMap; // 身份映射
import java.util.List; // 列表接口
import java.util.Map; // 映射接口

public final class GVN { // 基于支配树的全局值编号
    public boolean run(IRModule module) { // 遍历模块函数
        boolean changed = false; // 记录总体变化
        for (Function function : module.functions()) { // 遍历全部函数
            if (function.isDeclaration()) continue; // 跳过函数声明
            changed |= runFunction(function); // 编号单个函数
        } // 结束函数遍历
        return changed; // 返回改写结果
    } // 结束入口方法

    private boolean runFunction(Function function) { // 处理单个函数
        CFGraph cfg = new CFGraph(function); // 重建控制流图
        DominatorTree tree = new DominatorTree(cfg); // 构建支配树
        Session session = new Session(); // 创建遍历会话
        session.visit(function, tree); // 沿支配树编号
        return session.changed; // 返回是否消重
    } // 结束单函数处理

    private record ConstantKey(IRType type, long value) {} // 常量编号键

    private record ExprKey(Instruction.Opcode opcode, IRType type, // 表达式键
                           Object extra, List<Integer> operands) {} // 附加信息与操作数编号

    private static final class Frame { // 支配树遍历帧
        final BasicBlock block; // 当前基本块
        final List<BasicBlock> children; // 支配树子块
        final int mark; // 撤销栈起点
        int nextChild; // 下一个待访问子块

        Frame(BasicBlock block, List<BasicBlock> children, int mark) { // 构造遍历帧
            this.block = block; // 保存当前块
            this.children = children; // 保存子块列表
            this.mark = mark; // 保存撤销位置
        } // 结束构造方法
    } // 结束遍历帧

    private static final class Session { // 单次支配树遍历
        private final Map<ExprKey, Instruction> table = new HashMap<>(); // 可见表达式表
        private final List<ExprKey> undo = new ArrayList<>(); // 撤销栈
        private final Map<Value, Integer> identities = new IdentityHashMap<>(); // 值身份编号
        private final Map<ConstantKey, Integer> constants = new HashMap<>(); // 常量编号表
        private int nextNumber = 1; // 下一个编号
        boolean changed; // 是否删除重复值

        void visit(Function function, DominatorTree tree) { // 遍历支配树
            Deque<Frame> stack = new ArrayDeque<>(); // 显式遍历栈
            push(function.entry(), tree, stack); // 从入口块开始
            while (!stack.isEmpty()) { // 逐块深度遍历
                Frame frame = stack.peek(); // 查看栈顶帧
                if (frame.nextChild < frame.children.size()) { // 还有子块
                    BasicBlock child = frame.children.get(frame.nextChild++); // 取出下一个子块
                    push(child, tree, stack); // 进入子块作用域
                } else { // 子块遍历完成
                    stack.pop(); // 弹出当前帧
                    undoTo(frame.mark); // 撤销本块登记
                } // 结束子块判断
            } // 结束遍历循环
        } // 结束支配树遍历

        private void push(BasicBlock block, DominatorTree tree, Deque<Frame> stack) { // 进入基本块
            int mark = undo.size(); // 记录撤销栈位置
            processBlock(block); // 处理块内指令
            stack.push(new Frame(block, tree.children(block), mark)); // 压入遍历帧
        } // 结束进入块

        private void undoTo(int mark) { // 恢复到指定栈深
            while (undo.size() > mark) { // 弹出本块登记
                ExprKey key = undo.remove(undo.size() - 1); // 移除最后登记
                table.remove(key); // 清除表达式可见性
            } // 结束撤销循环
        } // 结束作用域恢复

        private void processBlock(BasicBlock block) { // 处理基本块指令
            for (Instruction instruction : List.copyOf(block.instructions())) { // 遍历指令快照
                if (instruction.parent() == null) continue; // 跳过已删指令
                ExprKey key = expressionKey(instruction); // 计算表达式键
                if (key == null) continue; // 非候选指令跳过
                Instruction existing = table.get(key); // 查询可见定义
                if (existing != null) { // 命中已有定义
                    if (existing != instruction && existing.parent() != null // 确认定义有效
                            && existing.type().equals(instruction.type())) { // 类型必须一致
                        instruction.replaceAllUsesWith(existing); // 复用已有定义
                        instruction.eraseFromParent(); // 删除重复定义
                        changed = true; // 标记发生消重
                    } // 结束可复用判断
                } else { // 首次遇到该表达式
                    table.put(key, instruction); // 登记可见定义
                    undo.add(key); // 记录撤销项
                } // 结束命中判断
            } // 结束指令遍历
        } // 结束块处理

        private ExprKey expressionKey(Instruction instruction) { // 构造表达式键
            Instruction.Opcode opcode = instruction.opcode(); // 读取操作码
            Object extra = null; // 保存附加信息
            List<Integer> operands = new ArrayList<>(); // 保存操作数编号
            switch (opcode) { // 按操作码分类
                case ADD, MUL, AND -> { // 可交换二元算术
                    if (instruction.operandCount() != 2) return null; // 检查操作数
                    operands.add(valueNumber(instruction.operand(0))); // 左操作数编号
                    operands.add(valueNumber(instruction.operand(1))); // 右操作数编号
                    Collections.sort(operands); // 抹平交换顺序
                } // 结束可交换算术
                case SUB, ASHR, SREM -> { // 有序二元算术
                    if (instruction.operandCount() != 2) return null; // 检查操作数
                    // 合并相同的常量取模下标，让嵌套循环的同址读写共享 GEP。
                    if (opcode == Instruction.Opcode.SREM && (!(instruction.operand(1) instanceof ConstantInt d)
                            || d.value() == 0 || d.value() == -1)) return null;
                    operands.add(valueNumber(instruction.operand(0)));
                    operands.add(valueNumber(instruction.operand(1)));
                }
                case ICMP -> { // 整数比较
                    if (instruction.operandCount() != 2) return null; // 检查操作数
                    Instruction.Compare compare = (Instruction.Compare) instruction; // 读取比较指令
                    extra = compare.predicate(); // 记录比较谓词
                    operands.add(valueNumber(compare.operand(0))); // 左操作数编号
                    operands.add(valueNumber(compare.operand(1))); // 右操作数编号
                    if (compare.predicate() == Instruction.Predicate.EQ // 相等可交换
                            || compare.predicate() == Instruction.Predicate.NE) { // 不等可交换
                        Collections.sort(operands); // 抹平交换顺序
                    } // 结束比较排序
                } // 结束比较
                case ZEXT, SEXT, TRUNC -> { // 整数转换
                    if (instruction.operandCount() != 1) return null; // 检查操作数
                    operands.add(valueNumber(instruction.operand(0))); // 记录条件编号
                } // 结束零扩展
                case GEP -> { // 地址计算
                    if (instruction.operandCount() < 2) return null; // 检查操作数
                    Instruction.Gep gep = (Instruction.Gep) instruction; // 读取GEP指令
                    extra = gep.sourceType(); // 记录源类型
                    for (int i = 0; i < gep.operandCount(); i++) { // 遍历全部操作数
                        operands.add(valueNumber(gep.operand(i))); // 保留顺序编号
                    } // 结束GEP操作数
                } // 结束GEP
                default -> { // 其余不做值编号
                    return null; // 排除访存与控制流
                } // 结束默认分支
            } // 结束操作码分派
            return new ExprKey(opcode, instruction.type(), extra, List.copyOf(operands)); // 生成表达式键
        } // 结束键构造

        private int valueNumber(Value value) { // 获取值编号
            if (value instanceof ConstantInt constant) { // 整型常量
                return constantNumber(constant.type(), constant.value()); // 按类型与值编号
            } // 结束常量判断
            if (value instanceof WideConstantInt constant) {
                return constantNumber(constant.type(), constant.value());
            }
            if (value instanceof ZeroInitializer zero) { // 零初始化常量
                return constantNumber(zero.type(), 0); // 与零常量同号
            } // 结束零值判断
            Integer existing = identities.get(value); // 查询身份编号
            if (existing != null) return existing; // 已编号直接返回
            int number = nextNumber++; // 分配新编号
            identities.put(value, number); // 记录身份编号
            return number; // 返回新编号
        } // 结束值编号

        private int constantNumber(IRType type, long value) { // 获取常量编号
            ConstantKey key = new ConstantKey(type, value); // 构造常量键
            Integer existing = constants.get(key); // 查询已有编号
            if (existing != null) return existing; // 已编号直接返回
            int number = nextNumber++; // 分配新编号
            constants.put(key, number); // 记录常量编号
            return number; // 返回新编号
        } // 结束常量编号
    } // 结束遍历会话
} // 结束全局值编号
