# A 的 Day 2–3 开发计划｜标量、整数算术与流水线

**先让一个常量沿分支传到 write，再消掉重复表达式，最后处理热点除法。** A 对 SSA 值负责，B 决定内存里的值能否复用，C 负责增删控制流边。A 在 Pass 之间只传 IR，独自维护 [编译入口](src/main/java/impl/IRGenerator.java)。

| 开工条件 | 可以独立完成 | 本阶段要留的证据 |
|---|---|---|
| 仅 Day 1 | 测试入口、SCCP、原地化简、GVN 表达式键、范围及算术的纯 Java 测试 | 同一程序两份合法 IR，常量分支的计算变成常量 |
| 拿到 C0 | 支配树遍历、需要插入指令的化简和算术改写 | GVN 不越过支配边界，带符号商余与参考一致 |
| B、C 的任一组已合入 | 注册相应组，回归开关组合 | 关闭该组时仍可构建和运行，其余组无需改代码 |

本计划按 [三人分工](day23_team_plan.md) 展开。第 1、2 节可以直接用于第一次联调，第 3–6 节对应 v2，第 7–8 节对应 v3。下文算法片段为设计草图。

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

### 2.1 保存为 `src/test/java/impl/probe/a/EmitA.java`

```java
package impl.probe.a;

import generated.SplLexer;
import generated.Splc;
import impl.Lowering;
import impl.analysis.Mem2Reg;
import impl.ir.IRModule;
import impl.ir.IRPrinter;
import org.antlr.v4.runtime.*;
import java.nio.file.Path;

public final class EmitA {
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

### 2.2 保存为 `src/test/resources/a/smoke.spl`

```c
int main0() {
    int n = read();
    int y;
    if (3 * 10 > 20) { y = 30; } else { y = n; }
    write(y + 2);
    write(n * 3 + 3 * n);
    write(n % 8);
    return 0;
}
```

### 2.3 先验证输出，再证明优化确实发生

```bash
set -eu
make build
out=target/probe-a
mkdir -p "$out"
cp0=target/project.jar:libs/antlr-4.13.2-complete.jar
javac --release 17 -encoding UTF-8 -cp "$cp0" -d "$out" \
  src/test/java/impl/probe/a/EmitA.java
printf '%b' '-13\n' > "$out/in"
printf '%b' '32\n-78\n-5\n' > "$out/expected"
for mode in before after; do
  java -ea -cp "$out:$cp0" impl.probe.a.EmitA "$mode" \
    src/test/resources/a/smoke.spl > "$out/$mode.ll"
  opt-19 -passes=verify -disable-output "$out/$mode.ll"
  clang-19 -O0 "$out/$mode.ll" runtime/runtime.c -o "$out/$mode"
  timeout 5s "$out/$mode" < "$out/in" > "$out/$mode.txt"
  cmp "$out/expected" "$out/$mode.txt"
done
cmp "$out/before.txt" "$out/after.txt"
clang-19 -O0 -S "$out/after.ll" -o "$out/after.s"
```

第一轮 `changed=false` 是预期结果。实现首个变换后，将 optimize 中的返回语句改为 `return new impl.opt.scalar.SCCP().run(m);`，把命令中的 `java -ea` 改为 `java -ea -DexpectChange=true` 重新跑正例。用 `diff -u "$out/before.ll" "$out/after.ll"` 查看差异，存在差异时 diff 返回 1。反例关闭该属性，针对应保留的具体指令做断言。

第一处 write 的实参成为常量 32，两个乘法由 GVN 合并后只剩一个。即使未删块也应得到相同输出。

`make build` 不会编译 `src/test`，`make test` 也不会自动运行个人 Pass。合并前可用同一个入口导出 `examples/sample.spl`，输入改为 `examples/sample.stdin`，与 `examples/sample.stdout` 比较。多人共用机器时用独立检出目录，避免同时执行 make 重建同一个 target。

## 3. Day 2 · 从一个能关掉的 Pass 开始

### 3.1 文件与职责

```text
src/main/java/impl/
  IRGenerator.java                   保留签名，Mem2Reg 后调用 Pipeline
  opt/Pipeline.java                  默认组合、组开关、调用次序
  opt/scalar/
    SCCP.java                        可执行边、格值、工作队列
    IntFold.java                     纯整数求值，共享给局部化简
    InstCombine.java                 不改 CFG 的局部重写
    GVN.java                         支配树遍历和表达式键
  opt/arith/
    RangeAnalysis.java               按程序点查询有符号区间
    ArithmeticLowering.java          除法和取模的改写策略
    DivisionPlan.java                纯 Java 的除数分类、乘数与移位
  ir/                                仅 C0 后按需扩展，见第 8 节
