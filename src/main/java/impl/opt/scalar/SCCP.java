package impl.opt.scalar; // 标量优化包

import impl.ir.BasicBlock; // 基本块定义
import impl.ir.ConstantInt; // 整型常量
import impl.ir.Function; // 函数定义
import impl.ir.IRModule; // IR模块
import impl.ir.Instruction; // 指令定义
import impl.ir.PhiInst; // φ指令
import impl.ir.Use; // 使用边
import impl.ir.Value; // 值基类
import impl.ir.ZeroInitializer; // 零初始化值

import java.util.ArrayDeque; // 双端队列
import java.util.Collections; // 集合工具
import java.util.Deque; // 双端队列接口
import java.util.HashSet; // 哈希集合
import java.util.IdentityHashMap; // 身份映射
import java.util.List; // 列表接口
import java.util.Map; // 映射接口
import java.util.Set; // 集合接口

import static impl.ir.IRType.Scalar.I1; // 一位整型
import static impl.ir.IRType.Scalar.I32; // 三十二位整型

public final class SCCP { // 稀疏条件常量传播
    public boolean run(IRModule module) { // 遍历模块函数
        boolean changed = false; // 记录是否改写
        for (Function function : module.functions()) { // 遍历全部函数
            if (function.isDeclaration()) continue; // 跳过函数声明
            changed |= runFunction(function); // 执行单函数传播
        } // 结束函数遍历
        return changed; // 返回改写结果
    } // 结束入口方法

    private boolean runFunction(Function function) { // 处理单个函数
        Solver solver = new Solver(function); // 创建求解器
        solver.solve(); // 迭代至不动点
        return solver.rewrite(); // 提交常量替换
    } // 结束单函数处理

    private enum Kind { UNKNOWN, CONST, OVER } // 格值种类

    private record State(Kind kind, ConstantInt constant) {} // 格值状态

    private record Edge(BasicBlock from, int slot) {} // 可执行分支边

    private static final State UNKNOWN = new State(Kind.UNKNOWN, null); // 未知状态

    private static final State OVER = new State(Kind.OVER, null); // 不可常量状态

    private static State ofConstant(ConstantInt constant) { // 构造常量状态
        return new State(Kind.CONST, constant); // 包装常量状态
    } // 结束常量状态构造

    private static final class Solver { // 单函数求解过程
        private final Function function; // 所属函数
        private final Map<Value, State> states = new IdentityHashMap<>(); // 值格值表
        private final Set<Edge> executableEdges = new HashSet<>(); // 可执行边集合
        private final Set<BasicBlock> reachable = new HashSet<>(); // 可达块集合
        private final Deque<Instruction> pending = new ArrayDeque<>(); // 待处理指令队列
        private final Set<Instruction> queued = Collections.newSetFromMap(new IdentityHashMap<>()); // 已入队标记

        Solver(Function function) { // 构造单函数求解器
            this.function = function; // 保存目标函数
            for (Function.Parameter parameter : function.parameters()) { // 遍历形式参数
                states.put(parameter, OVER); // 参数视为运行时值
            } // 结束参数初始化
        } // 结束构造方法

        void solve() { // 迭代传播格值
            scheduleBlock(function.entry()); // 从入口块开始
            while (true) { // 外层收敛循环
                while (!pending.isEmpty()) { // 处理指令队列
                    Instruction instruction = pending.removeFirst(); // 取出待处理指令
                    queued.remove(instruction); // 清除入队标记
                    if (instruction.parent() == null) continue; // 跳过已删除指令
                    if (!reachable.contains(instruction.parent())) continue; // 跳过不可达块
                    process(instruction); // 分析单条指令
                } // 结束指令队列
                boolean activated = false; // 本轮是否激活新边
                for (BasicBlock block : List.copyOf(reachable)) { // 扫描可达块快照
                    if (!(block.terminator() instanceof Instruction.Branch branch)) continue; // 仅处理分支块
                    if (branch.operandCount() != 1) continue; // 仅处理条件分支
                    if (stateOf(branch.operand(0)).kind() != Kind.UNKNOWN) continue; // 条件已知则跳过
                    activated |= activateEdge(block, 0); // 保守激活真边
                    activated |= activateEdge(block, 1); // 保守激活假边
                } // 结束可达块扫描
                if (!activated) break; // 没有新边则收敛
            } // 结束外层循环
        } // 结束求解过程

        private void scheduleBlock(BasicBlock block) { // 调度整个基本块
            reachable.add(block); // 标记块可达
            for (Instruction instruction : List.copyOf(block.instructions())) { // 遍历块内指令
                enqueue(instruction); // 将指令入队
            } // 结束指令遍历
        } // 结束块调度

        private void enqueue(Instruction instruction) { // 单条指令入队
            if (instruction == null || instruction.parent() == null) return; // 跳过无效指令
            if (queued.add(instruction)) pending.addLast(instruction); // 去重后入队
        } // 结束指令入队

        private void enqueuePhis(BasicBlock block) { // 重新调度块首φ
            for (Instruction instruction : block.instructions()) { // 遍历块首指令
                if (!(instruction instanceof PhiInst)) break; // 遇到非φ即停止
                enqueue(instruction); // 将φ指令入队
            } // 结束φ遍历
        } // 结束φ调度

