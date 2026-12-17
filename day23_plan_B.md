# B 的 Day 2–3 开发计划｜函数、内存与全局变量

**先判断哪些操作会改变程序状态，再决定能复用哪个值、能删哪次写入、能否改写调用。** 所有判断都由 B 自己完成。即使 A 尚未合并重复的 GEP、C 尚未清理死块，B 的变换也必须正确。

| 开工条件 | 具体任务 | 可以独立提交的结果 |
|---|---|---|
| 仅 Day 1 | 测试入口、调用图、函数摘要、别名判断、Load 转发、DSE、候选筛选 | 在含调用、同址实参的程序上逐项核对读写 |
| 拿到 C0 | 小型直线内联、全局标量提升 | 入口、返回点能正确插入指令 |
| 拿到 C1 | 尾递归、多块内联 | 只开 B 时 φ 与返回路径合法 |
| v3 汇合 | 检查访存与调用汇编，收取 A、C 的数据 | 20 项分类报告与可用 OJ 结果记录 |

本计划沿用 [三人分工](day23_team_plan.md)。第 1、2 节给出接口与独立入口，第 3–7 节实现 v2，第 8 节实现 v3。可先写第 6、7 节的候选分析，拿到公共接口再接改写。

## 1. 三人共用的约定

以下是从 Day 1 提交 `8bcd866` 出发的**拟定接口**。仓库现有 [IRGenerator](src/main/java/impl/IRGenerator.java) 只执行 `Lowering → Mem2Reg → IRPrinter`。现有 `Mem2Reg.run(IRModule)` 返回 `void`，`run(Function)` 返回 `boolean`。下面的新类、开关和测试目录由各自负责人建立。三人都能先在自己的检出目录直接编译 Day 1。

### 1.1 只约定入口，不要求先合入框架

下表包名以 `impl.opt.` 开头。每个对外变换是独立的 `public final` 类，有公开无参构造器和实例方法 `public boolean run(impl.ir.IRModule module)`。分析类留在负责人包内，其他人不导入。A 可以在流水线内部使用方法引用，无需其他人实现新接口。

| 负责人和开关 | 包名后缀 | 组内调用顺序 |
|---|---|---|
| A · `scalar` | `scalar` | `SCCP → InstCombine → GVN` |
| B · `call` | `call` | `TailRecursion → Inliner` |
| B · `memory` | `memory` | `LoadElimination → DSE` |
| C · `cfg` | `cfg` | `SimplifyCFG → DCE` |
| B · `global` | `memory` | `GlobalPromotion` |
| C · `loop` | `loop` | `LoopCanonicalize → LICM → LoopStrengthReduce → LoopUnroll` |
| A · `arith` | `arith` | `ArithmeticLowering`，内部按需计算范围 |

- **输入**为同一个可修改模块。跳过函数声明。Mem2Reg 只提升部分入口整数槽，仍可能有数组、结构体、局部槽、不可达块和平行边。
- **输出**为实际是否改写 IR。只分析、匹配失败、重复运行无变化都返回 `false`。每次返回都要能打印和验证，不能留下缺终结指令的块或不完整的 φ 等下一组修复。
- **失效**由修改者负责。禁止跨变换复用旧 CFG、支配树、循环、值表或调用摘要。遍历时若要删除，先取 `List.copyOf(...)` 快照。替换前检查类型、作用域、支配关系，再调用 `replaceAllUsesWith` 和 `eraseFromParent`。
- **边界**由 A 独自修改 `IRGenerator.java` 和 `impl.opt.Pipeline`。B、C 不依赖 Pipeline，A 只引用已合入的类。各自分支无需创建同名空实现。新增枚举值应有保守处理分支，无法识别的指令保留，克隆不支持时在改图前退出。

```text
v2   Mem2Reg → scalar → cfg → call → scalar → memory → cfg
v3   继续 global → loop → arith → scalar → cfg → IRPrinter
```

开关建议用 JVM 属性 `-Dspl.opt=scalar,cfg`，只筛选上面固定顺序中的组，重复出现的组都参与。`none` 只执行 Day 1，属性缺省执行当前已验证的默认组合。`-D` 放在 `Main` 前。只在 A 合入相应组后使用开关，个人测试入口始终可绕过它。

### 1.2 C 先发两个小提交

