既然你接下来几天可以全力投入，也能够接受大面积重写，那么我建议将项目的目标从「在 Project 5 上增加若干优化」提升为**实现一个面向 SPL、具备完整 SSA 优化能力的小型优化编译器**。

我们以 OJ 排名为导向设计编译器，同时保证所有优化都可以在答辩中解释清楚。

# 一、性能目标与整体策略

## 1.1 目标设定

| Benchmark 类型 | 目标加速比 | 争取达到 |
|---|---:|---:|
| 密集整数计算 | 2.0x–3.0x | 4x+ |
| 多重循环与矩阵计算 | 2.5x–4.0x | 5x+ |
| 数组访问密集型 | 2.0x–3.0x | 4x+ |
| 函数调用与递归密集型 | 2.0x–4.0x | 5x+ |
| 分支密集型 | 1.8x–2.5x | 3x+ |
| 优化空间较小的程序 | 1.8x–2.0x | 2x+ |

这些是工程目标，目前没有实测数据支持具体加速比。特别是受输入输出、内存带宽或串行数据依赖限制的程序，可能难以达到 1.8x。

## 1.2 最值得利用的评测特点

根据 PDF，官方评测有一个非常重要的特点：

> C Baseline 和我们生成的 LLVM IR 均使用 Clang `-O0` 编译。

这意味着我们有机会通过自行实现编译优化，显著超过官方 Baseline。

但这里也存在一个非常关键的问题。

**即使我们生成了漂亮的 SSA IR，Clang `-O0` 也不保证能够充分利用寄存器。**

LLVM 后端在低优化级别下可能产生大量栈访存、寄存器溢出和跨基本块的数据搬运。因此，不能简单认为完成 Mem2Reg 就能获得 2x 加速。

我们需要同时关注三个层面：

```text
算法层面的通用优化
        ↓
减少实际需要执行的计算

LLVM IR 层面的优化
        ↓
减少指令、访存、跳转和函数调用

机器码层面的效果
        ↓
减少实际执行的 CPU 指令与周期
```

最终所有优化均以生成的可执行文件的 CPU Time 为准。

---

# 二、总体架构设计

我建议大幅重写当前的 `IRGenerator.java` 和 `IRBuilder.java`，保留已经成熟的语法分析与类型系统。

采用如下编译流水线。

```text
                    SPL Source
                        │
                        ▼
                  ANTLR Parser
                        │
                        ▼
                  Parse Tree
                        │
             ┌──────────┴──────────┐
             │    Semantic Info    │
             │  Type / SymbolTable │
             └──────────┬──────────┘
                        ▼
                 IR Construction
                        │
                        ▼
              Structured SSA IR
                        │
                        ▼
            ┌──────────────────────┐
            │  Function Inlining   │
            │  Tail Recursion      │
            └──────────┬───────────┘
                       ▼
            ┌──────────────────────┐
         ┌─►│  Scalar Optimization │
         │  │  SCCP / GVN / DCE    │
         │  │  InstCombine / CFG   │
         │  └──────────┬───────────┘
         │             ▼
         │  ┌──────────────────────┐
         │  │  Memory Optimization │
         │  │  Alias / Load / DSE  │
         │  └──────────┬───────────┘
         │             ▼
         │  ┌──────────────────────┐
         │  │  Loop Optimization   │
         │  │  LICM / IV / Unroll  │
         │  └──────────┬───────────┘
         │             │
         └──── Repeat ─┤
                       ▼
            ┌──────────────────────┐
            │  Arithmetic Lowering │
            │  Div / Mod / Power   │
            └──────────┬───────────┘
                       ▼
                Final Cleanup
                       │
                       ▼
                 LLVM IR Text
                       │
                       ▼
                  Clang -O0
                       │
                       ▼
                  Executable
```

## 2.1 建议的代码结构

