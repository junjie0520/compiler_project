package impl.probe.a; // A组探针包

import impl.ir.BasicBlock; // 基本块定义
import impl.ir.ConstantInt; // 整型常量
import impl.ir.Function; // 函数定义
import impl.ir.GlobalVariable; // 全局变量
import impl.ir.IRBuilder; // IR构造器
import impl.ir.IRModule; // IR模块
import impl.ir.IRType; // IR类型
import impl.ir.Instruction; // 指令定义
import impl.ir.PhiInst; // φ指令
import impl.ir.Value; // 值基类
import impl.opt.scalar.GVN; // 全局值编号
import impl.opt.scalar.InstCombine; // 局部化简
import impl.opt.scalar.SCCP; // 条件常量传播

import java.util.List; // 列表接口

import static impl.ir.IRType.Scalar.I32; // 三十二位整型
import static impl.ir.IRType.Scalar.PTR; // 指针类型

public final class ScalarTest { // 标量优化测试
    private ScalarTest() {} // 禁止实例化

    public static void main(String[] args) { // 测试入口
        testSccpConstantBranch(); // 常量分支传播
        testSccpSamePhi(); // 同值φ合并
        testSccpDifferentPhi(); // 异值φ保留
        testSccpLoop(); // 循环φ上升
        testSccpShortCircuit(); // 短路不可达块
        testInstCombinePositive(); // 局部化简正例
        testInstCombineNegative(); // 局部化简反例
        testGvnCommonExpression(); // 公共表达式消除
        testGvnSiblingDiamond(); // 兄弟块不共享
        testGvnGepKeys(); // GEP键区分
        System.out.println("[PASS] scalar optimizations"); // 输出通过标记
    } // 结束测试入口

    private static void testSccpConstantBranch() { // 测试SCCP常量分支
        IRModule module = new IRModule(); // 新建模块
        Function write = module.addFunction("write", I32, List.of(I32)); // 声明输出函数
        Function function = module.addFunction("f", I32, List.of(I32)); // 被测函数
        BasicBlock entry = function.addBlock("entry"); // 入口块
        BasicBlock yes = function.addBlock("yes"); // 真分支块
        BasicBlock no = function.addBlock("no"); // 假分支块
        BasicBlock join = function.addBlock("join"); // 汇合块
        IRBuilder builder = new IRBuilder(function); // 创建构造器
        builder.positionAtEnd(entry); // 定位入口块
        Value n = function.parameters().get(0); // 读取参数
        Value product = builder.createBinary(Instruction.Opcode.MUL, // 常量乘法
                ConstantInt.i32(3), ConstantInt.i32(10)); // 三乘十
        Value compare = builder.createICmp(Instruction.Predicate.SGT, // 比较结果
                product, ConstantInt.i32(20)); // 是否大于二十
        Value cast = builder.createZExt(compare); // 转整数
        Value condition = builder.createICmp(Instruction.Predicate.NE, // 转回条件
                cast, ConstantInt.i32(0)); // 是否非零
        Instruction.Branch branch = builder.createCondBr(condition, yes, no); // 条件跳转
        builder.positionAtEnd(yes); // 定位真分支
        builder.createBr(join); // 跳向汇合
        builder.positionAtEnd(no); // 定位假分支
        builder.createBr(join); // 跳向汇合
        builder.positionAtEnd(join); // 定位汇合块
        PhiInst phi = builder.createPhi(I32); // 创建φ节点
        phi.addIncoming(no, n); // 假边输入参数
        phi.addIncoming(yes, ConstantInt.i32(30)); // 真边输入三十
        Instruction sum = builder.createBinary(Instruction.Opcode.ADD, // 加二
                phi, ConstantInt.i32(2)); // 计算新值
        Instruction.Call call = builder.createCall(write, List.of(sum)); // 调用输出
        builder.createRet(ConstantInt.i32(0)); // 返回零
        boolean changed = new SCCP().run(module); // 运行常量传播
        check(changed, "sccp reports rewrite"); // 应报告改写
        check(call.operand(0) instanceof ConstantInt value && value.value() == 32, // 输出实参为32
                "write receives constant 32"); // 检查传播结果
        check(phi.parent() == null && sum.parent() == null, "phi and add erased"); // 检查指令删除
        check(branch.parent() == entry && branch.targets().equals(List.of(yes, no)), // 分支仍保留
                "branch structure preserved"); // 检查控制流保留
        check(entry.terminator() == branch && branch.operand(0) instanceof ConstantInt, // 条件已常量
                "branch condition rewritten"); // 检查条件替换
        check(!new SCCP().run(module), "sccp idempotent"); // 再次运行无变化
    } // 结束常量分支测试