src/test/java/impl/probe/a/
  EmitA.java  ScalarTest.java  RangeTest.java  DivisionTest.java
```

先读 [Value](src/main/java/impl/ir/Value.java)、[Instruction](src/main/java/impl/ir/Instruction.java)、[PhiInst](src/main/java/impl/ir/PhiInst.java)。旧包里还有 `impl.IRBuilder`，优化器显式导入 `impl.ir.IRBuilder`。当前没有 PassManager 或全模块 IRVerifier，不能把它们作为开工条件。

### 3.2 注册与隔离

第一轮只在 EmitA 验证。等首个 Pass 通过，给 Pipeline 提供公开无参构造器和 `public void run(IRModule module)`。将 generate 中 lower 和 print 之间的代码改成下面三行。

```java
new Mem2Reg().run(module);
var pipeline = new impl.opt.Pipeline();
pipeline.run(module);
```

可以把各组封装成 `Predicate<IRModule>` 或普通私有方法。第一版仅注册存在的类。新增组时把“增加类”和“注册调用”分成可单独复测的提交。用显式顺序遍历，避免用集合迭代顺序决定执行顺序。

```java
boolean scalar(IRModule m) {
    boolean changed = new SCCP().run(m);
    changed |= new InstCombine().run(m);
    changed |= new GVN().run(m);
    return changed;
}
```

不能写成 `pass1.run(m) || pass2.run(m)`，前者成功会跳过后者。第一版按固定次序各走一遍。若实测需要，只对 scalar 与 cfg 增加有上限的重复轮，建议最多 3 轮且没有修改就停。内联、展开不放进这个循环。每次 generate 新建状态，调试计数写 stderr，关闭调试时不打印。

## 4. Day 2 · SCCP，先求解再替换

### 4.1 为什么普通常量折叠不够

第 2 节例子经过 Mem2Reg，关键部分近似如下。实际 φ 的前驱顺序不固定。

```llvm
%p = mul i32 3, 10
%c = icmp sgt i32 %p, 20
%b = zext i1 %c to i32
%t = icmp ne i32 %b, 0
br i1 %t, label %yes, label %no

yes:
  br label %join
no:
  br label %join
join:
  %y = phi i32 [ %n, %no ], [ 30, %yes ]
  %z = add i32 %y, 2
  call i32 @write(i32 %z)
```

只看 φ 的两个操作数，`%n` 是未知输入。结合可执行边，只有 yes 能走到 join，结果就是 32。此时 A 可以把 write 的实参改成 32，并保留条件为 true 的分支。C 随后可以独立删分支。即使 C 不在，所有剩余 φ 仍须覆盖图中的全部前驱边。

### 4.2 建立单调的格

给每个函数新建 `Map<Value, State>`。用三种状态区分“还没算到”和“运行时才知道”。

| 状态 | 意义 | 和另一个状态合并 |
|---|---|---|
| `UNKNOWN` | 尚无可执行定义提供信息 | 返回另一个状态 |
| `CONST(type,bits)` | 所有已知可执行路径一致 | 同型同值保留，遇到另一个常量值则变为 OVERDEFINED |
| `OVERDEFINED` | 无法用单个常量代表 | 永远保持 |

`ConstantInt.i32(3)` 每次可生成不同对象，比较 `type()` 和 `value()`。`i1 1` 与 `i32 1` 不相等。参数、未知调用结果、Load、指针和不支持的操作产生 OVERDEFINED。不能因为全局变量有零初始化就假设任意位置的 Load 为零。

### 4.3 两个工作队列

```text
entry ──可执行──► 计算指令 ──值上升──► 值的使用者
                     │                       │
                     └── 分支条件改变 ◄───────┘
                              ↓
                   新可执行边 → 目标块的 φ
```

```text
初始化 entry 为可达，按序把其指令入队
while 边队列或指令队列非空
    取一条此前未处理的可执行边 (from, slot)
    若目标块首次可达，调度整块，否则至少重算块首所有 φ
    取待处理指令，忽略所在块尚未可达者
    若为无条件跳转，激活 slot 0
    若为条件跳转，常量选一边，OVERDEFINED 选两边，UNKNOWN 暂缓
    否则算 transfer，与旧状态合并
    状态发生变化时将其 uses() 中的 user() 重新调度