```text
src/main/java/impl/
├── IRGenerator.java             # 官方入口、编译流水线
├── frontend/
│   ├── Lowering.java            # Parse Tree → IR
│   ├── SymbolTable.java
│   ├── Symbol.java
│   ├── FunctionSig.java
│   └── Type.java
│
├── ir/
│   ├── Module.java
│   ├── Function.java
│   ├── BasicBlock.java
│   ├── Value.java
│   ├── Instruction.java
│   ├── Constant.java
│   ├── PhiInst.java
│   ├── IRBuilder.java
│   ├── IRPrinter.java
│   └── IRVerifier.java
│
├── analysis/
│   ├── CFG.java
│   ├── DominatorTree.java
│   ├── LoopInfo.java
│   ├── AliasAnalysis.java
│   ├── SideEffectAnalysis.java
│   └── RangeAnalysis.java
│
├── opt/
│   ├── PassManager.java
│   ├── Mem2Reg.java
│   ├── SCCP.java
│   ├── InstCombine.java
│   ├── SimplifyCFG.java
│   ├── GVN.java
│   ├── DCE.java
│   ├── DSE.java
│   ├── LoadElimination.java
│   ├── Inliner.java
│   ├── TailRecursion.java
│   ├── LICM.java
│   ├── InductionVariable.java
│   ├── LoopStrengthReduce.java
│   ├── LoopUnroll.java
│   ├── SROA.java
│   └── ArithmeticLowering.java
│
└── util/
    └── ...
```

这是预期的完整架构，开发时可以合并规模较小的类。

### 核心设计要求

- 使用对象表示指令、操作数和基本块。
- 显式维护 Def-Use Chain。
- 支持 `replaceAllUsesWith()`。
- 支持删除、替换和移动指令。
- 支持基本块拆分、合并及重定向。
- 支持更新 `phi` 节点。
- 每个优化 Pass 可以独立开启或关闭。
- 每个 Pass 可以统计优化次数与指令变化。
- 提供内部 IR 一致性检查。
- 最后一步才输出 LLVM IR 文本。

这部分架构值得投入时间，因为它决定了后续十几个优化 Pass 的开发效率和可靠性。

---

# 三、优化技术路线

我将优化分成四个等级。

- **P0：基础设施与必做优化。**
- **P1：争取 2x 加速的核心优化。**
- **P2：争取 3x–4x 加速的重点优化。**
- **P3：冲击排行榜的进阶优化。**

## P0：建立可靠的 SSA 优化框架

### 1. Mem2Reg

将局部标量变量提升至 SSA。

优化前：

```llvm
%i = alloca i32
store i32 0, ptr %i

loop:
  %a = load i32, ptr %i
  %b = add i32 %a, 1
  store i32 %b, ptr %i
  br label %loop
```

优化后：

```llvm
loop:
  %i = phi i32 [ 0, %entry ], [ %next, %loop ]
  %next = add i32 %i, 1
  br label %loop
```

实现内容：

- CFG 构建。
- Dominator Tree。
- Dominance Frontier。
- Phi Insertion。
- SSA Rename。
- Trivial Phi Elimination。
- 不逃逸局部变量提升。

同时解决当前实现在循环体内部可能反复生成 `alloca` 的问题。在确认对象生命周期允许时，将固定大小的栈分配移至入口块。

### 2. SCCP：稀疏条件常量传播

同时进行常量传播和控制流可达性分析。

例如：

```c
int x = 10;
int y = x * 3;

if (y > 20) {
    return y + 2;
} else {
    return 0;
}
```

优化为：

```c
return 32;
```

采用经典的三类格值：

- Unknown
- Constant
- Overdefined

结合可执行控制流边处理 `phi` 节点。

### 3. InstCombine：指令合并与代数化简

包括：

```text
x + 0           → x
x - 0           → x
x - x           → 0
x * 1           → x
x * 0           → 0
x * 8           → x << 3
x + x           → x << 1
(x + 3) + 5     → x + 8
(x * 3) + x     → x * 4
```

还包括比较指令与布尔表达式简化。

当前生成器中的：

```llvm
%a = icmp slt i32 %x, %y
%b = zext i1 %a to i32
%c = icmp ne i32 %b, 0
br i1 %c, label %T, label %F
```

可以直接变成：

```llvm
%a = icmp slt i32 %x, %y
br i1 %a, label %T, label %F
```

### 4. SimplifyCFG

- 删除不可达基本块。
- 合并连续的基本块。
- 删除空跳转块。
- 折叠常量分支。
- 合并具有相同目标的分支。
- 简化只有一个有效输入的 `phi`。
- 对安全的小型条件表达式使用 `select`。

### 5. DCE：死代码消除

基于 Def-Use Chain 递归删除无用指令。

特别保留：

- `read()` 和 `write()`。
- 必要的内存写入。
- 具有副作用的函数调用。
- 可能影响程序终止行为的操作。
- 控制流与返回值。

---