    private static void testSccpSamePhi() { // 测试SCCP同值φ
        IRModule module = new IRModule(); // 新建模块
        Function function = module.addFunction("f", I32, List.of(I32)); // 被测函数
        BasicBlock entry = function.addBlock("entry"); // 入口块
        BasicBlock yes = function.addBlock("yes"); // 真分支块
        BasicBlock no = function.addBlock("no"); // 假分支块
        BasicBlock join = function.addBlock("join"); // 汇合块
        IRBuilder builder = new IRBuilder(function); // 创建构造器
        builder.positionAtEnd(entry); // 定位入口块
        Value n = function.parameters().get(0); // 读取参数
        Value condition = builder.createICmp(Instruction.Predicate.NE, // 条件非零
                n, ConstantInt.i32(0)); // 与零比较
        builder.createCondBr(condition, yes, no); // 条件跳转
        builder.positionAtEnd(yes); // 定位真分支
        builder.createBr(join); // 跳向汇合
        builder.positionAtEnd(no); // 定位假分支
        builder.createBr(join); // 跳向汇合
        builder.positionAtEnd(join); // 定位汇合块
        PhiInst phi = builder.createPhi(I32); // 创建φ节点
        phi.addIncoming(yes, ConstantInt.i32(7)); // 真边输入七
        phi.addIncoming(no, ConstantInt.i32(7)); // 假边输入七
        Instruction add = builder.createBinary(Instruction.Opcode.ADD, // 加一
                phi, ConstantInt.i32(1)); // 计算八
        builder.createRet(add); // 返回结果
        boolean changed = new SCCP().run(module); // 运行常量传播
        check(changed, "same phi rewritten"); // 应发生改写
        check(join.terminator().operand(0) instanceof ConstantInt value // 返回常量
                && value.value() == 8, "ret receives constant 8"); // 检查常量传播
        check(phi.parent() == null && add.parent() == null, "phi and add erased"); // 检查删除
        check(!new SCCP().run(module), "same phi idempotent"); // 幂等检查
    } // 结束同值φ测试

    private static void testSccpDifferentPhi() { // 测试SCCP异值φ
        IRModule module = new IRModule(); // 新建模块
        Function function = module.addFunction("f", I32, List.of(I32)); // 被测函数
        BasicBlock entry = function.addBlock("entry"); // 入口块
        BasicBlock yes = function.addBlock("yes"); // 真分支块
        BasicBlock no = function.addBlock("no"); // 假分支块
        BasicBlock join = function.addBlock("join"); // 汇合块
        IRBuilder builder = new IRBuilder(function); // 创建构造器
        builder.positionAtEnd(entry); // 定位入口块
        Value n = function.parameters().get(0); // 读取参数
        Value condition = builder.createICmp(Instruction.Predicate.NE, // 条件非零
                n, ConstantInt.i32(0)); // 与零比较
        builder.createCondBr(condition, yes, no); // 条件跳转
        builder.positionAtEnd(yes); // 定位真分支
        builder.createBr(join); // 跳向汇合
        builder.positionAtEnd(no); // 定位假分支
        builder.createBr(join); // 跳向汇合
        builder.positionAtEnd(join); // 定位汇合块
        PhiInst phi = builder.createPhi(I32); // 创建φ节点
        phi.addIncoming(yes, ConstantInt.i32(7)); // 真边输入七
        phi.addIncoming(no, ConstantInt.i32(8)); // 假边输入八
        Instruction add = builder.createBinary(Instruction.Opcode.ADD, // 加一
                phi, ConstantInt.i32(1)); // 依赖φ
        builder.createRet(add); // 返回结果
        boolean changed = new SCCP().run(module); // 运行常量传播
        check(!changed, "different phi unchanged"); // 不应改写
        check(phi.parent() == join && add.parent() == join, "phi stays live"); // 检查保留
        check(join.terminator().operand(0) == add, "ret still uses add"); // 检查使用关系
    } // 结束异值φ测试

