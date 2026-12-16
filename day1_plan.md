Day 1 的核心目标是**搭建一个能够支撑后续所有优化的编译器基础架构，并完成 SSA 转换**。

这一天非常重要。如果底层 IR 设计合理，后续实现 GVN、SCCP、LICM、函数内联等优化会相对顺畅。反之，后面很可能需要频繁重构。

我预计 Day 1 会涉及较大规模的代码重写。下面我会结合当前项目的实际代码，解释每一步具体做什么、为什么要这样做，以及最终要达到什么效果。

# 一、Day 1 的整体目标

目前编译器的工作流程是：

```text
SPL 源代码
    ↓
ANTLR 语法树
    ↓
IRGenerator 遍历语法树
    ↓
IRBuilder 拼接字符串
    ↓
LLVM IR 文本
```

Day 1 结束后，希望变成：

```text
SPL 源代码
    ↓
ANTLR 语法树
    ↓
Lowering（语法树翻译）
    ↓
结构化 IR（内存形式）
    ↓
CFG（控制流图）
    ↓
Dominator Tree（支配树）
    ↓
Mem2Reg（SSA 转换）
    ↓
结构化 IR（SSA 形式）
    ↓
IR Verifier（内部验证）
    ↓
IR Printer（文本输出）
    ↓
LLVM IR 文本
```

其中 SSA 形式的结构化 IR，将成为 Day 2、Day 3 所有优化的基础。

---

# 二、Step 0：建立原始性能基线

**预计耗时：0.5–1 小时**

在重写之前，我们需要保存当前编译器的行为和性能数据。

## 2.1 为什么要保留原始版本？

后续开发中，我们需要随时回答三个问题：

- 新编译器生成的程序是否正确？
- 某项优化是否真的提高了性能？
- 如果产生错误，是原始翻译逻辑的问题，还是优化引入的问题？

因此需要保留一个可以独立运行的原始版本。

## 2.2 建立三个对照版本

| 版本 | 说明 |
|---|---|
| Baseline C | 等价 C 程序，使用 Clang `-O0` 编译 |
| Original SPL | 当前 Project 5 的编译器 |
| Optimized SPL | 我们正在开发的新编译器 |

例如，对同一个程序，测试报告最终应该能够给出：

| 指标 | Baseline C | Original SPL | Optimized SPL |
|---|---:|---:|---:|
| 输出结果 | 待测 | 待测 | 待测 |
| CPU Time | 待测 | 待测 | 待测 |
| LLVM IR 指令数量 | 待测 | 待测 | 待测 |
| Load 数量 | 待测 | 待测 | 待测 |
| Store 数量 | 待测 | 待测 | 待测 |
| 汇编指令数量 | 待测 | 待测 | 待测 |

## 2.3 Day 1 建立的测试程序

第一天不需要写完全部 20 个 Benchmark，但至少需要覆盖以下场景。

| 测试 | 主要验证内容 |
|---|---|
| `arithmetic.spl` | 算术表达式 |
| `if_else.spl` | 分支与 Phi |
| `while.spl` | 循环与 Phi |
| `nested_loop.spl` | 嵌套循环 |
| `short_circuit.spl` | 短路求值 |
| `function.spl` | 参数与返回值 |
| `array.spl` | 数组访问 |
| `struct.spl` | 结构体 |
| `global.spl` | 全局变量 |
| `shadow.spl` | 变量遮蔽 |
| `sample.spl` | 官方公开测试 |

另外，保留原始版本的 Git 提交以及独立构建产物，方便后续进行差分测试。

---

# 三、Step 1：设计结构化 IR

**预计耗时：2–2.5 小时**

这是 Day 1 最重要的架构设计工作。

## 3.1 当前代码的问题

当前的 [IRBuilder.java](/home/asrie/compilers/project6/src/main/java/impl/IRBuilder.java) 本质上是一个字符串输出器：

```java
private final StringBuilder sb = new StringBuilder();

public void emit(String line) {
    sb.append("  ".repeat(indent))
      .append(line)
      .append('\n');
}
```

在当前 `IRGenerator.java` 中，生成一条加法指令的方式大致如下：

```java
String result = names.newTemp();

out.emit(result + " = add i32 "
        + left.operand() + ", "
        + right.operand());
```

最终产生：