# 四、P1：争取 2x 加速的核心优化

这一部分是整个项目的重点。

## 4.1 GVN：全局值编号

在支配树上维护表达式等价关系，消除跨基本块的重复计算。

```c
int a = x * y + 1;
int b = x * y + 2;
int c = y * x + 3;
```

优化为：

```c
int t = x * y;
int a = t + 1;
int b = t + 2;
int c = t + 3;
```

支持：

- 可交换操作数规范化。
- 算术表达式消除。
- 比较表达式消除。
- GEP 地址表达式消除。
- 有安全内存依赖证明的 Load 消除。

## 4.2 函数副作用分析

为每个函数建立摘要，包括：

| 属性 | 用途 |
|---|---|
| 是否读取全局变量 | 判断结果能否复用 |
| 是否修改全局变量 | 判断缓存何时失效 |
| 是否读取数组参数 | 判断内存依赖 |
| 是否修改数组参数 | 判断 Load 能否消除 |
| 是否执行 I/O | 判断调用能否删除或移动 |
| 是否递归 | 判断内联策略 |
| 是否可证明终止 | 判断调用能否安全删除 |

在调用图上迭代分析，将被调用函数的副作用传递给调用者。

该分析会直接提升 GVN、LICM、DCE 和函数调用优化的能力。

## 4.3 内存访问优化

这是数组类 Benchmark 的重要得分点。

### Store-to-Load Forwarding

```c
a[i] = x;
y = a[i] + 1;
```

如果中间没有其他可能影响该地址的写入，可以优化为：

```c
a[i] = x;
y = x + 1;
```

### Redundant Load Elimination

```c
x = a[i] * a[i] + a[i];
```

优化为：

```c
t = a[i];
x = t * t + t;
```

### Dead Store Elimination

```c
a[i] = 1;
a[i] = 2;
```

如果中间没有可观察的读取，删除第一次写入。

### Alias Analysis

重点区分：

- 不同局部数组。
- 不同全局变量。
- 不同结构体字段。
- 可证明不同的数组下标。
- 可能相互别名的数组参数。

SPL 的类型和指针使用方式相对受限，可以利用这一特点实现比通用 C 编译器更简单的别名分析。

## 4.4 函数内联

函数内联的价值非常高，因为它可以同时：

1. 消除函数调用开销。
2. 暴露更多常量。
3. 暴露跨函数的公共子表达式。
4. 消除冗余参数传递。
5. 创造更多循环优化机会。

优先内联：

- 小型函数。
- 只有一个调用点的函数。
- 在循环内部频繁调用的函数。
- 接受常量参数的函数。
- 简单的数学计算函数。

采用成本模型控制代码膨胀，递归函数单独处理。

## 4.5 尾递归消除

例如：

```c
int f(int n, int sum) {
    if (n == 0) {
        return sum;
    }
    return f(n - 1, sum + n);
}
```

转换为等价循环：

```c
int f(int n, int sum) {
    while (n != 0) {
        sum = sum + n;
        n = n - 1;
    }
    return sum;
}
```

在 SSA 中可以通过函数入口基本块与 `phi` 节点完成转换。

对于尾递归密集型程序，该优化可能带来非常显著的收益。

---

# 五、P2：冲击 3x–4x 的重点优化

这是我认为最有可能拉开排名差距的部分。

## 5.1 整数除法与取模优化

**建议将其列为最高优先级的专项优化之一。**

公开样例中存在：

```c
x = (x * 17 + i % 97) % 100003;
total = (total + x) % 100003;
```

每轮循环包含三次取模操作。

整数除法通常比简单加减、移位和乘法昂贵。需要先检查实际汇编，确认 `-O0` 下哪些常量除法仍然产生硬件除法，再决定改写策略。

### 第一层：特殊常数

```text
x / 1        → x
x % 1        → 0
x / 8        → 移位及符号修正
x % 8        → 掩码及符号修正
```

### 第二层：Magic Number Division

对于编译期已知的非零除数，通过自行计算乘法常数和移位参数，将除法转换为：

```text
高位乘法
    +
移位
    +
符号修正
```

取模可以利用：

```text
r = x - (x / d) * d
```

实现。

### 第三层：基于范围分析的取模简化

如果可以证明：

```text
0 ≤ x < 2M
```

则：

```c
x % M
```

可以转换为：

```c
x >= M ? x - M : x
```

这对模运算密集型程序有很高的潜在收益。