```java
// C0 · 在原类中新增或公开
public CFGraph(Function function)                         // impl.analysis.CFGraph
public void positionBefore(Instruction anchor)           // impl.ir.IRBuilder
// C0 · 以下静态方法属于新增的 impl.ir.IREditor
public static void moveBefore(Instruction inst, Instruction anchor)
// C1 · 仍在 impl.ir.IREditor
public static BasicBlock splitBefore(Instruction at, String hint)
public static void redirectEdge(BasicBlock from, int slot, BasicBlock to,
                                Map<PhiInst, Value> incoming)
public static boolean deleteUnreachable(Function function)
```

| 操作 | 调用双方应得到的结果 |
|---|---|
| `positionBefore` | 锚点是本函数内仍存活的非 φ 指令，可以是终结指令。随后创建的普通指令按调用顺序插到它之前。`positionAtEnd` 清除锚点，φ 仍走块首规则 |
| `moveBefore` | 同函数内移动一条非 φ、非终结指令，保持对象和 Use，更新 parent。调用方证明移动安全和支配关系 |
| `splitBefore` | 从非 φ 的 `at` 起连同原终结指令移到返回的新块。旧块以无条件跳转到新块结束。原后继 φ 中所有相应前驱换为新块，值不变 |
| `redirectEdge` | slot 为 `Branch.targets()` 下标，无条件或真边为 0，假边为 1。只重定向一条边。删旧目标对应的一份 φ 输入，按 map 给新目标每个 φ 补一份。无 φ 传 `Map.of()`。相同目标不操作 |
| `deleteUnreachable` | 根据当前入口重新求可达性，成批断开死块引用并清理幸存块 φ，返回是否实际删除了块 |

平行边按条计数，同一个前驱到同一目标的重复 φ 输入必须等值。所有操作先检查再修改。改边后重新取终结指令，不能假定旧 Branch 对象仍有效。单次编辑可能是复合变换的一步，调用方负责在变换返回前补全 SSA。

C0 修改 `analysis/CFGraph.java` 和必要的 `ir/` 文件。C1 只在编辑工具、块和函数等文件中扩展，C0 后 `ir/Instruction.java` 与 `ir/IRBuilder.java` 的算术扩展由 A 负责。B 不改底层 IR。C0、C1 按顺序单独发布，不夹带优化器。A 只需 C0，B 做直线内联和全局提升需 C0，多块内联和 B 的尾递归方案再取 C1。在公共接口合入前，先完成开头表格中仅依赖 Day 1 的工作。

## 2. 第一次独立运行

在项目根目录操作。测试类与其他成员分包，编译产物也分开。下面的 Java 和 SPL 是可直接保存的文件。先用空的 `optimize` 跑一遍，排除解析、链接与环境问题。随后只替换 `return false;` 那一行，逐个验证自己的变换。

### 2.1 保存为 `src/test/java/impl/probe/b/EmitB.java`

```java
package impl.probe.b;

import generated.SplLexer;
import generated.Splc;
import impl.Lowering;
import impl.analysis.Mem2Reg;
import impl.ir.IRModule;
import impl.ir.IRPrinter;
import org.antlr.v4.runtime.*;
import java.nio.file.Path;

public final class EmitB {
    private static boolean optimize(IRModule m) {
        return false; // 环境检查通过后改为调用自己的 Pass
    }

    public static void main(String[] args) throws Exception {
        var lexer = new SplLexer(CharStreams.fromPath(Path.of(args[1])));
        var parser = new Splc(new CommonTokenStream(lexer));
        parser.setErrorHandler(new BailErrorStrategy());
        var m = new Lowering().lower(parser.program());
        new Mem2Reg().run(m);
        if (args[0].equals("after")) {
            boolean changed = optimize(m);
            System.err.println("changed=" + changed);
            if (Boolean.getBoolean("expectChange") && !changed)
                throw new AssertionError("expected a rewrite");
        } else if (!args[0].equals("before")) {
            throw new IllegalArgumentException("before or after");
        }
        System.out.print(new IRPrinter().print(m));
    }
}
```

### 2.2 保存为 `src/test/resources/b/smoke.spl`

```c
int g;
int inc(int x) { return x + 1; }
int sum(int n, int acc) {
    if (n <= 0) { return acc; }
    return sum(n - 1, acc + n);
}
int main0() {
    int a[2];
    a[0] = read();
    g = a[0];
    write(inc(g));
    write(sum(4, g));
    return 0;
}
```

### 2.3 先验证输出，再证明优化确实发生