    private static void testSccpLoop() { // 测试SCCP循环φ
        IRModule module = new IRModule(); // 新建模块
        Function function = module.addFunction("f", I32, List.of()); // 被测函数
        BasicBlock entry = function.addBlock("entry"); // 入口块
        BasicBlock header = function.addBlock("header"); // 循环头
        BasicBlock body = function.addBlock("body"); // 循环体
        BasicBlock exit = function.addBlock("exit"); // 出口块
        IRBuilder builder = new IRBuilder(function); // 创建构造器
        builder.positionAtEnd(entry); // 定位入口块
        builder.createBr(header); // 跳向循环头
        builder.positionAtEnd(header); // 定位循环头
        PhiInst index = builder.createPhi(I32); // 循环φ
        Value condition = builder.createICmp(Instruction.Predicate.SLT, // 小于三
                index, ConstantInt.i32(3)); // 比较索引
        builder.createCondBr(condition, body, exit); // 条件跳转
        builder.positionAtEnd(body); // 定位循环体
        Instruction next = builder.createBinary(Instruction.Opcode.ADD, // 索引加一
                index, ConstantInt.i32(1)); // 更新索引
        builder.createBr(header); // 回到循环头
        index.addIncoming(entry, ConstantInt.i32(0)); // 初始值零
        index.addIncoming(body, next); // 回边值
        builder.positionAtEnd(exit); // 定位出口块
        builder.createRet(index); // 返回索引
        boolean changed = new SCCP().run(module); // 运行常量传播
        check(!changed, "loop values stay dynamic"); // 循环变量不能常量化
        check(index.parent() == header && next.parent() == body, "loop preserved"); // 检查保留
        check(exit.terminator().operand(0) == index, "exit uses phi"); // 检查出口使用
        check(header.instructions().get(0) == index, "phi remains first"); // 检查结构合法
    } // 结束循环测试

    private static void testSccpShortCircuit() { // 测试SCCP短路分支
        IRModule module = new IRModule(); // 新建模块
        Function write = module.addFunction("write", I32, List.of(I32)); // 声明输出函数
        Function function = module.addFunction("f", I32, List.of()); // 被测函数
        BasicBlock entry = function.addBlock("entry"); // 入口块
        BasicBlock rhs = function.addBlock("rhs"); // 右侧块
        BasicBlock exit = function.addBlock("exit"); // 出口块
        IRBuilder builder = new IRBuilder(function); // 创建构造器
        builder.positionAtEnd(entry); // 定位入口块
        Value condition = builder.createICmp(Instruction.Predicate.EQ, // 恒假比较
                ConstantInt.i32(0), ConstantInt.i32(1)); // 零等于一
        Instruction.Branch branch = builder.createCondBr(condition, rhs, exit); // 条件跳转
        builder.positionAtEnd(rhs); // 定位右侧块
        Instruction.Call call = builder.createCall(write, List.of(ConstantInt.i32(9))); // 输出九
        builder.createBr(exit); // 跳向出口
        builder.positionAtEnd(exit); // 定位出口块
        builder.createRet(ConstantInt.i32(0)); // 返回零
        boolean changed = new SCCP().run(module); // 运行常量传播
        check(changed, "constant condition rewritten"); // 应改写条件
        check(branch.parent() == entry && branch.targets().equals(List.of(rhs, exit)), // 块仍保留
                "unreachable block preserved"); // 不删除不可达块
        check(call.parent() == rhs && rhs.terminator() != null, "rhs call preserved"); // 右侧调用保留
        check(!new SCCP().run(module), "short circuit idempotent"); // 幂等检查
    } // 结束短路测试