收敛前若可达分支仍为 UNKNOWN，保守激活两边并继续迭代
最终只改写白名单内能证明为常量的纯指令
```

用 `Instruction.Branch.targets()` 就能得到后继。用 `(源块, slot)` 表示边，φ 通过 `incomingBlock(i)` 找前驱，不能把 φ 参数序号当成分支 slot。平行边从同一前驱带来相同值，任一可执行即可纳入该值。循环回边第一次可达时必须重算 φ，即使目标块早已访问过。

**容易漏掉的反例**是循环变量 `i = φ(0, i+1)`。刚进入头块时 i 为常量 0，回边可达后必须变成 OVERDEFINED。边与值都只增加信息。若边求解边把 i 永久替换成 0，会制造死循环。

### 4.4 求值与提交

- 对 ADD、SUB、MUL 使用 Java int 的低 32 位结果。对 ICMP 覆盖六种有符号谓词，产出 `ConstantInt.i1(...)`。ZEXT 将其变成 i32 的 0 或 1。
- SDIV、SREM 先排除除数 0 和 `INT_MIN / -1` 对应的边界组合。无法证明安全则保留原指令。不能让 Java 的除零异常中断编译。
- 只替换支持的标量纯指令。即使没有使用者也不删除 read、write 或其他 CALL。已求得常量的 φ 才能整体替换。不要从保留的 φ 中只删“分析上不可达”的输入。
- 分两轮，先记录替换并重定向所有使用，再移除已无使用者的旧定义。若 `changed=true`，测试至少断言一个操作数、指令或块发生了实际变化。

### 4.5 第一次验收

| 输入形状 | 预期 |
|---|---|
| 第 2 节示例中的常量分支 | write 的第一个参数为 i32 32 |
| `if (read())` 两边都赋 7 | φ 可消为 7，read 仍执行 |
| 同上改成 7 和 8 | φ 不得固定 |
| `while (i < 3)`，i 从 0 递增并输出 | 输出 3，回边被处理 |
| `0 && write(9)` | 无 9 输出，未开启 C 时允许 RHS 块仍存在 |

## 5. Day 2 · InstCombine，先做不需要插入点的规则

[Lowering](src/main/java/impl/Lowering.java) 会把 SPL 比较变成 i32，再把条件转换回 i1。公开样例的循环头就有这个模式。

```llvm
%cmp = icmp slt i32 %i, %n
%asInt = zext i1 %cmp to i32
%again = icmp ne i32 %asInt, 0
br i1 %again, label %body, label %exit
```

当外层是 NE 且另一端是同型 0，可把 `%again` 的所有使用换为 `%cmp`。若 `%asInt` 还被 write 使用，必须保留。外层为 EQ 时要取反，第一版直接跳过。

| 规则 | 所需条件 | 第一版动作 |
|---|---|---|
| `x + 0`、`x - 0`、`x * 1` | 同型 i32 | 替换成 x |
| `x - x`、`x * 0` | 仅在确定值语义安全时 | 替换成 i32 0，保留产生 x 的副作用 |
| `(x + c1) + c2` | 无额外溢出标记的 i32 | C0 后在外层前新建 add，内层其他使用不动 |
| `0 / x`、`x / x` | 可能有零除等问题 | 跳过 |
| `x * 8` | 需要 SHL | 交给末期 arith，避免提前改变循环形状 |

```java
// 调用处已经确认 old 是可替换的纯指令
if (replacement != old && replacement.type().equals(old.type())) {
    var users = List.copyOf(old.uses());
    old.replaceAllUsesWith(replacement);
    old.eraseFromParent();
    for (var use : users) work.add(use.user());
}
```

工作队列里的旧对象可能已被删除，弹出时先检查 `parent()`。固定规范方向，把常量移到可交换运算的右端，不同时实现反向改写。第二次运行检查没有反复交换。独立验收时允许遗留无用纯定义，C 的 DCE 可以清理。

## 6. Day 2 · GVN，按支配树建立可见表达式表

### 6.1 不能用全函数单张表

```text
           entry
          /     \
   L: x*y         R: y*x
          \     /
          join: x*y
```

L、R 和 join 中的三次乘法相同，前两者都不支配 join。若把第一条乘法移到分支之前，三个后续位置才能直接复用。GVN 不负责把它移动到 entry。

### 6.2 键和值编号

```java
record ExprKey(Instruction.Opcode op, IRType resultType,
               Object extra, List<Integer> operandNumbers) {}