```bash
set -eu
make build
out=target/probe-b
mkdir -p "$out"
cp0=target/project.jar:libs/antlr-4.13.2-complete.jar
javac --release 17 -encoding UTF-8 -cp "$cp0" -d "$out" \
  src/test/java/impl/probe/b/EmitB.java
printf '%b' '7\n' > "$out/in"
printf '%b' '8\n17\n' > "$out/expected"
for mode in before after; do
  java -ea -cp "$out:$cp0" impl.probe.b.EmitB "$mode" \
    src/test/resources/b/smoke.spl > "$out/$mode.ll"
  opt-19 -passes=verify -disable-output "$out/$mode.ll"
  clang-19 -O0 "$out/$mode.ll" runtime/runtime.c -o "$out/$mode"
  timeout 5s "$out/$mode" < "$out/in" > "$out/$mode.txt"
  cmp "$out/expected" "$out/$mode.txt"
done
cmp "$out/before.txt" "$out/after.txt"
clang-19 -O0 -S "$out/after.ll" -o "$out/after.s"
```

第一轮 `changed=false` 是预期结果。实现首个变换后，将 optimize 中的返回语句改为 `return new impl.opt.memory.LoadElimination().run(m);`，把命令中的 `java -ea` 改为 `java -ea -DexpectChange=true` 重新跑正例。用 `diff -u "$out/before.ll" "$out/after.ll"` 查看差异，存在差异时 diff 返回 1。反例关闭该属性，针对应保留的具体指令做断言。

先检查写入 a[0] 后的读被转发。随后单开内联检查 main0 中 inc 调用消失，单开尾递归检查 sum 内没有自调用。

`make build` 不会编译 `src/test`，`make test` 也不会自动运行个人 Pass。合并前可用同一个入口导出 `examples/sample.spl`，输入改为 `examples/sample.stdin`，与 `examples/sample.stdout` 比较。多人共用机器时用独立检出目录，避免同时执行 make 重建同一个 target。

## 3. Day 2 · 读懂现有 IR 并划定修改范围

```text
src/main/java/impl/opt/
  call/
    CallGraph.java           调用点、调用者、递归分量
    SideEffectAnalysis.java  全局与参数读写摘要
    InlinePlan.java          预检、规模估算、候选列表
    Inliner.java             复制与返回值汇合
    TailRecursion.java       入口拆分、参数 φ、回边
  memory/
    AddressKey.java          基址与带类型的下标路径
    AliasAnalysis.java       MustAlias / NoAlias / MayAlias
    LoadElimination.java     转发与重复读消除
    DSE.java                 删除被覆盖的写
    GlobalPromotion.java     全局标量局部化并复用 Mem2Reg
src/test/java/impl/probe/b/
  EmitB.java  EffectsTest.java  MemoryTest.java
  InlinerTest.java  TailTest.java  GlobalTest.java
```

文件可合并。`call` 与 `memory` 是两个 Java 包，跨包使用的查询接口及返回类型需要公开。保持依赖单向，例如在 call 内定义只读的摘要与指针来源描述，memory 调用它们，call 不导入 memory 的变换。

先看 [Lowering](src/main/java/impl/Lowering.java) 的 declareFunction、emitAddress 和 emitCall，然后在第 2 节生成的 before.ll 中定位下面的片段。

```llvm
%a = alloca [2 x i32]
%p = getelementptr [2 x i32], ptr %a, i32 0, i32 0
%x = call i32 @read()
store i32 %x, ptr %p
%q = getelementptr [2 x i32], ptr %a, i32 0, i32 0
%y = load i32, ptr %q
store i32 %y, ptr @g
```

p、q 是不同对象，访问的是同一元素。实参传数组时使用 ptr，结构体可能按值传递。访存操作不能只看返回类型，因为 Store 返回 void，所有地址都是不透明 ptr。

| IR 形状 | 应读取的信息 |
|---|---|
| LOAD | `operand(0)` 是地址，`type()` 是读出类型 |
| STORE | `operand(0)` 是值，`operand(1)` 是地址 |
| GEP | `Instruction.Gep.sourceType()`、基址 operand 0、其余有序下标 |
| CALL | `Instruction.Call.callee()` 是函数对象，普通 operands 从实参 0 开始 |
| 全局变量 | `GlobalVariable.storedType()` 才是被存储类型 |
| 返回 | `RET` 终结指令，i32 返回值通常在 operand 0 |

## 4. Day 2 · 函数副作用分析

### 4.1 从一个跨函数写入开始

```c
int g;
int bump(int a[2]) {
    a[0] = a[0] + 1;
    g = g + 2;
    return 0;
}
int relay(int b[2]) { return bump(b); }
int main0() {
    int x[2];
    x[0] = 3;
    relay(x);
    write(x[0]);
    write(g);
    return 0;
}
```