    private static void testInstCombinePositive() { // 测试InstCombine正例
        IRModule module = new IRModule(); // 新建模块
        Function write = module.addFunction("write", I32, List.of(I32)); // 声明输出函数
        Function wrapper = module.addFunction("wrapper", I32, List.of(I32)); // 布尔包装函数
        BasicBlock entry = wrapper.addBlock("entry"); // 入口块
        BasicBlock yes = wrapper.addBlock("yes"); // 真分支
        BasicBlock no = wrapper.addBlock("no"); // 假分支
        IRBuilder builder = new IRBuilder(wrapper); // 创建构造器
        builder.positionAtEnd(entry); // 定位入口块
        Value x = wrapper.parameters().get(0); // 读取参数
        Instruction.Compare inner = builder.createICmp(Instruction.Predicate.SLT, // 内部比较
                x, ConstantInt.i32(0)); // 是否小于零
        Instruction cast = builder.createZExt(inner); // 布尔转整数
        Instruction.Compare outer = builder.createICmp(Instruction.Predicate.NE, // 外层比较
                cast, ConstantInt.i32(0)); // 是否非零
        Instruction.Branch branch = builder.createCondBr(outer, yes, no); // 条件跳转
        builder.positionAtEnd(yes); // 定位真分支
        Instruction.Call call = builder.createCall(write, List.of(cast)); // 保留整数使用
        builder.createRet(ConstantInt.i32(0)); // 返回零
        builder.positionAtEnd(no); // 定位假分支
        builder.createRet(ConstantInt.i32(1)); // 返回一
        Function addZero = binaryFunction(module, "addZero", Instruction.Opcode.ADD, // 创建加零函数
                true, 0, false, 0); // 参数加零
        Function subZero = binaryFunction(module, "subZero", Instruction.Opcode.SUB, // 创建减零函数
                true, 0, false, 0); // 参数减零
        Function subSelf = binaryFunction(module, "subSelf", Instruction.Opcode.SUB, // 创建自减函数
                true, 0, true, 0); // 参数减自身
        Function mulOne = binaryFunction(module, "mulOne", Instruction.Opcode.MUL, // 创建乘一函数
                true, 0, false, 1); // 参数乘一
        Function mulZero = binaryFunction(module, "mulZero", Instruction.Opcode.MUL, // 创建乘零函数
                true, 0, false, 0); // 参数乘零
        Function canonical = binaryFunction(module, "canonical", Instruction.Opcode.ADD, // 创建交换函数
                false, 5, true, 0); // 常量在左
        Instruction canonicalAdd = firstBody(canonical, Instruction.Opcode.ADD); // 获取加法
        Function reassociate = binaryFunction(module, "reassociate", Instruction.Opcode.ADD, // 创建重构函数
                true, 0, false, 4); // 参数加四
        BasicBlock reBlock = reassociate.blocks().get(0); // 读取块
        Instruction first = firstBody(reassociate, Instruction.Opcode.ADD); // 取得内层
        IRBuilder reBuilder = new IRBuilder(reassociate); // 创建构造器
        reBuilder.positionBefore(reBlock.terminator()); // 定位返回前
        Instruction outerAdd = reBuilder.createBinary(Instruction.Opcode.ADD, // 外层加法
                first, ConstantInt.i32(5)); // 再加五
        Instruction.Call keep = reBuilder.createCall(write, List.of(first)); // 保留内层使用
        reBlock.terminator().setOperand(0, outerAdd); // 返回外层结果
        Function constFold = binaryFunction(module, "constFold", Instruction.Opcode.ADD, // 创建折叠函数
                false, 2, false, 3); // 双常量加法
        Function shiftFold = binaryFunction(module, "shiftFold", Instruction.Opcode.ASHR, // 创建移位函数
                false, -13, false, 1); // 负十三右移一
        boolean changed = new InstCombine().run(module); // 运行局部化简
        check(changed, "instcombine reports rewrite"); // 应发生改写
        check(branch.operand(0) == inner, "wrapper collapses to inner compare"); // 包装消去
        check(outer.parent() == null, "outer compare erased"); // 外层删除
        check(cast.parent() != null && call.operand(0) == cast, "zext use preserved"); // 保留扩展
        check(addZero.blocks().get(0).terminator().operand(0) == addZero.parameters().get(0), // 加零得x
                "add zero simplified"); // 检查加法恒等
        check(subZero.blocks().get(0).terminator().operand(0) == subZero.parameters().get(0), // 减零得x
                "sub zero simplified"); // 检查减法恒等
        check(zeroConstant(subSelf), "sub self yields zero"); // 自减得零
        check(mulOne.blocks().get(0).terminator().operand(0) == mulOne.parameters().get(0), // 乘一得x
                "mul one simplified"); // 检查乘法恒等
        check(zeroConstant(mulZero), "mul zero yields zero"); // 乘零得零
        check(canonicalAdd.operand(0) == canonical.parameters().get(0) // 参数在左
                && canonicalAdd.operand(1) instanceof ConstantInt, "constant moved right"); // 常量在右
        Value retValue = reBlock.terminator().operand(0); // 读取返回值
        check(first.parent() == reBlock && keep.operand(0) == first, "inner add preserved"); // 内层保留
        check(retValue instanceof Instruction value && value.opcode() == Instruction.Opcode.ADD, // 新加法
                "reassociated add created"); // 检查新指令
        Instruction combined = (Instruction) retValue; // 转换为指令
        check(combined.operand(0) == reassociate.parameters().get(0) // 变量在左
                && combined.operand(1) instanceof ConstantInt nine && nine.value() == 9, // 常量为九
                "constants combined to nine"); // 检查常量合并
        check(constFold.blocks().get(0).terminator().operand(0) instanceof ConstantInt five // 返回常量五
                && five.value() == 5, "constant add folded"); // 检查常量折叠
        check(shiftFold.blocks().get(0).terminator().operand(0) instanceof ConstantInt negative // 返回负七
                && negative.value() == -7, "constant ashr folded"); // 检查移位折叠
        check(!new InstCombine().run(module), "instcombine idempotent"); // 幂等检查
    } // 结束局部化简正例