所有转换都必须正确处理有符号整数、溢出边界和负数余数。

## 5.2 LICM：循环不变量外提

例如：

```c
while (i < n) {
    a[i] = (x * y + z) * i;
    i = i + 1;
}
```

优化为：

```c
int t = x * y + z;

while (i < n) {
    a[i] = t * i;
    i = i + 1;
}
```

支持：

- 整数运算。
- 比较表达式。
- 地址计算。
- 不受循环内写操作影响的 Load。
- 能够证明无副作用且可安全移动的计算。

需要配套实现：

- Natural Loop Detection。
- Loop Preheader。
- Loop Nest Analysis。
- 循环内修改集合分析。

特别注意循环可能执行零次，不能将原本不会执行的危险计算无条件移动到循环外。

## 5.3 归纳变量与强度削弱

考虑数组访问：

```c
while (i < n) {
    sum = sum + a[i * 4 + 3];
    i = i + 1;
}
```

可以转换为：

```c
int j = 3;

while (i < n) {
    sum = sum + a[j];
    j = j + 4;
    i = i + 1;
}
```

进一步可以直接维护地址归纳变量。

对于二维数组：

```c
a[i][j]
```

常见地址表达式为：

```text
base + (i * width + j) * 4
```

可以将行地址计算移至外层循环，并在内层循环中递增地址。

这对矩阵计算、图像处理和动态规划类程序尤其值得测试。

## 5.4 循环展开

计划支持：

- 完全展开小型常量循环。
- 展开 2 次。
- 展开 4 次。
- 处理运行时循环边界及剩余迭代。

潜在收益包括：

- 减少条件判断。
- 减少跳转次数。
- 暴露更多独立计算。
- 创造进一步的常量折叠机会。

但由于 `-O0` 后端的寄存器分配能力有限，展开过多可能导致严重的栈访存。

因此需要比较：

```text
Unroll ×1
Unroll ×2
Unroll ×4
Unroll ×8
```

根据机器码和性能测试建立选择规则。

## 5.5 幂运算优化

当前实现通过 Runtime 调用：

```llvm
call i32 @__spl_pow(i32 %x, i32 %n)
```

对于常量指数，直接生成乘法链。

```text
x ** 0    → 1
x ** 1    → x
x ** 2    → x * x
x ** 3    → (x * x) * x
x ** 4    → (x * x) * (x * x)
```

结合 GVN 和快速幂思想减少乘法次数，并遵循当前 Runtime 对负指数及整数溢出的处理方式。

## 5.6 SROA：聚合对象标量替换

例如：

```c
struct Point p;
p.x = a;
p.y = b;
return p.x * p.y;
```

在结构体地址没有逃逸时，可以直接转换为：

```c
return a * b;
```

同样适用于只通过常量下标访问的小型数组。

这可以让 Mem2Reg、GVN、SCCP 等标量优化进一步发挥作用。

---

# 六、P3：用于冲击排行榜的进阶优化

在核心优化稳定后，根据剩余时间和实测结果选择。

| 优化 | 适用场景 | 潜在收益 | 实现难度 |
|---|---|---|---|
| Function Specialization | 常量参数调用 | 高 | 中 |
| Loop Unswitching | 循环内固定条件 | 高 | 中高 |
| Global Variable Promotion | 高频全局变量读写 | 高 | 中高 |
| Range Analysis | 取模、比较、分支 | 高 | 高 |
| Partial Redundancy Elimination | 分支间重复表达式 | 中 | 高 |
| Reduction Optimization | 求和、乘积循环 | 高 | 中高 |
| Loop Interchange | 多维数组遍历 | 很高 | 高 |
| Loop Tiling | 大规模矩阵计算 | 很高 | 很高 |
| SIMD Vectorization | 独立数组计算 | 很高 | 很高 |

其中我最建议优先考虑以下三个。

### 6.1 全局变量提升

许多简单程序大量使用全局变量，尤其是递归、搜索与循环类程序。

如果能够证明某个循环中的全局变量没有被其他操作间接修改，可以将其提升为循环内 SSA 值，在必要的出口写回。

### 6.2 Function Specialization

对于：

```c
f(x, 10);
f(y, 10);
```

生成针对第二个参数为 `10` 的特化版本，随后执行常量传播、分支消除和算术优化。

适用于函数过大而不适合直接内联的情况。

### 6.3 SIMD 向量化

