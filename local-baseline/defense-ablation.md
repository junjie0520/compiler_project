# 答辩前的优化删减评估

[项目说明](../project6.pdf) 第 4.4 节明确会结合实际提交代码提问。建议优先移出未启用的实现、仅测试使用的参考算法和重复判断，再按下表选择是否减少优化能力。

## 实验口径

- 基线为 project-day4-v6-refactor.jar。只在临时目录对源码副本增设开关。含内联器去重的对照版在 60 个模块上的 IR 均与原 JAR 一致。
- 29 个性能程序含当前 16 项、历史综合测试 8 项和 5 项。另有 4 个回归程序、转置矩阵和 26 个专项探针。首轮 56 个模块，补测及组合实验 60 个。原有 149 组输入核对标准输出，探针用基线输出进行一致性检查。
- 单项实验和组合实验分别计时。clang-19 -O0，opt-19 只做 verify，固定逻辑 CPU 0。用进程 CPU 时钟包围 main0，交错随机运行，各预热 2 次，取 17 轮中位数，queens 取 9 轮。仅对代码段有变化的版本计时。相同 .text 按 1.000 计。
- 表中数字为删减版耗时除以基线耗时。大于 1 表示变慢。几何平均按程序等权。短程序有噪声，表中最大值是观察值，无法保证隐藏测试上界。

## 建议顺序

1. 移出 LoopStrengthReduce.java 和 DivisionPlan 的参考除法。前者没有注册进 Pipeline，后者的 divide、remainder、multiplyDivide、multiplyRemainder 供测试使用。测试辅助实现可放到 src/test，保留真正生成 IR 所需的 signedShift、signedMultiplier 和 magnitude。
2. 删除 Inliner.run 中未被 InlinePlan.build 读取的副作用分析参数与构造，保留其他使用者。在 InlinePlan.evaluate 中只用 isRecursive 判断递归。CallGraph 的 recursive 集合和 recursiveComponents 映射由同一个分支同时填充。
3. 默认建议 B。若希望完全避免讲解范围分析，可以考虑 D，但小于 1.5 的余量较小。所有方案保留常数除法、向量化和展开主路径。

## 组合实测

- A 去掉 RangeAnalysis 的支配分支区间收窄和小叶函数末尾余数特判。保留循环计数器分析使用的 branchCompare。
- B 在 A 上去掉成对余数递推。i % d 继续通过普通展开和算术下探计算。
- C 在 B 上去掉非二次幂常量除法的 profitableMagicBlock 成本判断。其余除数、类型、溢出检查仍保留。
- D 在 B 上放弃整个区间推断。区间一律返回 FULL，仍按可能为负的输入生成有符号除法。

|组合|29 项代码相同|29 项几何平均|29 项最大|60 项超过 1.2|60 项最大|
|---|---:|---:|---:|---:|---:|
|A|23|1.001|1.089|0|1.089|
|B|23|1.004|1.102|2|1.349|
|C|19|0.995|1.097|2|1.328|
|D|15|1.026|1.369|5|1.430|

### 组合中有代码变化的用例

|用例|A|B|C|D|
|---|---:|---:|---:|---:|
|bounded_rem|1.089|1.102|0.735|1.048|
|array_alias|1.000|1.000|1.000|1.358|
|calls|0.941|0.959|0.950|1.048|
|dead_chain|1.000|1.000|1.000|1.048|
|diamond|1.000|1.000|1.000|1.051|
|jump_chain|1.000|1.000|1.000|1.037|
|signed_arith|1.000|1.000|1.000|0.982|
|stride|1.000|1.000|1.000|1.031|
|unroll_tail|1.000|1.000|1.000|1.369|
|filters|1.018|1.009|1.010|0.998|
|graph_routes|1.000|1.000|0.965|1.000|
|numbers|1.000|1.000|1.000|0.949|
|records|1.000|1.000|1.028|1.000|
|sort_search|1.019|1.065|1.097|0.957|
|text_hash|1.000|1.000|1.023|1.000|
|heapsort|0.995|1.012|1.014|0.996|
|pattern_search|1.000|1.000|1.063|1.000|
|range_queries|0.979|0.983|1.007|0.987|
|syndivsub|1.000|1.277|1.279|1.376|
|synpowers|1.000|1.000|1.000|0.938|
|synmod1|1.000|1.000|1.000|1.031|
|synmods|1.000|1.000|1.000|1.052|
|syndep|1.000|1.000|1.000|1.196|
|dot|1.000|1.000|1.000|1.102|
|pair|1.000|1.349|1.328|1.430|
|branch|1.000|1.000|1.044|1.000|
|multi|1.000|1.000|1.000|1.303|
|globalacc|1.000|1.000|1.000|0.986|
|callacc|1.000|1.000|1.000|1.021|
|branchmod|0.997|0.987|0.977|0.970|

## 单项实验

单独关闭时，各列取相应范围内最慢的相对耗时。无变化表示这组机器码相同。Summary 表示跨调用清空访存记录，并在存在用户函数调用时停止全局提升。

|关闭项|29 项中变化数量|29 项最差|补充用例最差|
|---|---:|---|---|
|LoopMemory|0|无变化|3.201 (row)|
|PointerInline|1|2.324 (array_alias)|0.993 (aggregates)|
|DivLICM|1|1.567 (bounded_rem)|1.321 (licm)|
|IfConversion|4|64.865 (diamond)|1.251 (multi)|
|Periodic|5|45.203 (diamond)|23.033 (memsum)|
|Recurrence|1|32.712 (sample)|30.209 (synchain)|
|Vector|7|2.664 (div_const)|1.874 (licm)|
|Range|14|1.383 (unroll_tail)|1.312 (syndep)|
|Facts|5|1.061 (bounded_rem)|0.980 (branchmod)|
|MagicHeuristic|5|1.067 (pattern_search)|1.218 (branch)|
|Leaf|1|0.918 (calls)|无变化|
|Pairs|0|无变化|1.392 (pair)|
|Adaptive|17|1.373 (pattern_search)|1.436 (pair)|
|FoldGep|6|1.391 (pattern_search)|1.048 (guard)|
|MultiInline|0|无变化|1.646 (multi)|
|MemSum|1|1.447 (bounded_rem)|22.375 (memsum)|
|Tail|1|1.002 (calls)|深递归崩溃|
|DSE|4|1.145 (array_alias)|1.061 (memsum)|
|LICM|10|1.583 (bounded_rem)|2.456 (matrix_T)|
|Global|1|1.025 (records)|13.714 (globalacc)|
|Inline|4|2.168 (array_alias)|1.480 (multi)|
|Arith|28|2.106 (unroll_tail)|2.943 (row)|
|Summary|1|0.935 (records)|11.250 (callacc)|

## 风险说明

- 移走功能时同步迁移或调整测试。LoopStrengthReduceTest、DivisionTest、RangeTest 和 PairedRemainderTest 各自直接依赖相应实现或 IR 形状。保留程序结果校验。
- 不要只移走限制优化合法性的判断。例如递推范围不明、部分重叠、可见中间和以及非支配定义都必须保守处理。
- 导致崩溃的 Tail 变体测试了 70 万次尾调用。只观察 calls 完整程序看不到这一风险。
- 原始数据见同目录 defense-ablation.zip。single、group、proposal 对应初筛、补测和组合。未记录条目表示该轮未选中或机器码相同，不能当作实测 1.000。