    private static void testInstCombineNegative() { // 测试InstCombine反例
        IRModule module = new IRModule(); // 新建模块
        Function function = module.addFunction("eqWrap", I32, List.of(I32)); // 被测函数
        BasicBlock entry = function.addBlock("entry"); // 入口块
        BasicBlock yes = function.addBlock("yes"); // 真分支
        BasicBlock no = function.addBlock("no"); // 假分支
        IRBuilder builder = new IRBuilder(function); // 创建构造器
        builder.positionAtEnd(entry); // 定位入口块
        Value x = function.parameters().get(0); // 读取参数
        Instruction.Compare inner = builder.createICmp(Instruction.Predicate.SLT, // 内部比较
                x, ConstantInt.i32(0)); // 小于零
        Instruction cast = builder.createZExt(inner); // 扩展布尔
        Instruction.Compare outer = builder.createICmp(Instruction.Predicate.EQ, // 相等外壳
                cast, ConstantInt.i32(0)); // 比较零
        builder.createCondBr(outer, yes, no); // 条件跳转
        builder.positionAtEnd(yes); // 定位真分支
        builder.createRet(ConstantInt.i32(1)); // 返回一
        builder.positionAtEnd(no); // 定位假分支
        builder.createRet(ConstantInt.i32(0)); // 返回零
        boolean changed = new InstCombine().run(module); // 运行局部化简
        check(!changed, "eq wrapper unchanged"); // 相等外壳不处理
        check(outer.parent() == entry && cast.parent() == entry, "eq wrapper preserved"); // 保留指令
        check(entry.terminator().operand(0) == outer, "branch still uses outer"); // 使用未变
    } // 结束局部化简反例

