# Project 6 M0 基线

原始编译器来自 Git 提交 `94fb30f`。使用该提交导出的源码在临时目录重新构建，未复用工作区的 `target/project.jar`。冻结的编译器 JAR、ANTLR JAR、Runtime 源码和完整提交号保存在 `artifacts/`。该目录被 Git 忽略，位于 `target/` 之外，因此 `make clean` 后仍可使用。

## 运行和比较

在项目根目录运行：

```bash
python3 -B local-baseline/run.py
```

以后构建候选版本并进行同场比较：

```bash
make build
python3 -B local-baseline/run.py --candidate target/project.jar --json /tmp/project6-candidate.json
```

脚本先根据手工推导的期望输出逐字节检查回归用例，再检查所有公开样例运行的标准输出。每份 SPL 生成的 IR 都经过 LLVM 19 验证，随后用 Clang 19 `-O0` 链接同一份 Runtime。CPU 时间为原生程序的用户态与系统态时间之和。默认绑定第一个可用的逻辑 CPU，每种版本预热一次，计时十次。两种版本交替执行，三种版本循环换序。可以通过 `--cpu` 和 `--rounds` 指定测量参数。

| 用例 | 输入数 | 覆盖场景 |
|---|---:|---|
| control | 3 | 分支汇合、嵌套循环、零次循环 |
| effects | 2 | 函数与递归、全局状态、短路副作用、变量遮蔽、有符号除法和取模 |
| aggregates | 2 | 结构体数组字段、多维数组、同址及异址数组实参 |
| 官方公开样例 | 1 | 循环中的整数运算及取模，使用官方预期输出 |

## 综合工作负载

在项目根目录执行下面两条命令即可用完整程序比较候选编译器、M0 和等价 C。

```bash
make build
python3 -B local-baseline/bench.py --suite workloads --json /tmp/project6-workloads.json
```

用例按应用方向和语言特性设计，用于覆盖整个编译流程，而不是针对单个优化 Pass：

| 用例 | 方向 | 主要覆盖 |
|---|---|---|
| `sort_search` | 排序与查找 | 递归快速排序、数组参数、负数、带符号除法/取模、逻辑短路与取反、二分查找 |
| `graph_routes` | 图最短路径 | 二维数组、数组参数、Dijkstra、函数调用、大常量、循环与分支 |
| `knapsack_dp` | 动态规划 | 一维 DP、数组参数、嵌套循环、逆序更新、条件分支 |
| `queens` | 回溯搜索 | 递归、全局标量/数组、逻辑短路、提前返回、嵌套块 |
| `text_hash` | 序列与文本处理 | 滚动哈希、数组参数、函数修改全局校验和、模运算 |
| `numbers` | 数论 | 素数筛、GCD/LCM、`^` 幂运算、带符号除法/取模、全局变量 |
| `records` | 结构体与语言语义 | `struct` 值参数与按值语义、结构体数组、数组字段、全局结构体、作用域遮蔽、短路副作用、赋值表达式 |
| `filters` | 数组处理与别名 | 全局/局部数组参数、同一数组作为两个实参、别名下的读写顺序、带符号除法 |

各用例有一组计时输入和三组以上小规模检查。数据按种子确定生成，计时包含初始化、计算和输出。两份 SPL 编译结果都先经 LLVM 验证。原始 SPL、候选 SPL 和等价 C 都使用 Clang 19 `-O0`，三者都要通过固定的期望输出检查。期望输出可用独立的 Python 实现复核：

```bash
python3 -B local-baseline/bench/workloads/oracle.py
python3 -B local-baseline/bench.py --suite workloads --list
python3 -B local-baseline/bench.py --suite workloads --case sort_search --rounds 3
```

输入上限取决于静态数组大小：排序 16,384 项，图 64 个顶点，背包 256 件物品、容量 2,048，N 皇后棋盘 0–12，文本 32,768，筛选上限 100,000，记录 64 条，滤波 32,768 项。生成数据的种子在 `0..65520` 内。这些用例覆盖给定输入范围内的工作负载。

## 优化诊断基准

在项目根目录执行下面两条命令即可构建并运行整套基准。