bump 直接读写数组参数 0 和全局 g。relay 的函数体里只有一条调用，也必须传播相同效果。到了 main0，形参 0 映射到本地 x，调用点会使 x 的缓存失效。正确输出是 4 和 2。

### 4.2 为每个函数建摘要

```java
// 描述一次分析的只读结果，集合在发布前复制
record Effects(Set<GlobalVariable> reads, Set<GlobalVariable> writes,
               Set<Integer> readArgs, Set<Integer> writtenArgs,
               boolean io, boolean unknownMemory,
               boolean recursive, boolean mayNotReturn) {}
```

建议提供 `SideEffectAnalysis.analyze(IRModule)` 返回只读快照。`effectsOf(Function)` 描述函数边界，`atCall(Instruction.Call)` 将形参映射到实际地址根。分析不调用 B 的优化。A 的 GVN 不复用调用，C 的 DCE 保留调用，所以双方都不用等待这份摘要。

**第一遍，记录直接作用。** 遍历所有函数和块，收集每个 CALL 及反向调用者。沿 GEP 的基址回溯到全局、参数、当前函数的局部分配，或未知对象。只读写本地且未逃逸的槽可不记入对外摘要。遇到来源不明的指针、存储指针或无法解析的派生链，设置 unknownMemory。先包含不可达块，最多损失优化机会。

**第二遍，区分声明。** [Runtime](runtime/runtime.c) 中 read、write 操作外部 I/O，保留执行次数和顺序。`__spl_pow` 只对整数运算，仍按调用处理。未识别声明按可能读写未知内存、可能有副作用和可能不返回处理。不能把 `function.isDeclaration()` 理解为“空函数”。

**第三遍，递归与终止。** 用强连通分量或从每个函数检查能否经非空路径回到自身。自环与互递归分量均标记递归。仅调用递归函数不使调用者自身成为递归函数。对循环、递归和未知调用先置 mayNotReturn，若无法证明终止就保持保守。没有写操作不足以证明调用可删。

### 4.3 在调用图上迭代

```text
初始化每个函数的摘要为自身的直接作用
所有有定义的函数入队
取出调用者 F
    对 F 的每个调用点 F → G
        合并 G 的全局读写、I/O、未知内存与可能不返回
        对 G 指出的每个数组形参 k
            在当前调用点回溯 operand(k) 的基址
            对应 F 的参数 j → 记录 F 的参数 j
            对应全局对象 → 记录该全局
            对应本地对象 → 在调用点失效，不向 F 的调用者泄漏
            对应不明对象 → 设为未知内存
    如果 F 摘要增加，重新调度 F 的所有调用者
```

集合只增长，布尔量只从可证明状态转向保守状态，处理到队列为空。调用摘要不能跨内联、尾递归改图或全局提升继续沿用。最简单的方案是在每个使用摘要的公开 Pass 入口重新分析，内部改了调用图就重算或停止当前批次。

### 4.4 验收

为 bump、relay、main0 直接断言集合内容，再把 relay 改成 `int relay(int b[2], int a[2]) { return bump(a); }`，调用处改为 `relay(x, x)`，检查 relay 摘要写的是索引 1。补一对互相调用的函数，只跑分析，要求队列终止且递归标记准确。检查调用链末端的 write 能传播到最外层。

## 5. Day 2 · 在同一块里安全地复用内存

### 5.1 先把地址相等和地址互斥分开

初版只优化 i32 的精确读写。构造 `(root, steps, accessType)`，steps 的每层保存 GEP 的 sourceType 和所有下标。常量用类型和位值，其他下标依赖 SSA 身份。相同 SSA 下标在同一段顺序执行的代码里代表同一值。不要把该结论跨循环的不同动态迭代使用。

| 两个访问 | 关系 | 理由 |
|---|---|---|
| 同一个地址对象，或根及完整路径逐项相同，访问同宽 | MustAlias | 可转发 |
| 两个不同局部 alloca，或不同的全局对象 | NoAlias | 独立分配，前提是访问各自对象内的合法位置 |
| 同一结构体的不同字段或同一数组内已证明不相交的常量元素 | NoAlias | 需确认布局和访问宽度 |
| 两个数组形参，相同基址的未知 i 与 j，形参与全局 | MayAlias | 调用者可能传入同一对象 |
| 整体结构体与它的字段，或不支持的类型 | MayAlias | 可能部分重叠，先当作屏障 |

无法判断时使用 MayAlias。不同的 GEP 对象、不同变量名、不同下标表达式均不能证明 NoAlias。局部地址传进调用以后，要按实参映射失效。不要依赖 A 把地址合并成同一对象。