```llvm
%t3 = add i32 %t1, %t2
```

这种方式对 Project 5 来说非常合适，因为 Project 5 主要负责翻译。

但是到了 Project 6，假设遇到：

```llvm
%t1 = add i32 %a, %b
%t2 = add i32 %a, %b
%t3 = mul i32 %t2, 10
```

我们希望优化为：

```llvm
%t1 = add i32 %a, %b
%t3 = mul i32 %t1, 10
```

此时需要知道：

- `%t1` 和 `%t2` 是什么指令？
- 它们的操作数是否相同？
- `%t2` 被哪些指令使用？
- `%t1` 是否支配 `%t2`？
- 如何将所有 `%t2` 替换为 `%t1`？
- 删除 `%t2` 后是否仍有引用？

如果全部依靠字符串处理，复杂度和出错概率都会很高。

因此我们需要将 LLVM IR 表示成 Java 对象。

## 3.2 IR 的层次结构

```text
Module
│
├── GlobalVariable
├── GlobalVariable
│
├── Function: foo
│   │
│   ├── BasicBlock: entry
│   │   ├── Instruction
│   │   ├── Instruction
│   │   └── Branch
│   │
│   ├── BasicBlock: if.then
│   │   ├── Instruction
│   │   └── Branch
│   │
│   └── BasicBlock: if.end
│       ├── Phi
│       └── Return
│
└── Function: main0
    └── ...
```

LLVM IR 本身就具有这种层次结构，我们只需要实现项目涉及的子集。

### Module

表示一个完整程序。

```java
class IRModule {
    List<Function> functions;
    List<GlobalVariable> globals;
    List<StructType> structs;
}
```

### Function

表示一个函数。

```java
class Function {
    String name;
    Type returnType;

    List<Parameter> parameters;
    List<BasicBlock> blocks;

    BasicBlock entry;
}
```

### BasicBlock

表示一个基本块。

```java
class BasicBlock {
    String name;

    List<Instruction> instructions;

    Set<BasicBlock> predecessors;
    Set<BasicBlock> successors;

    Function parent;
}
```

一个合法的基本块应当由若干普通指令和最后一条终结指令组成。

例如：

```llvm
entry:
  %a = call i32 @read()
  %b = icmp sgt i32 %a, 0
  br i1 %b, label %then, label %else
```

其中 `br` 是终结指令。

## 3.3 Value：整个 IR 的核心

LLVM 中非常重要的设计思想是，常量、函数参数、产生结果的指令等，都可以作为其他指令的操作数。

例如：

```llvm
%a = add i32 %x, 10
%b = mul i32 %a, 2
```

这里：

- `%x` 是 Value。
- `10` 是 Value。
- `%a` 是 Value。
- `2` 是 Value。
- `%b` 也是 Value。

因此我们可以设计：

```java
abstract class Value {
    Type type;

    List<Use> uses;

    void replaceAllUsesWith(Value replacement);
}
```

继承关系大致如下：

```text
Value
├── ConstantInt
├── Parameter
├── GlobalVariable
└── Instruction
    ├── BinaryInst
    ├── CompareInst
    ├── AllocaInst
    ├── LoadInst
    ├── StoreInst
    ├── GetElementPtrInst
    ├── CallInst
    ├── PhiInst
    ├── BranchInst
    └── ReturnInst
```

其中 `store`、`br` 和 `ret` 等不产生结果的指令使用 `void` 类型，并禁止它们作为普通操作数。

这里展示的代码是设计草图，实际实现会根据 Java 类型系统和维护成本适当调整。

## 3.4 使用对象引用表示操作数

假设有如下 LLVM IR：

```llvm
%t1 = add i32 %a, %b
%t2 = mul i32 %t1, 10
```

新架构中可以通过类似以下方式构造：

```java
Value t1 = builder.add(a, b);
Value t2 = builder.mul(t1, constant(10));
```

此时 `t2` 直接引用 `t1` 对象。

在内存中表现为：

```text
     a        b
      \      /
       \    /
        ADD
         │
         │      10
         │      /
         ▼     /
          MUL
```

我们不需要根据 `%t1` 字符串查找它的定义。

临时变量的具体名称可以等到最终输出 LLVM IR 时再统一分配。

---

# 四、Step 2：建立 Def-Use Chain

这是结构化 IR 中我最希望第一天就实现完善的功能。