```bash
make build
python3 -B local-baseline/bench.py --json /tmp/project6-bench.json
```

每项会比较等价的 C 程序、M0 冻结的 SPL 编译器和当前的候选 JAR。三组都用同一份 Runtime 和 Clang 19 `-O0`，SPL 生成的 IR 会先通过 LLVM 19 验证。每组先跑小输入和正式计时输入，对照预存的期望输出，再固定同一逻辑核心计时。默认 10 轮，C 与候选版交替先后，原始 SPL 在每轮单独串行运行。耗时列为平均 CPU 毫秒。报告同时保留相对 C、相对原始 SPL 的加速比和逐轮数据。错误用例会被标记并跳过其余计时，脚本仍运行其他用例，最后以非零状态退出。

| 用例 | 主要覆盖 |
|---|---|
| `sample` | 官方公开样例的串行取模 |
| `diamond` | 分支汇合、常量分支和 Phi |
| `jump_chain` | 嵌套空分支和跳转清理 |
| `dead_chain` | 死算术与循环不变量。DCE 生效与否取决于候选 JAR 的流水线 |
| `matrix` | 多维数组与嵌套的矩阵乘法访问 |
| `stride` | 仿射下标、非零偏移和数组上界 |
| `unroll_tail` | 循环携带依赖、零次迭代及余数边界 |
| `calls` | 前向调用、小函数调用链和尾递归 |
| `array_alias` | 数组实参同址与异址、写后读 |
| `signed_arith` | 正负输入、有符号除法和取模 |

下面的命令可以列出用例、筛选测试方向，或指定优化组。

```bash
python3 -B local-baseline/bench.py --list
python3 -B local-baseline/bench.py --case stride --case unroll_tail --rounds 3
python3 -B local-baseline/bench.py --opt cfg --json /tmp/project6-cfg.json
python3 -B local-baseline/bench.py --opt cfg,loop --json /tmp/project6-loop.json
```

`--opt` 只影响候选 JAR。省略时采用 JAR 的默认设置。`--candidate` 可以指定其他 JAR，`--candidate-revision` 可记录该 JAR 的实际来源提交。JSON 也记录当前工作区提交、源码是否有未提交的改动及两个 JAR 的哈希。测量结果用于本机对照。

向 `bench/a/`、`bench/b/` 或 `bench/c/` 添加诊断用例时，每个目录放入 `program.spl`、`reference.c`、`input.txt` 和 `expected.txt`。综合用例位于 `bench/workloads/`，沿用相同格式。可选的 `checks/` 目录放同名的 `*.in` 与 `*.out`，用于额外的正确性检查。用例 ID 需要唯一。默认执行诊断基准，`--suite all` 会执行两套。原来的 `run.py` 仍可单独运行 M0 的基础回归。

## 首次测量

逻辑 CPU 0，AMD Ryzen 7 8845HS。完整逐轮结果、工具版本、JAR 哈希和部分 IR 指令计数见 [baseline.json](baseline.json)。

| 公开样例 | 平均 CPU 时间 | CPU 时间中位数 |
|---|---:|---:|
| 本地等价 C，Clang `-O0` | 7.131 ms | 7.007 ms |
| 原始 SPL，Clang `-O0` | 7.345 ms | 7.372 ms |

本地加速比为 `7.131 / 7.345 = 0.971x`。这是单个公开样例的测量。后续候选版本应和原始版本在同一次运行中重新测量。官方隐藏程序的基线和运行条件有自己的配置。

## 重新构建原始快照

如本地二进制快照丢失，可从记录的版本重建。在项目根目录运行：

```bash
snapshot=$(mktemp -d /tmp/project6-m0.XXXXXX)
git archive 94fb30f | tar -x -C "$snapshot"
make -C "$snapshot" build check-data
mkdir -p local-baseline/artifacts
cp "$snapshot/target/project.jar" "$snapshot/libs/antlr-4.13.2-complete.jar" \
   "$snapshot/runtime/runtime.c" local-baseline/artifacts/
git rev-parse 94fb30f > local-baseline/artifacts/revision.txt
```