    private static void testGvnCommonExpression() { // 测试GVN公共表达式
        IRModule module = new IRModule(); // 新建模块
        Function function = module.addFunction("common", I32, List.of(I32)); // 被测函数
        BasicBlock entry = function.addBlock("entry"); // 入口块
        IRBuilder builder = new IRBuilder(function); // 创建构造器
        builder.positionAtEnd(entry); // 定位入口块
        Value x = function.parameters().get(0); // 读取参数
        Instruction left = builder.createBinary(Instruction.Opcode.MUL, // 左乘法
                x, ConstantInt.i32(3)); // x乘三
        Instruction right = builder.createBinary(Instruction.Opcode.MUL, // 右乘法
                ConstantInt.i32(3), x); // 三乘x
        Value sum = builder.createBinary(Instruction.Opcode.ADD, left, right); // 合并结果
        builder.createRet(sum); // 返回和
        boolean changed = new GVN().run(module); // 运行值编号
        check(changed, "gvn reports rewrite"); // 应发生改写
        check(right.parent() == null, "duplicate multiply erased"); // 重复乘法删除
        check(count(function, Instruction.Opcode.MUL) == 1, "single multiply remains"); // 只剩一个
        check(entry.terminator().operand(0) == sum && sum instanceof Instruction s // 返回使用和
                && s.operand(1) == left, "sum reuses left multiply"); // 检查操作数复用
        check(!new GVN().run(module), "gvn idempotent"); // 幂等检查
    } // 结束公共表达式测试

    private static void testGvnSiblingDiamond() { // 测试GVN兄弟块反例
        IRModule module = new IRModule(); // 新建模块
        Function function = module.addFunction("diamond", I32, List.of(I32)); // 被测函数
        BasicBlock entry = function.addBlock("entry"); // 入口块
        BasicBlock leftBlock = function.addBlock("left"); // 左分支块
        BasicBlock rightBlock = function.addBlock("right"); // 右分支块
        BasicBlock join = function.addBlock("join"); // 汇合块
        IRBuilder builder = new IRBuilder(function); // 创建构造器
        builder.positionAtEnd(entry); // 定位入口块
        Value x = function.parameters().get(0); // 读取参数
        Value condition = builder.createICmp(Instruction.Predicate.NE, // 判断非零
                x, ConstantInt.i32(0)); // 与零比较
        builder.createCondBr(condition, leftBlock, rightBlock); // 条件跳转
        builder.positionAtEnd(leftBlock); // 定位左分支
        Instruction left = builder.createBinary(Instruction.Opcode.MUL, // 左乘法
                x, ConstantInt.i32(3)); // x乘三
        builder.createBr(join); // 跳向汇合
        builder.positionAtEnd(rightBlock); // 定位右分支
        Instruction right = builder.createBinary(Instruction.Opcode.MUL, // 右乘法
                ConstantInt.i32(3), x); // 三乘x
        builder.createBr(join); // 跳向汇合
        builder.positionAtEnd(join); // 定位汇合块
        PhiInst phi = builder.createPhi(I32); // 创建φ节点
        phi.addIncoming(leftBlock, left); // 左输入
        phi.addIncoming(rightBlock, right); // 右输入
        builder.createRet(phi); // 返回φ值
        boolean changed = new GVN().run(module); // 运行值编号
        check(!changed, "siblings not merged"); // 兄弟块不合并
        check(left.parent() == leftBlock && right.parent() == rightBlock, // 两个乘法都保留
                "both sibling multiplies stay"); // 检查保留
        check(count(function, Instruction.Opcode.MUL) == 2, "two multiplies remain"); // 检查数量
    } // 结束兄弟块测试