对于能够证明没有依赖冲突的数组循环，可以自行生成 LLVM 向量 IR：

```llvm
%a = load <4 x i32>, ptr %p
%b = load <4 x i32>, ptr %q
%c = add <4 x i32> %a, %b
store <4 x i32> %c, ptr %r
```

一次处理四个整数。

这是冲击高加速比的潜在手段，但需要解决：

- 数组别名。
- 循环携带依赖。
- 对齐限制。
- 尾部元素处理。
- `-O0` 下的实际机器码质量。

如果时间有限，优先保证其他优化的稳定性。

---

# 七、优化 Pass 的执行顺序

优化之间存在明显的相互促进关系，因此完整优化流水线需要多轮执行。

建议采用以下顺序。

```text
Phase A — Initial Lowering
    01. Build IR
    02. Normalize Alloca
    03. SimplifyCFG
    04. SROA
    05. Mem2Reg

Phase B — Early Scalar Optimization
    06. SCCP
    07. InstCombine
    08. SimplifyCFG
    09. DCE

Phase C — Interprocedural Optimization
    10. SideEffectAnalysis
    11. TailRecursionElimination
    12. FunctionInlining
    13. FunctionSpecialization

Phase D — Main Optimization Loop
    Repeat until stable (bounded):
        14. SCCP
        15. InstCombine
        16. SimplifyCFG
        17. GVN
        18. LoadElimination
        19. DSE
        20. DCE

Phase E — Loop Optimization
    21. LoopCanonicalization
    22. LICM
    23. InductionVariableAnalysis
    24. LoopStrengthReduction
    25. LoopUnroll
    26. Optional Vectorization

Phase F — Late Optimization
    27. RangeAnalysis
    28. ArithmeticLowering
    29. InstCombine
    30. GVN
    31. SimplifyCFG
    32. DCE

Phase G — Output
    33. IR Verification
    34. LLVM IR Generation
```

需要限制优化迭代次数、内联规模和循环展开规模，防止 Java 编译器超时或内存超限。

---

# 八、建立自己的 Benchmark 测试体系

**这一部分和优化器本身同样重要。**

官方只有一个公开样例，隐藏 Benchmark 完全未知。如果一直围绕公开样例开发，很容易导致在其他类型程序上表现不佳。

建议自行建立一套至少 20 个程序的本地 Benchmark。

## 8.1 测试集设计

| 类别 | 测试程序 | 重点考查 |
|---|---|---|
| 整数计算 | Modular Arithmetic | 除法、取模 |
| 整数计算 | GCD | 取模、分支 |
| 整数计算 | Prime Counting | 多层循环 |
| 整数计算 | Fast Power | 幂运算 |
| 数组 | Array Sum | Load、归纳变量 |
| 数组 | Prefix Sum | 循环依赖 |
| 数组 | Dot Product | 归约、向量化 |
| 排序 | Bubble Sort | 分支、内存 |
| 排序 | Quick Sort | 递归、数组 |
| 矩阵 | Matrix Multiply | 三层循环 |
| 矩阵 | Matrix Transpose | 地址计算 |
| 动态规划 | Knapsack | 数组、分支 |
| 动态规划 | LCS | 二维数组 |
| 递归 | Fibonacci | 调用开销 |
| 递归 | Ackermann | 深度递归 |
| 搜索 | N-Queens | 递归、回溯 |
| 搜索 | DFS | 全局变量 |
| 结构体 | Point Operations | SROA |
| 函数调用 | Small Function Chain | Inline |
| 综合 | 官方 Sample | 综合优化 |

这些程序用于测试通用优化能力，不对 Benchmark 本身进行特殊识别或替换。

## 8.2 建立三组对照

每个 Benchmark 都比较三个版本。

| 版本 | 用途 |
|---|---|
| 等价 C 程序 `clang-19 -O0` | 模拟官方 Baseline |
| 当前 Project 5 编译器 | 衡量重构带来的提升 |
| 新优化编译器 | 最终性能 |

使用：

\[
S_{\text{OJ}}=\frac{T_{\text{C -O0}}}{T_{\text{Optimized SPL}}}
\]

\[
S_{\text{Internal}}=\frac{T_{\text{Original SPL}}}{T_{\text{Optimized SPL}}}
\]

前者是我们最需要关注的指标。

## 8.3 自动化性能报告

预期生成如下格式的报告。