        private boolean activateEdge(BasicBlock from, int slot) { // 激活一条分支边
            if (!(from.terminator() instanceof Instruction.Branch branch)) return false; // 仅分支有后继边
            List<BasicBlock> targets = branch.targets(); // 读取分支目标列表
            if (slot < 0 || slot >= targets.size()) return false; // 检查槽位范围
            Edge edge = new Edge(from, slot); // 构造边标识
            if (!executableEdges.add(edge)) return false; // 已激活则无新变化
            BasicBlock target = targets.get(slot); // 获取目标基本块
            if (reachable.add(target)) { // 目标首次可达
                for (Instruction instruction : List.copyOf(target.instructions())) { // 遍历新块指令
                    enqueue(instruction); // 调度块内全部指令
                } // 结束新块调度
            } else { // 目标此前已可达
                enqueuePhis(target); // 仅重算块首φ
            } // 结束目标调度
            return true; // 报告新激活边
        } // 结束边激活

        private State stateOf(Value value) { // 查询值的格值
            if (value instanceof ConstantInt constant) return ofConstant(constant); // 常量直接返回
            if (value instanceof ZeroInitializer zero) { // 处理零初始化
                if (zero.type().equals(I32)) return ofConstant(ConstantInt.i32(0)); // i32零值
                if (zero.type().equals(I1)) return ofConstant(ConstantInt.i1(false)); // i1零值
                return OVER; // 其他类型视为未知
            } // 结束零初始化处理
            return states.getOrDefault(value, UNKNOWN); // 查询已记录状态
        } // 结束格值查询

        private void put(Value value, State next) { // 更新格值并传播
            State old = stateOf(value); // 读取旧格值
            State joined = join(old, next); // 合并新状态
            if (sameState(old, joined)) return; // 无变化则退出
            states.put(value, joined); // 写入新格值
            for (Use use : List.copyOf(value.uses())) { // 遍历全部使用
                Instruction user = use.user(); // 读取使用者指令
                if (user.parent() != null && reachable.contains(user.parent())) { // 仅调度可达块
                    enqueue(user); // 重新调度使用者
                } // 结束可达判断
            } // 结束使用遍历
        } // 结束格值更新

        private static State join(State old, State next) { // 合并两个格值
            if (old.kind() == Kind.UNKNOWN) return next; // 未知为底元
            if (old.kind() == Kind.OVER || next.kind() == Kind.OVER) return OVER; // 顶元吸收
            if (next.kind() == Kind.UNKNOWN) return old; // 新未知保持旧值
            if (IntFold.sameConstant(old.constant(), next.constant())) return old; // 同常量保持
            return OVER; // 常量冲突升为顶元
        } // 结束格值合并

        private static boolean sameState(State left, State right) { // 比较状态等价
            if (left.kind() != right.kind()) return false; // 种类不同
            if (left.kind() != Kind.CONST) return true; // 非常量同种类即等价
            return IntFold.sameConstant(left.constant(), right.constant()); // 比较常量
        } // 结束状态比较

        private void process(Instruction instruction) { // 处理单条指令
            if (instruction instanceof Instruction.Branch branch) { // 处理分支终结
                processBranch(branch); // 依据条件激活边
                return; // 分支无返回值
            } // 结束分支处理
            if (instruction.opcode() == Instruction.Opcode.RET) return; // 返回无返回值
            State next; // 保存转移结果
            if (instruction instanceof PhiInst phi) { // 处理φ节点
                next = evaluatePhi(phi); // 仅合并可执行输入
            } else { // 处理普通指令
                next = evaluateInstruction(instruction); // 计算转移函数
            } // 结束普通指令分支
            put(instruction, next); // 合并并传播结果
        } // 结束指令处理

        private void processBranch(Instruction.Branch branch) { // 处理分支条件
            BasicBlock block = branch.parent(); // 读取分支所在块
            if (branch.operandCount() == 0) { // 无条件跳转
                activateEdge(block, 0); // 激活唯一目标边
                return; // 结束无条件分支
            } // 结束无条件处理
            State condition = stateOf(branch.operand(0)); // 查询条件格值
            if (condition.kind() == Kind.CONST) { // 条件已证明为常量
                int slot = condition.constant().value() != 0 ? 0 : 1; // 选择真或假边
                activateEdge(block, slot); // 只激活命中边
            } else if (condition.kind() == Kind.OVER) { // 条件为运行时值
                activateEdge(block, 0); // 激活真边
                activateEdge(block, 1); // 激活假边
            } // 未知条件等待后续
        } // 结束分支处理

        private State evaluatePhi(PhiInst phi) { // 计算φ格值
            State result = UNKNOWN; // 从底元开始
            BasicBlock target = phi.parent(); // 读取φ所在块
            for (int i = 0; i < phi.operandCount(); i++) { // 遍历全部输入
                BasicBlock predecessor = phi.incomingBlock(i); // 读取输入前驱
                if (!hasExecutableEdgeTo(predecessor, target)) continue; // 跳过不可执行边
                result = join(result, stateOf(phi.operand(i))); // 合并该输入格值
                if (result.kind() == Kind.OVER) break; // 已达顶元可提前停止
            } // 结束φ输入遍历
            return result; // 返回合并结果
        } // 结束φ求值