## 4.1 什么是 Def-Use Chain？

观察：

```llvm
%a = add i32 %x, %y
%b = mul i32 %a, 2
%c = sub i32 %a, 3
%d = add i32 %b, %c
```

其数据依赖关系为：

```text
       x       y
        \     /
         \   /
          ADD (%a)
          /      \
         /        \
     MUL (%b)    SUB (%c)
         \        /
          \      /
           ADD (%d)
```

对于 `%a`，我们既需要知道它使用了哪些值，也需要知道哪些指令使用了它。

```text
%a.operands = [%x, %y]

%a.users = [%b, %c]
```

这就是双向的数据依赖关系。

实际实现中，每个 `Use` 同时记录使用者和操作数位置，以正确处理 `x + x` 等重复引用。

## 4.2 为什么它如此重要？

假设后面通过常量传播发现：

```text
%x = 3
%y = 4
```

那么：

```llvm
%a = add i32 3, 4
```

可以直接转换为常量 `7`。

我们希望只需要执行：

```java
a.replaceAllUsesWith(constant(7));
a.eraseFromParent();
```

就能自动得到：

```llvm
%b = mul i32 7, 2
%c = sub i32 7, 3
%d = add i32 %b, %c
```

而无需遍历整个函数寻找字符串。

## 4.3 后续哪些优化会依赖它？

| 优化 | Def-Use 的作用 |
|---|---|
| Mem2Reg | 替换 Load 的所有使用 |
| SCCP | 将常量传播给使用者 |
| DCE | 判断某条指令是否还有使用者 |
| GVN | 将重复计算替换为已有计算 |
| InstCombine | 修改表达式结构 |
| LICM | 判断指令依赖是否位于循环内部 |
| Inlining | 替换函数调用结果 |
| Loop Unrolling | 复制并重映射操作数 |

因此，这个功能值得在 Day 1 投入足够的时间。

---

# 五、Step 3：重写 IR Generator

**预计耗时：1.5–2 小时**

完成 IR 数据结构后，我们需要将当前的语法树翻译逻辑迁移到新的 IR 框架。

## 5.1 哪些现有代码可以保留？

| 文件 | 处理方式 |
|---|---|
| `Splc.g4` | 初期完整保留 |
| `Type.java` | 复用并适当扩展 |
| `SymbolTable.java` | 复用作用域管理逻辑 |
| `Symbol.java` | 将字符串地址改为 Value 引用 |
| `FunctionSig.java` | 复用函数签名管理 |
| `TempNamer.java` | 移至最终 IR 输出阶段或替换 |
| `IRBuilder.java` | 大幅重写 |
| `IRGenerator.java` | 拆分与重构 |

当前 `IRGenerator.java` 中的许多逻辑仍然有价值，例如：

- 结构体类型解析。
- 全局变量收集。
- 函数声明与参数解析。
- 左值和右值处理。
- 数组下标计算。
- 短路求值。
- 作用域管理。

这些都可以保留其语义，改变底层生成 IR 的方式。

## 5.2 新的 IRBuilder

计划提供类似下面的接口：

```java
Value createAdd(Value lhs, Value rhs);

Value createSub(Value lhs, Value rhs);

Value createMul(Value lhs, Value rhs);

Value createSDiv(Value lhs, Value rhs);

Value createSRem(Value lhs, Value rhs);

Value createLoad(Type type, Value address);

void createStore(Value value, Value address);

Value createAlloca(Type type);

Value createICmp(Predicate pred,
                 Value lhs,
                 Value rhs);

void createBr(BasicBlock target);

void createCondBr(Value cond,
                  BasicBlock trueBlock,
                  BasicBlock falseBlock);

PhiInst createPhi(Type type);

void createRet(Value value);
```

这样，生成表达式：

```c
int c = a + b * 2;
```

就可以表示成：

```java
Value a = builder.createLoad(INT, addrA);
Value b = builder.createLoad(INT, addrB);

Value t = builder.createMul(b, constant(2));
Value c = builder.createAdd(a, t);

builder.createStore(c, addrC);
```

此时仍然允许生成 `alloca/load/store`。

这是有意为之。我们先保证前端翻译简单、准确，再统一通过 Mem2Reg 实现 SSA 转换。

## 5.3 新的 IRGenerator 入口