### 5.2 LoadElimination，前向扫描

每进入一个块清空 available，记录“该精确地址的当前值”。第一版不做跨块汇合，直接在块内验证。

```text
store v → p
    删除所有与本次写可能重叠的 available 项
    若 p 是支持的精确位置，登记 available[p] = v
load p
    找到同型 MustAlias 的条目 → 替换 load 的使用，再删除 load
    否则在读取受支持时登记 available[p] = 本条 load
call f(args)
    用调用点摘要清除可能被写的项
    若副作用或指针来源不明就清空
其他不支持的内存操作
    清空
```

`store → load` 和 `load → load` 可以共用一张表。写入覆盖旧值，读取通常不破坏已知值。替换前确认提供值在同块更早定义或支配本块。遍历快照时，当替换改变后面 GEP 下标时，现算后续地址键。若已登记的键可能过期，先清空表。

### 5.3 DSE，反向扫描

考虑 `store 1,p → load q → store 2,p`。只要 q 可能等于 p，删除第一次写就可能改变可观察值。即使可证明后面有一次写，也必须检查两次写之间的读取。

从块末向前维护集合 covered，其中每个元素表示“沿当前直线路径在下一次被观察前必定发生的完整覆盖写”。

```text
load q       移除所有与 q 可能相交的 covered 项
call         初版清空，避免跨读取、异常退出或未知调用删写
store v,p    被同宽 MustAlias 覆盖 → 删当前较早的 store
             否则若为可追踪完整写 → 将 p 登记到 covered
其他屏障     清空
```

块末集合初始为空。最后一次对全局或参数的写不能因为本块没有读而删除。未知访问宽度、聚合写、无法证明能越过的指令都可以保守清空。先独立测 DSE，再跑 LoadElimination → DSE，避免前一个 Pass 消掉读以后掩盖 DSE 自己的问题。

### 5.4 最重要的反例

```c
int update(int a[2], int b[2]) {
    a[0] = 1;
    int x = b[0];
    a[0] = 2;
    return x;
}
int main0() {
    int a[2];
    int b[2];
    b[0] = 9;
    write(update(a, a));
    write(update(a, b));
    write(a[0]);
    return 0;
}
```

输出必须依次为 1、9、2。内联关闭时第一次写要保留。再加 `a[0]=1; a[0]=2; write(a[0]);` 的直线正例，第一条写可删，读可变成 2。用 [aggregates.spl](local-baseline/cases/aggregates.spl) 输入 4，输出依次应为 17、12、22。

## 6. Day 2 · 直接尾递归消除

### 6.1 先在 Day 1 上实现匹配

选第 2 节的 sum。只接受最后两条为直接调用自身和返回该调用结果、调用结果只有这个用途、签名匹配的块。第一版仅处理 i32 参数和返回值，无剩余 alloca，无未处理的入口 φ、互递归或依赖当前栈帧的地址。把 `return n + sum(n-1)` 留给负例。

```text
改写前                            改写后
entry(n,acc)                      entry(n,acc)
    ↓                                  ↓
    判断 n <= 0                    header(nφ,accφ) ◄──┐
    ├─ 是 → ret acc                  ├─ 是 → ret accφ │
    └─ 否 → call sum → ret           └─ 否 → 计算新参数 ┘
```

### 6.2 C1 到位后按这个顺序改图

1. 收集所有尾调用点、原参数的 Use 快照和入口第一条非 φ 指令。预检所有候选及入口约束，失败时不改图。
2. `splitBefore(first, "tail.header")` 得到循环头。保留原 entry 及其到 header 的跳转，不能直接让回边指向函数 entry。
3. 在 header 用 `createPhi(I32)` 为每个形参建 φ。只对步骤 1 记录的原有使用执行 `use.user().setOperand(use.index(), phi)`。再填 `[原始参数, entry]`，避免初始化输入被误换成 φ 自己。
4. 每个尾调用点先读取更新后的全部实参并保存到列表。确认 call 与 ret 当前的 parent。删除 ret 后删除无使用者的 call，原块尾补 `br header`，给每个参数 φ 加上同一前驱的一份实参。
5. 遍历全部返回块，基础返回保留。旧入口无前驱，header 的每个 φ 恰有入口加所有回边对应的输入。重新计算调用图。

