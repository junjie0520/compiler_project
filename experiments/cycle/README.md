# V10 受限运行时周期探测

[CycleProbe.java](../../src/main/java/impl/opt/loop/CycleProbe.java) 已合入正式流水线，默认开启。传入 JVM 选项 `-Dspl.disableCycleProbe=true` 可单独关闭。原实验构建脚本保留为兼容入口。

在项目根目录运行以下命令。

```bash
make build
python3 -B experiments/cycle/check.py
python3 -B src/test/reductions.py
python3 -B src/test/vectorize.py
```

该优化只处理通过 CountedLoop 和 LoopReduction 合法性检查的无访存、无调用、无裸下标依赖的循环。需有一个取模状态 x，允许另有一个不影响 x 的加法累加器。原有闭式和模递推优先。

当 n ≥ 32768 时，最多用 n/16 次迭代探测。保存状态的时刻为 0、1、2、4、8 等。若第 j 步状态等于第 k 步快照，确定性的状态更新会重复，周期为 j−k。跳过剩余完整周期后，将状态传给原循环处理尾部。探测预算用尽时从当前迭代继续执行。短输入直接走原循环。

普通累加器的差值按 i32 回绕。模累加器要求初值处于规范范围、贡献为有界取模值且加法不溢出。遇到负贡献时立即从已经算出的状态恢复。通过检查后，按模数归一化周期差，用 i64 计算跨周期贡献。

未命中时会多做比较和快照更新，且实验路径优先于向量化及展开。分支密集循环和依赖下标的递推不适用。性能数据见 [V10 对比](../../local-baseline/v10-comparison.md)。