最终官方接口可能简化为如下形式：

```java
public class IRGenerator {

    public String generate(Splc.ProgramContext program) {

        IRModule module = new Lowering().lower(program);

        PassManager optimizer = new PassManager();

        optimizer.add(new Mem2Reg());

        optimizer.run(module);

        return new IRPrinter().print(module);
    }
}
```

到了 Day 2，只需要继续添加：

```java
optimizer.add(new SCCP());
optimizer.add(new InstCombine());
optimizer.add(new SimplifyCFG());
optimizer.add(new GVN());
optimizer.add(new DCE());
```

前端翻译与优化器可以独立开发。

---

# 六、Step 4：实现 CFG 控制流图

**预计耗时：0.5 小时**

CFG 是 Control Flow Graph，即控制流图。

我们以这个程序为例：

```c
int x = read();
int y;

if (x > 0) {
    y = x + 1;
} else {
    y = x - 1;
}

write(y);
```

它会形成四个基本块。

```text
              entry
          x = read()
            x > 0
            /   \
           /     \
        true     false
         /         \
        ▼           ▼
      then         else
    y = x+1      y = x-1
        \           /
         \         /
          ▼       ▼
             end
           write(y)
```

因此：

| BasicBlock | 前驱 Predecessors | 后继 Successors |
|---|---|---|
| entry | 无 | then、else |
| then | entry | end |
| else | entry | end |
| end | then、else | 无 |

每个基本块都需要能够快速获取自己的前驱和后继。

有了 CFG，后续可以实现：

- 不可达代码消除。
- 循环识别。
- 支配关系分析。
- SSA 转换。
- 分支优化。
- 数据流分析。

CFG 的边由基本块最后一条终结指令决定。修改分支的时候，需要同步维护控制流关系和 Phi 的输入。

---

# 七、Step 5：实现 Dominator Tree

**预计耗时：1 小时**

这是 Day 1 在算法层面比较重要的内容。

## 7.1 什么是支配关系？

如果从函数入口到基本块 B 的每一条路径都必须经过基本块 A，那么称：

\[
A \operatorname{dom} B
\]

即 A 支配 B。

例如：

```text
          A
         / \
        B   C
         \ /
          D
          |
          E
```

从入口 A 到 E，一定要经过 A 和 D。

因此：

```text
A dominates B
A dominates C
A dominates D
A dominates E

D dominates E
```

但是：

```text
B does not dominate D
C does not dominate D
```

因为程序可以经过另一条分支到达 D。

## 7.2 支配集合

对于每个基本块，其支配集合满足：

\[
Dom(entry)=\{entry\}
\]

\[
Dom(B)=\{B\}\cup
\bigcap_{P\in Pred(B)}Dom(P)
\]

上面的例子可以得到：

| 基本块 | Dominators |
|---|---|
| A | A |
| B | A、B |
| C | A、C |
| D | A、D |
| E | A、D、E |

## 7.3 直接支配者 IDom

直接支配者是距离某基本块最近的严格支配者。

```text
IDom(B) = A
IDom(C) = A
IDom(D) = A
IDom(E) = D
```

由此构造支配树：

```text
          A
        / | \
       B  C  D
             |
             E
```

实现上，我倾向于采用基于逆后序遍历的迭代式 Immediate Dominator 算法，直接求出 `idom`，再建立支配树。

这对当前 SPL 项目的规模比较合适，实现和答辩也相对容易。

## 7.4 为什么优化需要支配树？

假设：

```c
if (cond) {
    a = x * y;
}

b = x * y;
```

虽然 `x * y` 出现了两次，但不能直接复用 `a`，因为 `cond` 可能为假。

而下面的代码：

```c
a = x * y;

if (cond) {
    b = x * y;
}
```

在 `x` 和 `y` 没有变化的前提下，可以复用第一次计算。

这就是支配关系对 GVN 的意义。

同样的关系也会用于：

- Mem2Reg。
- SSA 合法性验证。
- 循环识别。
- LICM。
- 冗余访存消除。

---

# 八、Step 6：实现 Mem2Reg

**预计耗时：2–3 小时**

这是 Day 1 最核心的优化，也是后续大部分优化的前提。

## 8.1 为什么需要 Mem2Reg？

当前编译器对于下面的程序：