```

每个参数和无法证明等价的 SSA 对象取得独立整数编号。常数按类型和值编号。ADD、MUL、EQ、NE 对两个操作数编号排序。SUB、SDIV、SREM 和有方向的比较保持顺序。ICMP 在 extra 保存 predicate，GEP 保存 sourceType 并保留基址和全部有序下标。复制操作数编号列表后再入表。

明确排除 CALL、LOAD、STORE、ALLOCA、PHI 和终结指令。第一版可只处理加减乘、比较、ZEXT 与 GEP。B 的访存消除有自己的地址键，不以 GVN 先成功为前提。

### 6.3 拿到 C0 后接入

```text
cfg = new CFGraph(function)
tree = new DominatorTree(cfg)
visit(block)
    保存当前撤销栈位置
    按指令顺序计算键
    命中可见的定义 → 直接替换并删除重复定义
    未命中 → 登记本块首个定义并记录撤销操作
    遍历 tree.children(block)
    撤销本块登记，恢复父作用域
```

可以仿照 [Mem2Reg](src/main/java/impl/analysis/Mem2Reg.java) 的 enter/restore 栈，避免深递归。本块只允许更早的定义复用。C0 前用手写块序列测试入栈、兄弟块回退和键对称性。验收时，第 2 节示例去掉重复乘法。菱形兄弟块的乘法不能跨块复用。用同一 base 的 `a[i]` 和 `a[j]` 检查 GEP 不误合并。

## 7. Day 3 · RangeAnalysis，回答某个使用点能否省掉取模

### 7.1 从一个具体问题倒推

```c
int main0() {
    int x = read();
    if (x >= 0) {
        if (x < 194) { write(x % 97); }
        else { write(x); }
    } else { write(x); }
    return 0;
}
```

只有两个真分支内部知道 `0 ≤ x ≤ 193`，所以余数可写成 `x - zext(x >= 97) * 97`。外面的 x 仍可能为负。用 0、96、97、193、194、-1 分别得到 0、96、0、96、194、-1。

### 7.2 区间如何传播

用 `record Interval(long lo, long hi)` 表示闭区间。未知值取整个有符号 i32，未到达的边单独标记。按 `(block, value)` 查询，块内还要注意定义必须在使用前。初版只沿确定成立的单入边细化，缺少证明时直接放宽。

| 来源 | 计算 | 需要放弃精度的情形 |
|---|---|---|
| 常量、ZEXT i1 | 单点、[0,1] | 其他类型保持未知 |
| 加减 | 端点相加或交叉相减 | 可能越过 i32 则全范围 |
| 乘法 | 四个端点积取最小、最大 | 用 long 算后检查边界 |
| `x % M`，M 为正 | 非负 x 得 [0,M−1]，否则 [−M+1,M−1] | 不把负数余数当成非负 |
| 分支 `x < k` | 真边上界 k−1，假边下界 k | 常量在左时先转换谓词 |
| φ | 所有可能前驱的区间取包络 | 回边不能只看初始输入 |

分支既识别直接 ICMP，也识别 `icmp ne (zext cmp), 0`。在汇合处撤销单边约束。只从支配的条件块下推仍可能出错，要证明特定的**分支边**支配该使用点。最简单的做法是只在只有该入边的后继及被该后继支配的区域使用，排除平行边。循环先按未知处理循环 φ。若做迭代，扩张过多就扩大到完整范围，禁止用尚未收敛的窄区间改写。

### 7.3 独立于循环分析

把 `rangeAt(Value x, Instruction use)` 留在 A 包内。用两份手工构造的 CFG 对照。“两个真边都成立”允许变换，“两路重新汇合到 join”不允许把范围带到 join。范围分析不改变 IR，单独运行不应产生 changed。先收集所有改写计划，再执行，避免对新插入的对象查询旧分析。

## 8. Day 3 · ArithmeticLowering，从最容易验证的除数做起

### 8.1 先确定成本

用第 2 节入口处理 [公开样例](examples/sample.spl)。记录循环内 srem 次数，分别对 before 和 after 运行 `clang-19 -O0 -S`。在本地 x86 机器看 idiv、乘法、分支与栈读写。Clang 若已消除了某种除法，先保留原指令做对照。不能把 IR 行数当作性能指标。

### 8.2 除数分类与改写顺序

1. 变量除数、0 及语义边界无法证明安全的组合保留。除以 1 返回 x，模 1 为 0。除数为 -1 时先排除 INT_MIN。除数本身为 INT_MIN 的路径初版保留。Java 中先转 long 再求绝对值。
2. 正常量 M，若范围已证明 `0 ≤ x < M`，模直接返回 x。若 `0 ≤ x < 2M`，按第 7 节比较减法实现。`2M` 在 long 中计算。
3. 绝对值为 `2^k`，先按正除数生成有符号商，再按除数符号改商。余数用原始符号的除数算 `x - q*d`。
4. 其他编译期常量尝试乘法与移位方案，若实测无收益则原样保留。所有规则只作用于原有 sdiv、srem 所在位置，禁止把运算移过保护它的分支。

### 8.3 负数为什么要修正

例如 -13 除以 8 应为 -1，直接算术右移得到 -2。先给负数加上 7，再右移。下例只用 i32。

```llvm
%neg = icmp slt i32 %x, 0
%bit = zext i1 %neg to i32
%bias = mul i32 %bit, 7
%biased = add i32 %x, %bias
%q = ashr i32 %biased, 3
%prod = mul i32 %q, 8
%r = sub i32 %x, %prod
```

对 -13 得余数 -5。若除数是 -8，商改成 1，余数仍是 -5。绝对值为 1 已单独处理，k 从 1 到 30。不要擅自添加 nsw、nuw 或 exact 标记。

### 8.4 一种可独立验证的常量乘法方案

先做纯 Java 版本再发指令。对非二次幂且 `3 ≤ D = abs(d) ≤ INT_MAX`，用 64 位中间值。可用下列带一次修正的倒数法，不需要外部优化器。

```text
u = abs((long)x)                  先扩宽，INT_MIN 也能表示
m = floor(2^32 / D)               编译时算好
q0 = (u * m) >> 32
t = u - q0 * D
qAbs = q0 + (t >= D ? 1 : 0)
q = x 与 d 异号 ? -qAbs : qAbs
r = (long)x - q * d
```

因为 `m ≤ 2^32/D < m+1`，乘 u 再除以 `2^32` 后当 u 大于 0 时，误差小于 `u/2^32 ≤ 1/2`（u 为 0 时误差为 0）。所以 q0 只可能正确或小 1。乘积不超过 long，比较 t 后最多修正一次。实际生成 IR 时可用符号扩展、比较及 0/1 乘法恢复符号。这条路径指令较多，和朴素 sdiv/srem 逐项测量。

### 8.5 谁改哪些 IR 文件

| 文件，均在 `impl/ir/` | 动作 |
|---|---|
| `Instruction.java` | C0 交接后增加 ASHR，按需增加 SHL、SEXT、TRUNC 等。优先复用已有 MUL、ADD、SUB、ICMP |
| `IRBuilder.java` | 保留已有 i32 检查，为移位、宽乘、比较、转换分开检查参数宽度。复用 C 的 positionBefore |
| `IRType.java`、`ConstantInt.java` | 若做宽运算，支持内部 I64。可用独立的宽常量类，保持现有 i32 的 value() 不变 |
| `IRPrinter.java` | 补齐穷举 switch，检查移位两操作数同宽、扩展与截断的目标类型。打印结果仍为原 SPL 函数签名 |

凡是算术改写都先 `builder.positionBefore(old)`，生成新值，确认依赖链中没有旧指令本身，再替换和删除。新增类型的构建、打印与测试放在同一提交。检查末轮 SCCP、GVN、DCE 对非 i32 操作的处理，未知类型不得送入 Java int 求值器。若决定暂不开启宽除法，保留已验证的范围与二次幂规则。

### 8.6 正确性门槛

对 `d = ±1, ±2, ±3, ±8, ±97, ±100003, INT_MAX`，测试 `0, ±1, ±(|d|−1), ±|d|, INT_MIN, INT_MAX` 及整数倍两侧。排除未定义组合，再在合法范围内比对 Java 有符号 / 和 %。用 long 检查 `q*d+r=x`、`abs(r)<abs(d)` 和非零余数与 x 同号。纯 Java 测试通过后，至少对 -13、0、13 和边界跑生成的可执行文件，捕获符号扩展或打印错误。

## 9. 交付给另外两人的测试数据

每项性能测试单独建 `local-baseline/bench/a/<id>/`，文件名统一为 `program.spl`、`reference.c`、`input.txt`、`expected.txt`。保留末尾换行。参考 C 声明 `int read(void); int write(int);`，定义 `int main0(void)`，链接仓库 Runtime。用明确的输入范围避免 C 有符号溢出，必要时显式使用无符号运算保持低 32 位。先算小输入的手工答案，再用独立参考校验大输入。把 I/O 放到热点循环外。

| 日期 | id | 性能工作负载与正确性判据 |
|---|---|---|
| Day 2 | `const_branch` | 循环内局部常量决定分支，只有一侧更新和，另一侧的副作用不能发生 |
| Day 2 | `common_expr` | 从输入得到 x、y，反复用 x*y 与 y*x，累计结果参与下一轮 |
| Day 2 | `bool_chain` | 多次比较转整数，既用于分支也加入校验和 |
| Day 3 | `div_const` | 正负输入与多种固定非零除数，累计商 |
| Day 3 | `signed_rem` | 让被除数跨零，检测余数符号 |
| Day 3 | `bounded_rem` | 同时覆盖被上下界保护的路径和不受保护的路径 |

C 新建本地 `local-baseline/bench.py`，读取上述目录并计入公开样例。Day 2 三人各 3 项加公开样例共 10 项，Day 3 再加 10 项。C 汇总 v2，B 汇总 v3。A 负责提供已接入的候选 JAR。约定从根目录执行下面的命令，第三行需等新脚本合入。

```bash
make test
python3 -B local-baseline/run.py --candidate target/project.jar
python3 -B local-baseline/bench.py --candidate target/project.jar --json target/bench.json
```

[现有脚本](local-baseline/README.md) 对三个额外程序做正确性回归，只给公开样例计时。新检出目录若缺 `local-baseline/artifacts/`，按该 README 从 `94fb30f` 重建原始快照。个人测试不需要该快照。新增报告约定顶层 `cases` 数组，每行有 `id, correct, c_ms, original_ms, candidate_ms, speedup, runs`，时间为平均 CPU 毫秒，`speedup = c_ms / candidate_ms`。错误行保留失败信息，耗时和比值填 `null`。报告同时记录提交、开关、CPU 核心和轮数。

性能对比用同一核心、Clang 19 `-O0`、预热后每版 10 轮，C 与候选交替先后，每次核对输出。原始 SPL 另作对照。个人验收关注“变换触发、反例保留、输出正确”，默认启用再看机器码与多轮时间。遵循 [项目要求](project6.pdf)，不改官方固定文件，不借用 LLVM 优化 Pass。

## 10. 合并、定位与交付节点

在相关组接入后，同一份源文件依次试下列组合。每份 ll 都执行第 2 节的 verify、编译和输出比较。只在登记过的组上使用，若某个组没实现，测试应报告缺失，避免静默得到同一版本。

```bash
for groups in none scalar call,memory cfg scalar,cfg global loop arith \
  scalar,cfg,call,memory scalar,cfg,call,memory,global,loop,arith; do
  java -Dspl.opt="$groups" -cp target/project.jar:libs/antlr-4.13.2-complete.jar \
    Main --emit-ir examples/sample.spl > "target/$groups.ll"
  opt-19 -passes=verify -disable-output "target/$groups.ll"