| Benchmark | C -O0 | 原始 SPL | 优化 SPL | Speedup | Correct |
|---|---:|---:|---:|---:|---|
| Modular | 待测 | 待测 | 待测 | — | — |
| Matrix | 待测 | 待测 | 待测 | — | — |
| Fibonacci | 待测 | 待测 | 待测 | — | — |
| QuickSort | 待测 | 待测 | 待测 | — | — |
| Sample | 待测 | 待测 | 待测 | — | — |

性能测试尽量复现官方方式：

- 固定 CPU 核心。
- 交替运行两个版本。
- 每个版本运行 10 次。
- 记录平均 CPU Time。
- 同时记录中位数与波动。
- 检查全部输出。
- 对比各个优化 Pass 的独立收益。

## 8.4 机器码分析

对重要 Benchmark 检查最终汇编，重点关注：

| 指标 | 优化目的 |
|---|---|
| `idiv` 数量 | 减少高成本除法 |
| 栈内存访问 | 检查 SSA 实际收益 |
| `call` 数量 | 检查内联效果 |
| 条件跳转数量 | 检查 CFG 和展开效果 |
| 循环体指令数 | 降低每轮计算成本 |
| 重复地址计算 | 检查数组优化 |
| 寄存器溢出 | 避免优化产生负收益 |

尤其需要警惕一种情况：

> LLVM IR 指令减少了 50%，实际运行时间却增加了。

在这种情况下，以实际运行时间决定优化策略。

---

# 九、正确性保障方案

因为全部 50 个隐藏测试必须通过，任何一个错误都可能导致整次性能评测失败。

我建议建立四层验证机制。

### 第一层：IR 内部验证

检查：

- 每个基本块都具有终结指令。
- SSA 定义唯一。
- 使用满足支配关系。
- Phi 参数和前驱完全对应。
- 操作数类型一致。
- Def-Use Chain 一致。

### 第二层：LLVM 官方验证

使用官方允许的 LLVM 验证功能检查生成 IR，不调用现成优化 Pass。

### 第三层：差分测试

对相同程序和输入，比较：

```text
原始编译器输出
       =
优化编译器输出
       =
独立参考程序输出
```

### 第四层：随机测试

生成大量语义合法、能够终止的 SPL 程序，覆盖：

- 随机整数表达式。
- 嵌套控制流。
- 随机循环。
- 数组读写。
- 不同作用域。
- 函数调用。
- 短路求值。
- 边界整数。

重点验证优化中容易出错的情况：

```text
负数除法
负数取模
INT_MIN / INT_MAX 附近的值
零次循环
循环内提前 return
数组参数别名
函数修改全局变量
带副作用的短路表达式
```

每完成一个重要 Pass 就执行回归测试，避免最后集中排查大量错误。

---

# 十、未来四天的具体安排

考虑到你可以全力投入，我建议采用高强度、分阶段交付的方式。

## Day 1 — 12 月 16 日：编译器基础设施

**目标：完成重构与第一版 SSA 优化编译器。**

| 工作 | 预计投入 |
|---|---:|
| 基线测试、保存原始版本 | 0.5h |
| 建立本地 Benchmark 框架 | 1h |
| 结构化 IR 与 Def-Use | 2h |
| 重写 IR Lowering | 2h |
| CFG 与 Dominator Tree | 1h |
| Mem2Reg | 2h |
| 基础正确性测试 | 1h |

交付版本 `v1`：

- 完整支持 SPL。
- 具有结构化 IR。
- 完成 SSA 转换。
- 通过已有测试和新增基础测试。

## Day 2 — 12 月 17 日：完成核心优化

**目标：形成稳定、具有实际竞争力的提交版本。**

| 工作 | 预计投入 |
|---|---:|
| SCCP | 1.5h |
| InstCombine | 1h |
| SimplifyCFG、DCE | 1h |
| GVN | 1.5h |
| 函数副作用分析 | 1h |
| Load/Store 优化 | 1.5h |
| 函数内联 | 2h |
| 尾递归消除 | 1h |
| 性能测试与修复 | 1.5h |

交付版本 `v2`：

- 完成 P0 和主要 P1 优化。
- 建立至少 10 个本地性能测试。
- 获得第一份完整性能报告。
- 达到首次正式提交条件。

## Day 3 — 12 月 18 日：重点冲击性能

**目标：对优化空间较大的程序争取 2x–4x 加速。**