```c
int x = read();
x = x + 1;
x = x * 2;
write(x);
```

会生成类似：

```llvm
%x = alloca i32

%t1 = call i32 @read()
store i32 %t1, ptr %x

%t2 = load i32, ptr %x
%t3 = add i32 %t2, 1
store i32 %t3, ptr %x

%t4 = load i32, ptr %x
%t5 = mul i32 %t4, 2
store i32 %t5, ptr %x

%t6 = load i32, ptr %x
call i32 @write(i32 %t6)
```

统计一下：

- 1 条 `alloca`。
- 3 条 `store`。
- 3 条 `load`。
- 2 条算术指令。
- 2 条函数调用。

其中，7 条指令都与局部变量的内存管理有关。

经过 Mem2Reg：

```llvm
%x1 = call i32 @read()
%x2 = add i32 %x1, 1
%x3 = mul i32 %x2, 2

call i32 @write(i32 %x3)
```

局部标量变量的内存访问全部消失。

而且后续优化可以直接看到：

```text
read()
   ↓
 add 1
   ↓
 mul 2
   ↓
write()
```

这使得数据流分析变得非常简单。

## 8.2 什么是 SSA？

SSA 的全称是 Static Single Assignment，静态单赋值形式。

要求每个 SSA 名称只被定义一次。

源程序：

```c
int x = 1;
x = x + 2;
x = x * 3;
```

转换为：

```text
x1 = 1
x2 = x1 + 2
x3 = x2 * 3
```

每次赋值都产生一个新版本。

但遇到控制流时，就会出现一个问题。

## 8.3 分支中的 Phi 节点

```c
int x;

if (cond) {
    x = 10;
} else {
    x = 20;
}

write(x);
```

在 SSA 中：

```text
             entry
             /   \
            /     \
          then    else
          x1=10   x2=20
            \     /
             \   /
              end
        x3 = φ(x1, x2)
           write(x3)
```

对应的 LLVM IR：

```llvm
entry:
  br i1 %cond, label %then, label %else

then:
  br label %end

else:
  br label %end

end:
  %x = phi i32 [10, %then], [20, %else]
  call i32 @write(i32 %x)
```

`phi` 的含义是根据控制流来自哪个前驱，选择对应的值。

因此，从 `then` 进入时选择 10，从 `else` 进入时选择 20。

## 8.4 循环中的 Phi 节点

对于：

```c
int i = 0;
int sum = 0;

while (i < n) {
    sum = sum + i;
    i = i + 1;
}

write(sum);
```

SSA 形式为：

```llvm
entry:
  br label %header

header:
  %i = phi i32 [0, %entry], [%i.next, %body]
  %sum = phi i32 [0, %entry], [%sum.next, %body]

  %cond = icmp slt i32 %i, %n
  br i1 %cond, label %body, label %exit

body:
  %sum.next = add i32 %sum, %i
  %i.next = add i32 %i, 1
  br label %header

exit:
  call i32 @write(i32 %sum)
  ret i32 0
```

控制流如下：

```text
                 entry
                   │
                   ▼
          ┌───── header ◄─────────┐
          │  i = φ(0, i.next)     │
          │  sum = φ(0, sum.next) │
          │       i < n           │
          │        │              │
          │       true            │
        false      │              │
          │        ▼              │
          │       body            │
          │  sum.next = sum + i   │
          │  i.next = i + 1       │
          │        │              │
          │        └──────────────┘
          ▼
         exit
```

注意循环中的两个 Phi。

第一次循环从 `entry` 进入，因此 `i` 和 `sum` 都是 0。

之后每次循环从 `body` 返回，使用上一次迭代计算的新值。

这种表示方式将直接帮助 Day 3 识别归纳变量。

---

# 九、Mem2Reg 的具体实现算法

我计划采用经典的基于 Dominance Frontier 的 SSA 构造算法。

整体分为五步。

## 9.1 找出可以提升的变量

遍历所有 `alloca` 指令，筛选满足以下条件的对象：

- 局部整数变量或整数参数对应的栈槽。
- 地址只用于直接 `load` 和 `store`。
- 地址没有传递给其他函数。
- 地址没有被其他内存对象保存。
- 满足安全的分配位置和生命周期条件。

例如：

```llvm
%x = alloca i32
store i32 1, ptr %x
%v = load i32, ptr %x
```