```llvm
entry:
  br label %header
header:
  %i = phi i32 [ %n, %entry ], [ %next, %step ]
  %s = phi i32 [ %acc, %entry ], [ %total, %step ]
  %done = icmp sle i32 %i, 0
  br i1 %done, label %base, label %step
base:
  ret i32 %s
step:
  %next = sub i32 %i, 1
  %total = add i32 %s, %i
  br label %header
```

### 6.3 避免参数交换被串行赋值破坏

```c
int swap(int n, int a, int b) {
    if (n <= 0) { return a * 10 + b; }
    return swap(n - 1, b, a);
}
int main0() {
    write(swap(1, 2, 7));
    write(swap(2, 2, 7));
    return 0;
}
```

结果应为 72 和 27。检查第二、三参数 φ 的回边交叉引用。用 [effects.spl](local-baseline/cases/effects.spl) 中的非尾递归 sum 确认它没有被误改。此阶段不需要 LoopInfo 或 LICM。

## 7. Day 2 · 函数内联，先直线后多块

### 7.1 建计划时不修改 IR

遍历 CALL 快照。跳过声明、递归分量、当前函数自身、未知 opcode、残留 alloca、暂不支持的聚合传值和不可控规模的候选。先接受 i32 单返回的短函数。可以试用每个被调函数不超过 24 条指令、每个调用者净增长不超过 80 条、仅处理本轮原有调用点的初值。它们只是可测量的预算，不能按函数名或样例识别。

在计划中列出所有需克隆的块、指令、φ、出口和操作数来源。遇到拆分后不安全的候选，在调用 splitBefore 前退出。若同一批中被调函数已经改变，执行前再检查一次。首版多块只支持可达的无环 CFG，检测到无法处理的回边就跳过。

### 7.2 直线版本只需要 C0

```llvm
; 被调函数
define i32 @inc(i32 %x) {
entry:
  %y = add i32 %x, 1
  ret i32 %y
}
; 调用者中的片段
%r = call i32 @inc(i32 %v)
%t = mul i32 %r, 2
```

用 `new IRBuilder(caller)` 并指定 `positionBefore(call)`。建立 `Map<Value,Value>`，填入 `callee.parameters().get(i) → call.operand(i)`。顺序把每条非 RET 指令的操作数映射到调用者，复制指令并登记结果。返回值可能是参数、常量或指令，统一用 mapValue 取得。最后用新值替换 r 并删除 call。

即使形参使用两次，调用点实参也只求值一次。`twice(read())` 应保留一个 read 并复用同一个返回值。禁止复用旧函数里的 Instruction 或 Parameter 对象，[Instruction.checkScope](src/main/java/impl/ir/Instruction.java) 会拒绝跨函数引用。

### 7.3 多出口版本再取 C1

```text
原调用点  P [前缀, call, 后缀, br S]

拆分后    P [前缀, br K] → K [call, 后缀, br S]

接入后    P → entry'
                   ├─ R1' ─────┐
                   └─ R2' ─────┴→ K [φ, 后缀, br S]
```

1. `K = splitBefore(call, "inline.cont")`，P 为拆分前保存的 parent。S 的 φ 已由 C1 把来自 P 的输入迁到 K，B 不要再改一遍。
2. 为被调函数的每个块在 caller 中 `addBlock`，建立 blockMap。先为所有旧 φ 创建空壳，登记 valueMap。用支配顺序或拓扑序复制普通指令，操作数逐一重映射。
3. 比较保留 predicate，GEP 保留 sourceType、基址、下标顺序，调用保留 callee，分支按原真、假顺序映射。被调函数的参数按实参映射，模块内全局和常量可共享。全部结果存在后再补克隆 φ 的输入。
4. 把每条 RET 改为到 K 的无条件跳转，记录 `(新返回块, 映射后的返回值)`。旧 P 暂时仍指向 K。用 `redirectEdge(P, 0, clonedEntry, Map.of())` 接入无入口 φ 的克隆图。此时 K 的前驱只剩各返回块。
5. 多出口在 K 块首新建 φ 并逐一补输入。单出口若返回值支配 K，可直接使用。替换 call 并删除。复核 K、S 及克隆中每个 φ 的边和类型。

```c
int choose(int x) {
    if (x > 0) { return x + 2; }
    return 7 - x;
}
int main0() {
    int x = read();
    write(3 * choose(x) + 1);
    return 0;
}
```

输入 4 和 -2 应得到 19 和 28。断言 main0 无到 choose 的 CALL，后缀乘加只执行一次，合流 φ 有两条输入。另测 `if (...) { return ...; } else { return ...; }` 可能因 Lowering 生成不可达汇合块。未支持时完整跳过，不依赖 C 先删死块。

