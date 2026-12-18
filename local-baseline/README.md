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

| 用例 | 程序做什么 | 校验输出 |
|---|---|---|
| `heapsort` | 对包含负数和重复值的 65,536 个整数建堆并排序 | 有序性、上中位数、顺序校验值 |
| `graph_bfs` | 在有两个互不连通分量的有向图上做多源 BFS | 总到达数、最远距离、距离校验值 |
| `edit_distance` | 计算多对符号序列的 Levenshtein 编辑距离 | 距离之和、最后一对的距离 |
| `pattern_search` | 建立 KMP 前缀表，在同一文本中查找多个模式，计入重叠匹配 | 匹配数、位置校验值 |
| `range_queries` | 对带符号整数数组交替进行点更新和区间求和 | 查询数、最终总和、查询校验值 |

各用例有一组计时输入和三组小规模检查。数据按种子确定生成，计时包含程序的初始化、计算和输出。两份 SPL 编译结果都先经 LLVM 验证。原始 SPL、候选 SPL 和等价 C 都使用 Clang 19 `-O0`，三者都要通过固定的期望输出检查。期望输出可用独立的 Python 实现复核，其中排序使用 Python 排序、字符串匹配使用 `bytes.find`、区间查询使用树状数组。

```bash
python3 -B local-baseline/bench/workloads/oracle.py
python3 -B local-baseline/bench.py --suite workloads --list
python3 -B local-baseline/bench.py --suite workloads --case graph_bfs --rounds 3
```

用例的输入上限取决于静态数组大小。堆排序最多 65,536 项，BFS 每个分量最多 4,096 个顶点，编辑距离每条序列最长 256，模式搜索文本最长 65,536 且模式最长 512，区间查询最多 32,768 项。生成数据的种子在 `0..65520` 内，模式搜索的字母表为 `1..256`。这些用例覆盖给定输入范围内的工作负载。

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