可以提升。

第一天暂时不提升：

- 数组。
- 结构体。
- 全局变量。
- 地址逃逸的对象。

这些留到后面的专项优化处理。

## 9.2 找到所有定义位置

例如：

```c
int x = 0;

if (cond) {
    x = 10;
} else {
    x = 20;
}
```

变量 `x` 在三个基本块中被定义：

```text
DefBlocks(x) = {entry, then, else}
```

在原始 IR 中，通过寻找：

```llvm
store i32 ..., ptr %x
```

即可得到定义位置。

## 9.3 计算 Dominance Frontier

Dominance Frontier，简称 DF，通常翻译为支配边界。

直观地说，支配边界表示某个基本块的支配范围到达了哪些控制流汇合点。

```text
          A
         / \
        B   C
         \ /
          D
```

B 支配 D 的一个前驱 B，但并不严格支配 D。

因此：

```text
DF(B) = {D}
DF(C) = {D}
```

这意味着如果变量在 B 或 C 中被重新赋值，那么 D 可能需要一个 Phi 节点。

## 9.4 插入 Phi 节点

对每个能够提升的变量，从所有定义位置出发，计算迭代支配边界。

算法伪代码：

```text
worklist = 变量的所有定义块

while worklist 非空:
    block = worklist.pop()

    for next in DF(block):
        if next 尚未插入该变量的 Phi:
            插入 Phi

            if next 不是原定义块:
                worklist.push(next)
```

之后可以结合变量活跃性分析，减少无用 Phi 的生成。

## 9.5 SSA Rename

遍历支配树，为每个变量维护一个当前值栈。

例如：

```text
Stack(x) = [x0, x1, x2]
```

栈顶代表在当前位置可见的最新定义。

遍历过程中：

| 遇到的指令 | 处理方式 |
|---|---|
| `alloca x` | 记录为待删除对象 |
| `store v, x` | 将 v 压入 x 的值栈 |
| `load x` | 使用栈顶值替换该 Load |
| `phi x` | 将 Phi 结果压入值栈 |
| 基本块结束 | 为后继基本块的 Phi 添加输入 |
| 离开支配树节点 | 恢复进入前的值栈 |

其核心伪代码为：

```text
rename(block):
    保存各变量当前栈深度

    处理 block 中的 Phi

    for inst in block:
        if inst 是 Store:
            更新变量的当前值

        if inst 是 Load:
            将所有使用替换为变量当前值

    for successor in block.successors:
        填写 successor 的 Phi 输入

    for child in dominatorTree.children(block):
        rename(child)

    恢复各变量的值栈
```

对于可能未初始化的值，需要遵循 SPL 的语义规定。在无法确认语义的情况下，优先保留对应内存操作，避免擅自将其初始化为零。

最后删除被提升变量对应的 `alloca`、`load`、`store`，并清理冗余 Phi。

---

# 十、使用官方样例展示 Day 1 的预期结果

官方公开样例 [sample.spl](/home/asrie/compilers/project6/examples/sample.spl)：

```c
int main0() {
    int n = read();
    int x = read();
    int i = 0;
    int total = 0;

    while (i < n) {
        x = (x * 17 + i % 97) % 100003;
        total = (total + x) % 100003;
        i = i + 1;
    }

    write(total);
    return 0;
}
```

经过 Day 1 的 SSA 转换和简单条件化简后，预期可以获得如下形式的 IR：

```llvm
define i32 @main0() {
entry:
  %n = call i32 @read()
  %x.init = call i32 @read()

  br label %header

header:
  %i = phi i32 [0, %entry], [%i.next, %body]

  %x = phi i32 [%x.init, %entry],
               [%x.next, %body]

  %total = phi i32 [0, %entry],
                   [%total.next, %body]

  %cond = icmp slt i32 %i, %n

  br i1 %cond, label %body, label %exit

body:
  %t1 = mul i32 %x, 17
  %t2 = srem i32 %i, 97
  %t3 = add i32 %t1, %t2

  %x.next = srem i32 %t3, 100003

  %t4 = add i32 %total, %x.next
  %total.next = srem i32 %t4, 100003

  %i.next = add i32 %i, 1

  br label %header

exit:
  call i32 @write(i32 %total)
  ret i32 0
}
```

我们可以看到：