### 7.4 独立和组合都要测

先分别运行 TailRecursion、Inliner、LoadElimination、DSE，再顺序运行。调用图或摘要在前两项后重建。检查内联后出现的同址实参仍按 MayAlias 或 MustAlias 正确失效。测试只需在 EmitB 的 optimize 里显式调用自己的类，`changed |= ...` 确保全部执行。

## 8. Day 3 · 全局变量提升，复用现有 Mem2Reg

### 8.1 为什么按函数提升

```c
int total;
int addTo(int n) {
    int i = 0;
    while (i < n) {
        total = total + i;
        i = i + 1;
    }
    return total;
}
int main0() {
    total = 5;
    write(addTo(4));
    write(total);
    write(addTo(0));
    return 0;
}
```

结果依次为 11、11、11。若整个函数执行过程中只有本函数直接读写 total，可以在入口读一次，循环中使用 SSA，所有正常返回点写回。无需知道循环结构，也无需 C 先提供 preheader。

### 8.2 资格检查

按 `(Function,GlobalVariable)` 建候选。只接受 storedType 为 I32、地址未逃逸、函数内仅直接 load/store、可证明没有通过形参或别名间接访问该对象的情形。第一版可拒绝所有带指针形参、残留未知调用、递归、全局地址派生或可能重入的函数。若使用摘要放宽条件，读这个全局的调用和写它的调用都要排除。收益不足时保留原 IR。

特别注意 `g.uses()` 覆盖整个模块。先只收集 `use.user().parent().function() == f` 的原始 Use 快照，禁止对 g 做全模块 replaceAllUsesWith。其他函数必须继续看到原全局。

### 8.3 实现顺序

```text
原始 uses 快照和全部返回点就绪
        ↓
在入口第一条普通指令或 terminator 前建 slot = alloca i32
initial = load g
store initial → slot
        ↓
只把快照里的地址操作数改成 slot
        ↓
在每条 ret 前依次插入
    last = load slot
    store last → g
        ↓
new Mem2Reg().run(function)
```

初版跳过含不可达相关访问、不可达返回点和会阻止提升的 φ 前驱的候选。入口读和返回点写回必须落在快照之外。若只读可直接用入口值替换读，不产生写回。所有路径先初始化 slot，零次循环也能写回原值。生成入口写和返回读后，`Mem2Reg.run(function)` 的布尔值只能说明至少一个槽被提升，还需直接检查目标 slot 是否已消失。若 slot 仍在，标记该形状收益失败，改善预检或关闭该规则，不把新增槽算作成功。

### 8.4 三组必须保留正确性的输入

| 情形 | 应看到什么 |
|---|---|
| `g=1; observe(); g=2;`，observe 内 write(g) | 屏幕输出 1，不得把第一次写推迟到返回 |
| `g=1; bump(); return g;`，bump 改 g | 返回的是调用后的值，不能缓存旧值 |
| if 两边提前返回，各自写 g | 调用者读到对应分支的值，两条返回路径都写回 |

检查 addTo 的循环体不再有对 total 的 load/store，入口一次读与每个返回点一次写允许保留。与 C 合入后，若循环分析没有识别成功，这项优化仍要单独生效。

## 9. 交付给另外两人的测试数据

每项性能测试单独建 `local-baseline/bench/b/<id>/`，文件名统一为 `program.spl`、`reference.c`、`input.txt`、`expected.txt`。保留末尾换行。参考 C 声明 `int read(void); int write(int);`，定义 `int main0(void)`，链接仓库 Runtime。用明确的输入范围避免 C 有符号溢出，必要时显式使用无符号运算保持低 32 位。先算小输入的手工答案，再用独立参考校验大输入。把 I/O 放到热点循环外。

| 日期 | id | 设计与验收重点 |
|---|---|---|
| Day 2 | `small_chain` | 多次调用短函数链，最终结果依赖每次返回值，观察 call 数量 |
| Day 2 | `tail_sum` | 多次中等深度尾递归，限制深度让原始版可跑，涵盖零次递归 |
| Day 2 | `store_forward` | 动态下标写后立即读、同址覆盖，检查读写次数 |
| Day 3 | `global_acc` | 多次调用函数修改全局量，返回后也读全局 |
| Day 3 | `array_alias` | 同一函数交替传入同址与异址实参，保留观察点 |
| Day 3 | `recursive_search` | 带回溯和状态恢复的非尾递归，验证不被误改 |
| Day 3 | `struct_fields` | 同一结构体内不同字段读写，重复读取与整体结果比对 |