        private boolean hasExecutableEdgeTo(BasicBlock from, BasicBlock to) { // 判断边是否可执行
            if (!reachable.contains(from)) return false; // 前驱不可达则无边
            if (!(from.terminator() instanceof Instruction.Branch branch)) return false; // 非分支无后继
            List<BasicBlock> targets = branch.targets(); // 读取分支目标
            for (int slot = 0; slot < targets.size(); slot++) { // 遍历目标槽位
                if (targets.get(slot) == to && executableEdges.contains(new Edge(from, slot))) { // 命中可执行边
                    return true; // 报告存在可执行边
                } // 结束边命中判断
            } // 结束目标遍历
            return false; // 未找到可执行边
        } // 结束边查询

        private State evaluateInstruction(Instruction instruction) { // 计算普通指令格值
            Instruction.Opcode opcode = instruction.opcode(); // 读取操作码
            if (IntFold.isFoldedOpcode(opcode)) { // 处理整数算术
                if (!instruction.type().equals(I32)) return OVER; // 仅支持i32结果
                return evaluateBinary(instruction, opcode); // 求值二元算术
            } // 结束算术判断
            if (opcode == Instruction.Opcode.ICMP) { // 处理整数比较
                return evaluateCompare((Instruction.Compare) instruction); // 求值比较结果
            } // 结束比较判断
            if (opcode == Instruction.Opcode.ZEXT) { // 处理零扩展
                State input = stateOf(instruction.operand(0)); // 读取条件格值
                if (input.kind() == Kind.UNKNOWN) return UNKNOWN; // 条件未知等待
                if (input.kind() == Kind.OVER) return OVER; // 条件运行时值
                ConstantInt folded = IntFold.evaluateZExt(input.constant()); // 求值零扩展
                return folded == null ? OVER : ofConstant(folded); // 返回布尔扩展
            } // 结束零扩展判断
            return OVER; // 其他指令视为运行时值
        } // 结束普通指令求值

        private State evaluateBinary(Instruction instruction, Instruction.Opcode opcode) { // 求值二元指令
            State left = stateOf(instruction.operand(0)); // 读取左输入格值
            State right = stateOf(instruction.operand(1)); // 读取右输入格值
            if (left.kind() == Kind.OVER || right.kind() == Kind.OVER) return OVER; // 任一路运行时值
            if (left.kind() == Kind.UNKNOWN || right.kind() == Kind.UNKNOWN) return UNKNOWN; // 等待输入确定
            ConstantInt folded = IntFold.evaluateBinary(opcode, left.constant(), right.constant()); // 安全求值
            return folded == null ? OVER : ofConstant(folded); // 不安全保留为运行时
        } // 结束二元求值

        private State evaluateCompare(Instruction.Compare compare) { // 求值整数比较
            State left = stateOf(compare.operand(0)); // 读取左输入格值
            State right = stateOf(compare.operand(1)); // 读取右输入格值
            if (left.kind() == Kind.OVER || right.kind() == Kind.OVER) return OVER; // 任一路运行时值
            if (left.kind() == Kind.UNKNOWN || right.kind() == Kind.UNKNOWN) return UNKNOWN; // 等待输入确定
            ConstantInt folded = IntFold.evaluateCompare(compare.predicate(), left.constant(), right.constant()); // 求值比较
            return folded == null ? OVER : ofConstant(folded); // 返回布尔常量
        } // 结束比较求值

        boolean rewrite() { // 提交已验证常量
            boolean changed = false; // 记录实际改写
            for (BasicBlock block : List.copyOf(function.blocks())) { // 遍历块快照
                if (!reachable.contains(block)) continue; // 跳过不可达块
                for (Instruction instruction : List.copyOf(block.instructions())) { // 遍历指令快照
                    if (instruction.parent() == null) continue; // 跳过已删除指令
                    if (!rewritable(instruction.opcode())) continue; // 仅处理白名单
                    State state = stateOf(instruction); // 读取最终格值
                    if (state.kind() != Kind.CONST) continue; // 非常量不改写
                    ConstantInt constant = state.constant(); // 取得常量对象
                    if (!constant.type().equals(instruction.type())) continue; // 检查类型一致
                    instruction.replaceAllUsesWith(constant); // 重定向全部使用
                    instruction.eraseFromParent(); // 移除旧定义
                    changed = true; // 标记发生改写
                } // 结束指令遍历
            } // 结束块遍历
            return changed; // 返回改写结果
        } // 结束常量提交

        private static boolean rewritable(Instruction.Opcode opcode) { // 判断可替换操作
            return switch (opcode) { // 白名单枚举
                case ADD, SUB, MUL, SDIV, SREM, AND, ASHR, ICMP, ZEXT, PHI -> true; // 纯标量指令
                default -> false; // 其余保留
            }; // 结束白名单判断
        } // 结束可替换判断
    } // 结束求解器
} // 结束传播器