- `n` 在整个函数中只有一个定义。
- `i` 通过 Phi 表示不同循环迭代的值。
- `x` 通过 Phi 表示不同循环迭代的值。
- `total` 通过 Phi 表示不同循环迭代的值。
- 所有局部变量的 `alloca` 消失。
- 所有局部变量的 `load` 消失。
- 所有局部变量的 `store` 消失。

按当前翻译逻辑静态估算，每轮循环中，原始版本与预期版本的 IR 指令情况如下：

| 指令类型 | 当前版本 | Day 1 预期版本 |
|---|---:|---:|
| Load | 7 | 0 |
| Store | 3 | 0 |
| Phi | 0 | 3 |
| 乘法 | 1 | 1 |
| 加法 | 3 | 3 |
| 取模 | 3 | 3 |
| 比较及布尔转换 | 3 | 1 |
| 跳转 | 2 | 2 |
| 合计 | 22 | 13 |

这里包含循环头与循环体，具体数字需要在实际生成 IR 后确认。

这也体现了 Day 1 的价值。完成 SSA 转换后，剩下的性能瓶颈会更加清晰，例如该样例中的三次取模。

到了 Day 3，就可以专门研究如何降低这些取模操作的成本。

当然，IR 层面的访存消失并不意味着最终机器码中完全没有栈访存。Day 1 结束时也需要检查 Clang `-O0` 生成的汇编。

---

# 十一、Step 7：实现 IR 验证与输出

**预计耗时：1 小时**

## 11.1 IRPrinter

将内存中的结构化 IR 转换成符合 LLVM 规范的文本。

例如：

```java
IRModule module = ...;

String llvmIR = new IRPrinter().print(module);
```

它负责：

- 分配临时变量名称。
- 分配基本块名称。
- 输出结构体定义。
- 输出全局变量。
- 输出 Runtime 声明。
- 输出全部函数。
- 输出 Phi 节点。
- 输出 LLVM 类型及操作数。

统一输出还可以避免在优化时维护大量字符串名称。

## 11.2 IRVerifier

我非常建议实现自己的内部 IR 验证器。

每次执行优化 Pass 后，都可以进行检查。

```java
pass.run(module);

verifier.verify(module);
```

主要检查：

| 检查项 | 可能发现的问题 |
|---|---|
| 所有基本块均有终结指令 | 漏写跳转 |
| 终结指令位于基本块末尾 | 错误插入指令 |
| Phi 位于基本块开头 | Phi 排列错误 |
| Phi 输入对应所有前驱边 | 分支修改后遗漏更新 |
| Def-Use 双向一致 | 删除指令后残留引用 |
| SSA 支配关系合法 | 使用了尚未定义的值 |
| 指令类型合法 | 操作数类型不匹配 |
| CFG 前驱后继一致 | 错误维护控制流 |
| 指令属于正确的函数 | 内联或复制错误 |

Phi 的输入需要按照对应前驱边上的支配关系验证。

有了这些检查，后续调试能够快速定位是哪一个优化 Pass 引入了错误。

---

# 十二、Step 8：建立 PassManager

Day 1 虽然主要只实现 Mem2Reg，但我希望同时建立一个完整的优化管理框架。

```java
interface FunctionPass {

    String name();

    boolean run(Function function);
}
```

其中返回值表示本次优化是否修改了 IR。

例如：

```java
class Mem2Reg implements FunctionPass {

    @Override
    public String name() {
        return "Mem2Reg";
    }

    @Override
    public boolean run(Function function) {
        // SSA construction
        return changed;
    }
}
```

PassManager 的使用方式：

```java
PassManager pm = new PassManager();

pm.add(new Mem2Reg());
pm.add(new SCCP());
pm.add(new GVN());
pm.add(new DCE());

pm.run(module);
```

后续还可以支持：

```java
pm.repeatUntilStable(
    5,
    new SCCP(),
    new InstCombine(),
    new GVN(),
    new DCE()
);
```

此外，PassManager 需要管理分析结果失效问题。

例如，某项优化修改了基本块之间的跳转关系，原来的 CFG、支配树和循环分析结果都可能需要重新计算。

Day 1 可以先采取保守策略，在需要时重新计算相关分析，等后续确认编译耗时后再考虑缓存。

---

# 十三、Day 1 预计完成的文件

下面是第一天的实际开发范围。