    private static void testGvnGepKeys() { // 测试GVN地址键
        IRModule module = new IRModule(); // 新建模块
        IRType.Array array = new IRType.Array(4, I32); // 定义数组类型
        GlobalVariable global = module.addGlobal("data", array); // 定义全局数组
        Function same = module.addFunction("same", I32, List.of(I32)); // 相同地址函数
        BasicBlock sameEntry = same.addBlock("entry"); // 入口块
        IRBuilder builder = new IRBuilder(same); // 创建构造器
        builder.positionAtEnd(sameEntry); // 定位入口块
        Value index = same.parameters().get(0); // 读取下标
        Instruction.Gep first = builder.createGep(array, global, // 首次地址
                List.of(ConstantInt.i32(0), index)); // 索引相同
        Instruction.Gep second = builder.createGep(array, global, // 重复地址
                List.of(ConstantInt.i32(0), index)); // 索引相同
        Value load1 = builder.createLoad(I32, first); // 首次加载
        Value load2 = builder.createLoad(I32, second); // 再次加载
        Value sum = builder.createBinary(Instruction.Opcode.ADD, load1, load2); // 相加
        builder.createRet(sum); // 返回和
        boolean changed = new GVN().run(module); // 运行值编号
        check(changed, "same gep merged"); // 应合并地址
        check(second.parent() == null, "duplicate gep erased"); // 重复GEP删除
        check(count(same, Instruction.Opcode.GEP) == 1, "single gep remains"); // 只剩一个GEP
        check(count(same, Instruction.Opcode.LOAD) == 2, "loads not merged"); // 加载不合并
        Function different = module.addFunction("different", I32, List.of(I32)); // 不同地址函数
        BasicBlock diffEntry = different.addBlock("entry"); // 入口块
        IRBuilder diffBuilder = new IRBuilder(different); // 创建构造器
        diffBuilder.positionAtEnd(diffEntry); // 定位入口块
        Value diffIndex = different.parameters().get(0); // 读取下标
        Instruction.Gep third = diffBuilder.createGep(array, global, // 第一个地址
                List.of(ConstantInt.i32(0), diffIndex)); // 索引零
        Instruction.Gep fourth = diffBuilder.createGep(array, global, // 第二个地址
                List.of(ConstantInt.i32(1), diffIndex)); // 索引一
        Value diffSum = diffBuilder.createBinary(Instruction.Opcode.ADD, // 加载后相加
                diffBuilder.createLoad(I32, third), // 首次加载
                diffBuilder.createLoad(I32, fourth)); // 再次加载
        diffBuilder.createRet(diffSum); // 返回和
        check(!new GVN().run(module), "different gep unchanged"); // 不同下标不合并
        check(third.parent() == diffEntry && fourth.parent() == diffEntry, // 两个GEP都保留
                "different gep preserved"); // 检查保留
        check(count(different, Instruction.Opcode.GEP) == 2, "two geps remain"); // 检查数量
    } // 结束地址键测试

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
        Value result = builder.createBinary(opcode, left, right); // 创建二元指令
        builder.createRet(result); // 返回结果
        return function; // 返回函数
    } // 结束二元函数创建

    private static Instruction firstBody(Function function, Instruction.Opcode opcode) { // 查找首条指令
        return function.blocks().get(0).instructions().stream() // 遍历入口指令
                .filter(instruction -> instruction.opcode() == opcode) // 匹配操作码
                .findFirst().orElseThrow(); // 返回首条匹配
    } // 结束指令查找

    private static boolean zeroConstant(Function function) { // 判断返回是否为零
        Value value = function.blocks().get(0).terminator().operand(0); // 读取返回值
        return value instanceof ConstantInt constant && constant.value() == 0; // 检查零常量
    } // 结束零常量判断

    private static int count(Function function, Instruction.Opcode opcode) { // 统计指令数量
        int total = 0; // 初始化计数
        for (BasicBlock block : function.blocks()) { // 遍历块
            for (Instruction instruction : block.instructions()) { // 遍历指令
                if (instruction.opcode() == opcode) total++; // 命中则累加
            } // 结束指令遍历
        } // 结束块遍历
        return total; // 返回计数
    } // 结束指令统计

    private static void check(boolean condition, String message) { // 断言条件成立
        if (!condition) throw new AssertionError(message); // 失败抛错
    } // 结束断言
} // 结束标量测试