done
```

如果某组单开正常、组合错误，在该组前后各打印一次 IR。重点检查 B 克隆后的 GEP、C 修改后的 φ 和 A 新增的宽类型。先缩减到最短失败组合，再把同一份 SPL、输入和期望值交回引入错误的模块负责人。不要用后续清理掩盖中间非法 IR。

| 节点 | 原计划工时 | 可以提交的成果 |
|---|---:|---|
| A1 | 1.5 h | SCCP，循环格值能上升，常量分支与短路测试通过 |
| A2 | 1 h | InstCombine，保留有其他使用的布尔转换 |
| A3 | 1.5 h | GVN，支配与兄弟块反例通过 |
| A4 | 0.5 h | v2 个人回归和 3 项基准交接 |
| A5 | 1.5 h | 范围分析，分支事实不泄漏 |
| A6 | 2 h | 常量商余，特殊值和负数验证 |
| A7 | 0.5 h | v3 算术汇编与新增 3 项基准 |

原预算 8.5 小时，未单列流水线、宽类型支持和基准编写。建议先交付可独立开关的版本，预留联调时间。宽运算路径须单独标明实现状态、验证结果和默认开关。

- [ ] 只有 A 的分支能从 SPL 导出两份合法 IR，正例断言 changed，反例检查具体保留指令。
- [ ] 关闭全部新组重现 Day 1，开启任一已合入组都不需要其他组先运行。
- [ ] v2 交给 C 可运行的 JAR、提交号和实际开关。v3 把相同信息以及算术热点数据交给 B。
- [ ] 六项本地基准及手算小输入可复现。报告区分尚未测试、无收益和已启用三种状态。
