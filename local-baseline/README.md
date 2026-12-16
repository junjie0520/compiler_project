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