C 新建本地 `local-baseline/bench.py`，读取上述目录并计入公开样例。Day 2 三人各 3 项加公开样例共 10 项，Day 3 再加 10 项。C 汇总 v2，B 汇总 v3。A 负责提供已接入的候选 JAR。约定从根目录执行下面的命令，第三行需等新脚本合入。

```bash
make test
python3 -B local-baseline/run.py --candidate target/project.jar
python3 -B local-baseline/bench.py --candidate target/project.jar --json target/bench.json
```

[现有脚本](local-baseline/README.md) 对三个额外程序做正确性回归，只给公开样例计时。新检出目录若缺 `local-baseline/artifacts/`，按该 README 从 `94fb30f` 重建原始快照。个人测试不需要该快照。新增报告约定顶层 `cases` 数组，每行有 `id, correct, c_ms, original_ms, candidate_ms, speedup, runs`，时间为平均 CPU 毫秒，`speedup = c_ms / candidate_ms`。错误行保留失败信息，耗时和比值填 `null`。报告同时记录提交、开关、CPU 核心和轮数。

性能对比用同一核心、Clang 19 `-O0`、预热后每版 10 轮，C 与候选交替先后，每次核对输出。原始 SPL 另作对照。个人验收关注“变换触发、反例保留、输出正确”，默认启用再看机器码与多轮时间。遵循 [项目要求](project6.pdf)，不改官方固定文件，不借用 LLVM 优化 Pass。

## 10. v3 汇总与个人交付

### 10.1 先分清内联和访存收益

从 EmitB 取 before 与 after 汇编，分别查看 `main0` 和被调函数，避免“函数定义仍在”被误判成“调用仍在”。检查 call、函数序言栈空间、数组访问、全局符号引用。若调用减少但变慢，比较关闭内联后同一输入的时间和代码体积。若读写减少但溢出到栈上，保留小规模的方案。传给 A 的建议需包含测试用例和关闭哪一组后得到的差值。

### 10.2 合并后的报告

建议将个人汇总放到 `local-baseline/reports/v3.md`。只读取 C 的 JSON。先核对 20 行 id 唯一、输入输出均通过、报告中的 JAR 对应 A 给出的提交号和开关。若测试框架尚未合入，先用第 2 节单独交付 7 项正确性结果，把尚未计时的条目标为待测。

| 类别 | 代表用例 | C / 原始 SPL / v3 平均 CPU ms | 相对 C 倍率 | 关闭该组的变化 | 结论 |
|---|---|---|---|---|---|
| 函数调用 | small_chain | 待测 | 待测 | call 组 | 待测 |
| 内存 | array_alias | 待测 | 待测 | memory 组 | 待测 |
| 全局状态 | global_acc | 待测 | 待测 | global 组 | 待测 |

将 A、C 的算术、控制流和循环结果按同样格式补齐。分类统计可用各程序加速比的几何平均，并同时保留单项回退。若已有 OJ 结果，另列同一次提交五项加速比与提交号。未获得 OJ 数据时明确留空，不用本地数据代替。

### 10.3 提交节点

| 节点 | 原预算 | 退出条件 |
|---|---:|---|
| B1 | 1 h | 直接和传递副作用、递归分量及参数映射测试通过 |
| B2 | 1.5 h | 转发、冗余 Load、DSE 均有正例和别名反例 |
| B3 | 1 h | 尾递归参数交换通过，非尾递归仍存在 |
| B4 | 2 h | 直线与多出口内联通过，未支持候选原样保留 |
| B5 | 0.5 h | 3 项基准、B 组单独运行结果交 C |
| B6 | 1 h | 函数级全局提升，零次循环与多返回可观察结果正确 |
| B7 | 1 h | 另 4 项基准，调用和访存汇编分析及分类报告 |

原计划共 8 小时，未单列基准编写、复杂克隆与联调。若 C1 还未到，先做 B4 的直线内联和 B6 的安全性判定。多块克隆未验证时只开放已经通过测试的候选类型。

- [ ] 单开 B 时测试不引用 A 或 C 的优化类，所有依赖只到 Day 1 和 C0/C1 公共 IR 接口。
- [ ] 同址实参、跨调用读写、递归参数交换、实参只求值一次、多出口和全局写回均有断言。
- [ ] 每个返回点前后的 φ、作用域、调用点和 Def-Use 正确。未支持的函数不能留下半个克隆图。
- [ ] 给 A 列明三个组的默认建议，给 C 的七项基准具备全部四个文件，交付 v3 分类报告。