| 工作 | 预计投入 |
|---|---:|
| 常量除法、取模优化 | 2h |
| 范围分析 | 1.5h |
| Loop Analysis | 1h |
| LICM | 1.5h |
| 归纳变量、强度削弱 | 2h |
| 循环展开 | 2h |
| 全局变量提升 | 1h |
| 汇编分析与性能调优 | 2h |

交付版本 `v3`：

- 完成主要循环与算术优化。
- 扩充至约 20 个 Benchmark。
- 分析各类别程序的加速比。
- 根据实际 OJ 结果决定最后的优化方向。

## Day 4 — 12 月 19 日：冲榜与稳定性

**目标：获得最好的可靠提交版本。**

| 工作 | 预计投入 |
|---|---:|
| 根据 OJ 结果定位弱项 | 1h |
| 选择性实现进阶优化 | 3h |
| Pass 顺序与参数调优 | 1.5h |
| 随机测试、完整回归 | 2h |
| 修复问题与最终打包 | 1h |
| 答辩材料整理 | 2h |

建议在当天 20:00 左右冻结主要功能，保留最后几个小时处理异常。

上述工时属于激进预算，总计约 44 小时。若 SSA、循环优化或正确性排查超出预算，优先削减 P3 项目。

---

# 十一、OJ 提交策略

PDF 中一个容易忽略的规则是：

**成绩以最后一次成功的完整提交为准，并非历史最高分。**

因此需要保存所有表现良好的版本。

建议安排：

| 日期 | 计划提交次数 | 目的 |
|---|---:|---|
| 12 月 16 日 | 0–1 | 验证基础正确性 |
| 12 月 17 日 | 1–2 | 获取核心优化后的真实表现 |
| 12 月 18 日 | 2–3 | 验证循环与算术优化收益 |
| 12 月 19 日 | 2–3 | 调优及必要时恢复最佳版本 |

每次提交都记录：

- Git commit。
- 开启的优化 Pass。
- 优化参数。
- 五个 Benchmark 的加速比。
- 排名及变化。
- 本地测试结果。
- 对应的 `submission.zip`。

最后一天至少预留一次提交机会，用于恢复此前表现更好的完整版本。

---

# 十二、最终优先级清单

如果按照投入产出比排序，我建议按以下顺序推进。

| 排名 | 优化项目 | 重要程度 |
|---:|---|---|
| 1 | 结构化 IR、Def-Use、SSA | ★★★★★ |
| 2 | 本地 Benchmark 与机器码分析 | ★★★★★ |
| 3 | SCCP、InstCombine、DCE | ★★★★★ |
| 4 | GVN | ★★★★★ |
| 5 | 常量除法与取模优化 | ★★★★★ |
| 6 | 函数内联 | ★★★★★ |
| 7 | LICM | ★★★★★ |
| 8 | Load/Store 优化 | ★★★★★ |
| 9 | 归纳变量与地址强度削弱 | ★★★★☆ |
| 10 | Range Analysis | ★★★★☆ |
| 11 | 全局变量提升 | ★★★★☆ |
| 12 | 循环展开 | ★★★★☆ |
| 13 | 尾递归消除 | ★★★★☆ |
| 14 | SROA | ★★★☆☆ |
| 15 | Function Specialization | ★★★☆☆ |
| 16 | SIMD 向量化 | ★★★☆☆ |
| 17 | Loop Tiling / Interchange | ★★☆☆☆ |

---

# 十三、我对这个项目的最终建议

我们可以将项目划分为三个明确的性能里程碑。

| 里程碑 | 实现程度 | 目标加速比 |
|---|---|---|
| V1 | SSA + 基础标量优化 | 1.2x–1.6x |
| V2 | GVN + 内联 + 内存优化 | 1.5x–2.5x |
| V3 | 循环 + 算术 + 专项优化 | 2x–4x+ |

这些数字作为阶段目标使用，具体表现需要根据 Benchmark 实测调整。

考虑到个人答辩占 50 分，我们也应该在开发过程中同步掌握每个优化的原理、实现、正确性证明与性能收益。

**我的推荐是接受大规模重写，保留现有前端，从结构化 SSA IR 开始，完整实现一套自主优化框架。** 优先把标量优化、函数优化、内存优化、循环优化和整数算术优化做到足够深入，再根据剩余时间决定是否加入向量化等高难度优化。

目前仍处于规划阶段，没有修改工作区中的任何代码。