```text
src/main/java/impl/
│
├── IRGenerator.java          [重构]
│
├── frontend/
│   ├── Lowering.java         [从原 IRGenerator 拆分]
│   ├── SymbolTable.java      [复用/调整]
│   ├── Symbol.java           [调整]
│   ├── FunctionSig.java      [复用]
│   └── Type.java             [复用/扩展]
│
├── ir/
│   ├── IRModule.java         [新增]
│   ├── Function.java         [新增]
│   ├── BasicBlock.java       [新增]
│   ├── Value.java            [新增]
│   ├── Use.java              [新增]
│   ├── ConstantInt.java      [新增]
│   ├── Instruction.java      [新增]
│   ├── PhiInst.java          [新增]
│   ├── IRBuilder.java        [重写]
│   ├── IRPrinter.java        [新增]
│   └── IRVerifier.java       [新增]
│
├── analysis/
│   ├── CFG.java              [新增]
│   ├── DominatorTree.java    [新增]
│   └── DominanceFrontier.java[新增]
│
└── opt/
    ├── FunctionPass.java     [新增]
    ├── PassManager.java      [新增]
    └── Mem2Reg.java          [新增]
```

本地测试工具放在独立目录中，不修改官方测试脚本，也不将测试工具混入最终提交包。

不要求严格按照上述文件数量实现，相关指令类可以适当合并。

---

# 十四、Day 1 的时间与提交节点

建议将第一天拆成六个可以独立验收的阶段。

| 阶段 | 工作 | 预计耗时 | 验收条件 |
|---|---|---:|---|
| M0 | 保存原始版本、建立测试基线 | 0.5–1h | 原始测试可重复运行 |
| M1 | 结构化 IR、Def-Use、Builder | 2–2.5h | 可以手动构造完整函数 |
| M2 | 重构 Lowering、IRPrinter | 1.5–2h | 未优化版本通过测试 |
| M3 | CFG、支配树、支配边界 | 1–1.5h | 控制流分析结果正确 |
| M4 | Mem2Reg、Phi、SSA Rename | 2–3h | 标量变量成功提升 |
| M5 | 验证、回归测试、性能分析 | 1–1.5h | 得到可靠的 V1 版本 |

预计总投入为 **8–11.5 小时**。

每个阶段完成后保留一个可回退的 Git 提交，尤其是 M2 和 M4。

M2 是非常重要的分界点。只有确认重写后的未优化编译器能够正确运行，才开始引入 Mem2Reg。这样后续出现错误时，可以快速区分是翻译问题还是优化问题。

---

# 十五、Day 1 的最终验收标准

### 必须完成

- [ ] 保存当前 Project 5 的可运行版本。
- [ ] 建立基础差分测试框架。
- [ ] 完成结构化 IR。
- [ ] 完成 Def-Use Chain。
- [ ] 完成 IRBuilder 和 IRPrinter。
- [ ] 完整保留当前 SPL 语言功能。
- [ ] 完成 CFG 构建。
- [ ] 完成支配树。
- [ ] 完成支配边界。
- [ ] 完成 Mem2Reg。
- [ ] 正确处理分支和循环中的 Phi。
- [ ] 通过 LLVM IR 验证。
- [ ] 通过官方公开测试。
- [ ] 通过新增的基础回归测试。
- [ ] 获得第一份优化前后性能报告。

### 时间充裕时完成

- [ ] 简单常量折叠。
- [ ] 简单代数化简。
- [ ] 条件表达式直接生成 `i1`。
- [ ] 冗余 Phi 消除。
- [ ] 基础死代码消除。
- [ ] 简单 CFG 化简。

### 留到 Day 2 以后

- GVN。
- 完整 SCCP。
- 函数内联。
- 别名分析。
- LICM。
- 除法与取模强度削弱。
- 循环展开。

---

**我认为 Day 1 最重要的成果是一个正确、易扩展、能够验证的 SSA 编译器。**

即使第一天结束时实际加速比只有 1.1x，甚至某些程序暂时没有加速，只要结构化 IR 和 SSA 转换完全正确，我们依然拥有继续冲击 2x–4x 的基础。

特别是 `-O0` 后端可能引入额外访存，第一天的性能测量也将帮助我们决定后续应该优先投入哪些优化。

目前仍然没有修改任何代码。