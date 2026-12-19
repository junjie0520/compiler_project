# V6 重构版答辩阅读指南

## 沿一段代码读完整条路径

```c
int sum(int a[256], int n) {
    int i = 0;
    int s = 7;
    while (i < n) {
        s = s + a[i];
        i = i + 1;
    }
    return s;
}
```

以合法输入 `n = 63` 为例，目标是算出初值 7 加上数组前 63 项的和。可以按下面的顺序讲解。

1. [Pipeline.runLoop](src/main/java/impl/opt/Pipeline.java) 先规范化循环，再把循环不变量外提。调用内联、常量传播和控制流简化已经在前面执行，能让更多循环呈现出可识别的形状。
2. [CountedLoop.analyze](src/main/java/impl/opt/loop/CountedLoop.java) 识别从零开始、步长为一、按有符号小于比较的计数循环。循环头的两个 Phi 分别记录 i 和 s。每个 State 保存 Phi、初值和回边值。分析还确认上界可用、循环体可以按顺序复制、循环外使用的值能够恢复。
3. [LoopUnroll.optimizeLoop](src/main/java/impl/opt/loop/LoopUnroll.java) 依次尝试归约、向量化、标量展开。第一项成功就停止。这里需要读取数组，不能用周期公式直接算出总和，所以继续尝试 SIMD。
4. [LoopVectorize.analyze](src/main/java/impl/opt/loop/LoopVectorize.java) 确认读取的是连续的 a[i]，累加器只沿加法链传回循环头。循环只读数组，无需生成读写别名判断。
5. `schedule` 对这个动态长度的短循环体选择每轮 32 个元素。每条向量包含 4 个 i32，`emitPacks` 依次生成 8 组。向量累加器从零开始，`horizontalSum` 通过两轮洗牌和相加合并四路，最后加一次初值 7。
6. `emitTail` 从下标 32 继续，`scalarGroups` 每组处理 4 个元素，执行 7 组后下标为 60。原标量循环处理下标 60、61、62。总共处理 32 + 28 + 3 = 63 项。

| n | 向量部分 | 四次展开部分 | 最后逐项处理 | 要点 |
|---:|---:|---:|---:|---|
| 0 或负数 | 0 | 0 | 0 | 不访问数组，直接返回初值 |
| 31 | 0 | 28 | 3 | 复用标量展开 |
| 32 | 32 | 0 | 0 | 直接回原循环头退出 |
| 63 | 32 | 28 | 3 | 三条路径都执行 |
| 64 | 64 | 0 | 0 | 主循环执行两轮 |

这里的 32 和 4 是这个例子的选择。已知上界为 48 的只读求和会选择 16，正好执行三轮，省去成组标量尾循环。

## 哪些检查保证正确性

| 追问 | 回答要点 | 对应代码 |
|---|---|---|
| 为什么只接受连续下标？ | 向量载入读取连续四个元素。`a[i*2]` 需要不同的访存方式。 | `contiguousAccess` |
| 为什么前缀和不能这样优化？ | `s += a[i]` 后若每轮都写出 s，外部能观察到每个中间结果。四路累加只保证最终和。 | `additiveChain` |
| 参数指向同一数组安全吗？ | 当前已证明各地址都是固定基址加 i。同址时读写只涉及同一元素，按原指令顺序执行即可。若写基址比读基址多一个元素，本轮写入可能改变下一轮读取，必须走标量路径。每个来源都要单独通过检查。 | `analyze`、`guard` |
| 用位与向下取整的依据是什么？ | 步长是 2 的幂，非负上界清掉低位即可。先判断长度，再比较向下取整的上界，避免使用可能溢出的 i + step 作为入口条件。 | `emit`、`scalarGroups` |
| 为什么允许改变求和次序？ | 这里的 LLVM i32 加法没有 nsw、nuw 标志，按 32 位回绕。分组后总和相同。不能直接把这个理由用于浮点数或可见的中间结果。 | `IRPrinter.emitBinaryInt` |
| 为什么保留除数检查？ | 提前求值可能引入除零或 INT_MIN 除以 -1。归约和向量化共用安全常量除数判断。 | `CountedLoop.safeDivisor` |
| 为什么检查支配关系？ | 移动或复制指令后，所有到达使用点的路径都必须先定义其操作数。改写 CFG 后需要重建循环信息与支配树。 | `availableForClone`、`unrollFunction` |

## 三类判断如何区分

- **语义条件**决定能否执行变换。证明不了就跳过该优化或生成运行时回退。数组别名、循环依赖和除数安全都属于这一类。
- **成本判断**决定是否值得变换。展开预算、向量步长和尾循环展开倍数不参与证明程序等价。
- **内部不变量**记录前面已经证明的事实。例如四条指令中移除唯一的计数器更新后，还剩三条。这里可以使用 Java 断言，即使关闭断言也有前置检查保证。

[Instruction](src/main/java/impl/ir/Instruction.java) 和 [Value](src/main/java/impl/ir/Value.java) 采用先检查、后修改的方式。若第二个操作数来自另一函数，构造失败时第一个操作数不应残留 Use。批量替换时同理，所有使用点通过校验后才统一更新。

## 现场演示

在项目根目录执行。先使用现有数组用例演示 LLVM 验证，再保留其他优化，仅关闭向量化进行对照。

```sh
make build
java -cp 'target/project.jar:libs/*' Main --emit-ir local-baseline/bench/c/array_alias/program.spl > /tmp/array.ll
opt-19 -passes=verify -disable-output /tmp/array.ll
```

要观察上面的求和函数，可用专项测试生成包含 sum 和 dot 的 SPL，再比较向量化开关。

```sh
PYTHONPATH=local-baseline python3 -B -c 'import simd_probe as s; print(s.spl())' > /tmp/defense.spl
java -cp 'target/project.jar:libs/*' Main --emit-ir /tmp/defense.spl > /tmp/vector.ll
java -Dspl.disableVector=true -cp 'target/project.jar:libs/*' Main --emit-ir /tmp/defense.spl > /tmp/scalar.ll
sed -n '/define i32 @sum(/,/^}/p' /tmp/vector.ll
```

专项测试中的 sum 初值为 0。讲解时可将其改成 7，观察合并四路结果后再加初值的指令。

## 回归验证

```sh
python3 -B src/test/compare_codegen.py /tmp/p6-compare-new-build
python3 -B src/test/vectorize.py
python3 -B src/test/reductions.py
```

对比脚本需要一个尚未创建的输出目录，默认使用 target/project-day4-v6.jar 与 target/project.jar。它检查 LLVM IR、链接后的 .text 和已提供输入的程序输出。函数级测试另外检查整数边界、重叠数组、前缀和、取模与递推。
