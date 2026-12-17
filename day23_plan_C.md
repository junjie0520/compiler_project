# C 的 Day 2–3 开发计划｜公共 IR 接口、控制流与循环

**优先发布 C0 和 C1，让 A、B 拿到可以单独合入的接口。** 之后只在自己的目录里开发 CFG、DCE 和循环优化。C 的变换要能直接处理 Day 1 的原始 SSA，包括布尔转换、残留内存操作和不可达块。

| 阶段 | 任务 | 哪些人在等这个结果 |
|---|---|---|
| C0 | 公开 CFG 构造器，插入点与移动 | A 的 GVN 和新算术指令，B 的直线内联与全局提升 |
| C1 | 拆块、按边重定向、删除不可达块 | B 的尾递归与多块内联。C 自己会反复使用 |
| v2 | CFG 清理、DCE、计时脚本、首份报告 | A 可单独注册 cfg，B 可独立提交用例 |
| v3 | 循环识别、规范化、LICM、强度削弱和展开 | A 注册 loop，B 收取性能与汇编数据 |

第 1、2 节是约定与可运行入口，第 3–5 节实现公共接口和 v2，第 6–8 节实现循环优化。按 [三人分工](day23_team_plan.md)，建议 Day 2 先完成循环识别和一个纯整数 LICM 正例，避免将所有改图工作堆在 Day 3。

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

### 2.1 保存为 `src/test/java/impl/probe/c/EmitC.java`

```java
package impl.probe.c;

import generated.SplLexer;
import generated.Splc;
import impl.Lowering;
import impl.analysis.Mem2Reg;
import impl.ir.IRModule;
import impl.ir.IRPrinter;
import org.antlr.v4.runtime.*;
import java.nio.file.Path;

public final class EmitC {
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

### 2.2 保存为 `src/test/resources/c/smoke.spl`

```c
int main0() {
    int n = read();
    int i = 0;
    int s = 0;
    while (i < n) {
        i * 123 + 7;
        s = s + (n * 3 + 1) * i;
        i = i + 1;
    }
    write(s);
    return 0;
}
```

### 2.3 先验证输出，再证明优化确实发生

```bash
set -eu
make build
out=target/probe-c
mkdir -p "$out"
cp0=target/project.jar:libs/antlr-4.13.2-complete.jar
javac --release 17 -encoding UTF-8 -cp "$cp0" -d "$out" \
  src/test/java/impl/probe/c/EmitC.java
printf '%b' '5\n' > "$out/in"
printf '%b' '160\n' > "$out/expected"
for mode in before after; do
  java -ea -cp "$out:$cp0" impl.probe.c.EmitC "$mode" \
    src/test/resources/c/smoke.spl > "$out/$mode.ll"
  opt-19 -passes=verify -disable-output "$out/$mode.ll"
  clang-19 -O0 "$out/$mode.ll" runtime/runtime.c -o "$out/$mode"
  timeout 5s "$out/$mode" < "$out/in" > "$out/$mode.txt"
  cmp "$out/expected" "$out/$mode.txt"
done
cmp "$out/before.txt" "$out/after.txt"
clang-19 -O0 -S "$out/after.ll" -o "$out/after.s"
```

第一轮 `changed=false` 是预期结果。实现首个变换后，将 optimize 中的返回语句改为 `return new impl.opt.cfg.DCE().run(m);`，把命令中的 `java -ea` 改为 `java -ea -DexpectChange=true` 重新跑正例。用 `diff -u "$out/before.ll" "$out/after.ll"` 查看差异，存在差异时 diff 返回 1。反例关闭该属性，针对应保留的具体指令做断言。

DCE 应删掉无用的乘 123 和加 7。单开 LICM 时检查 n * 3 + 1 到达前置块。n 为 0、1、3 时分别输出 0、0、30。

`make build` 不会编译 `src/test`，`make test` 也不会自动运行个人 Pass。合并前可用同一个入口导出 `examples/sample.spl`，输入改为 `examples/sample.stdin`，与 `examples/sample.stdout` 比较。多人共用机器时用独立检出目录，避免同时执行 make 重建同一个 target。

## 3. Day 2 · C0，插入与移动

### 3.1 从现有约束出发

| 文件 | 现在的行为 | C0 要做的事 |
|---|---|---|
| [CFGraph](src/main/java/impl/analysis/CFGraph.java) | 类型公开，构造器包内可见，保存构图时的边 | 将构造器改 public，调用前排除声明 |
| [IRBuilder](src/main/java/impl/ir/IRBuilder.java) | 只有 positionAtEnd | 新增 builder 私有的 before 锚点和位置切换 |
| [BasicBlock](src/main/java/impl/ir/BasicBlock.java) | 指令列表只读，phiCount 指示前缀长度 | 新增包内位置检查、按锚点插入和移出逻辑 |
| [Instruction](src/main/java/impl/ir/Instruction.java) | 构造时立即插入，parent 私有 | 支持带位置构造、包内重挂、后续拆块所需的整段迁移 |
| `ir/IREditor.java` | 新文件 | 向其他包公开小而明确的编辑方法 |

同名的旧 `impl.IRBuilder` 不参与改动。项目编译会收集整个 main/java 树，用新入口收到的第一份 C0 应当能直接 `make build`。不要在 C0 引用后续才出现的 LoopInfo、SimplifyCFG 等类。

### 3.2 插入点必须被构造器看到

现有调用链如下。

```text
IRBuilder.createBinary(...)
  → new Instruction(...)
      → parent.checkInsertion(opcode)
      → addOperand(value) 为每个参数登记 Use
      → parent.insert(this)
```

已经有 terminator 的块会在第一步抛异常。先追加再把新指令移动到 terminator 前无法解决这个问题。建议在构造流程里把锚点传到底层，可以为普通指令及各个子类添加接收锚点的包内构造器，保留旧构造器委托到空锚点。不要把插入位置存在静态变量或块的共享状态中。

```text
positionBefore(anchor)
    检查 anchor.parent() 存活且属于当前函数，anchor 不是 φ
    设置 builder.block 和 builder.before
positionAtEnd(block)
    校验目标函数，设置 block 并清空 before
创建普通指令
    检查锚点仍在当前位置和类型均合法
    有锚点 → 插到当前 indexOf(anchor)
    无锚点 → 走原逻辑，禁止放在已存在的终结指令之后
创建 φ → 始终插入块首 φ 区，维护 phiCount
创建 br 或 ret → 只允许无锚点且没有终结指令的块尾
```

同一个锚点前连续建 x、y，最后顺序必须是 x、y、anchor。锚点已删除或被移到另一个块时，报错且不能留下泄漏的 Use。所有可能失败的类型、作用域和位置检查应在首次登记 Use 前完成。

### 3.3 移动与删除有不同语义

`moveBefore` 只接受同一函数的普通指令。锚点不能是 φ。先检查全部前提，再从旧列表摘下对象、更新 parent、插入锚点前面。同块移动在摘除后重新计算锚点位置。移动自身或已经紧邻时定义为无操作。禁止把操作改写成 `eraseFromParent`，后者断开操作数，无法保留原定义。

C0 内同时留好包内迁移能力，供 C1 把块后缀连 terminator 一起移动。它与公开的 moveBefore 分开，限制普通调用者移动 terminator。不要暴露可写列表或公开 setParent。C0 结束后 A 会开始扩充指令，C1 应当能完全通过包内接口实现。

### 3.4 C0 的最小验收

在 `src/test/java/impl/probe/c/EditorTest.java` 编写一个带 main 的测试，包名为 `impl.probe.c`。下面片段在 C0 实现后放入测试方法，导入 `impl.ir.*`、`java.util.List` 和静态 `ConstantInt.i32`、`IRType.Scalar.I32`、`Instruction.Opcode.*`。

```java
var m = new IRModule();
var f = m.addFunction("main0", I32, List.of());
var e = f.addBlock("entry");
var exit = f.addBlock("exit");
var b = new IRBuilder(f);
b.positionAtEnd(e);
var go = b.createBr(exit);
b.positionAtEnd(exit);
var ret = b.createRet(i32(0));
b.positionBefore(ret);
var x = b.createBinary(ADD, i32(1), i32(2));
var y = b.createBinary(MUL, x, x);
ret.setOperand(0, y);
assert exit.instructions().equals(List.of(x, y, ret));
IREditor.moveBefore(x, go);
assert x.parent() == e && x.uses().size() == 2;
assert e.instructions().equals(List.of(x, go));
assert y.operand(0) == x && y.operand(1) == x;
```

这里 main0 返回 9，作为对象测试和 verify 使用，避免误用第 2 节要求退出码为 0 的命令。再测试另一个 builder 不受已有锚点影响、跨函数移动和已删除锚点被拒绝。运行下列命令后发布 C0 的提交号。

```bash
make build
out=target/probe-c
mkdir -p "$out"
cp0=target/project.jar:libs/antlr-4.13.2-complete.jar
javac --release 17 -encoding UTF-8 -cp "$cp0" -d "$out" \
  src/test/java/impl/probe/c/EditorTest.java \
  src/test/java/impl/analysis/Mem2RegTest.java
java -ea -cp "$out:$cp0" impl.probe.c.EditorTest
java -ea -cp "$out:$cp0" impl.analysis.Mem2RegTest
```

## 4. Day 2 · C1，控制流编辑与 φ 修复

### 4.1 splitBefore 的前后状态

```text
原来 P [u, at, v, br T/F]        T: φ [a,P] …   F: φ [b,P] …
之后 P [u, br K]
     K [at, v, br T/F]           T: φ [a,K] …   F: φ [b,K] …
```

1. 确认 P 已有 terminator，at 属于 P 且不是 φ。保存原后继列表及后继块首的 φ。允许在第一条普通指令前或终结指令前拆分。
2. 用 [Function.addBlock](src/main/java/impl/ir/Function.java) 建 K，保持旧 entry 仍是函数首块。通过 C0 的内部操作移动后缀，更新 parent，保留 Use 身份。
3. P 补 `br K`。对每个**不同的**旧后继，找出其 φ 中原本来自 P 的全部输入，保存 Value，按索引倒序 `removeIncoming`，再用 K 逐个 `addIncoming`。同一目标若出现两次，要转移两份，不能遍历两次又重复补值。
4. 覆盖旧块自环的情形。若原来 P → P，拆分后是 P → K → P，P 自身 φ 中的回边前驱也变成 K。不能单靠旧 CFG 判断新边。

### 4.2 redirectEdge 的计数规则

[Branch.targets](src/main/java/impl/ir/Instruction.java) 用不可变列表保存目标，修改一个副本不会改变原图。建议保存 condition 和全部 targets，先预检 map、类型、函数、slot、平行边等值条件。之后删除旧 Branch 并用 builder 按原顺序重建。应保留条件及另一条边。

```text
P: br cond, T, T         T: φ [7,P], [7,P], [8,Q]
redirectEdge(P,1,U,{uPhi → 9})
P: br cond, T, U         T: φ [7,P], [8,Q]
                         U: uPhi 原有输入加 [9,P]
```

φ 输入顺序不保证与目标 slot 一致。找出旧目标中本前驱对应的输入，按同目标边的出现次序移除一份。若 U 已有来自 P 的输入，新增值必须与之相等，常量按类型及值比较。map 少键、多键、跨函数值或同一前驱贡献不同值均拒绝，并检查拒绝前后打印结果不变。新增值的支配性由调用方保证。

### 4.3 deleteUnreachable 必须能处理环

```text
entry → live → exit
dead1 ⇄ dead2 → exit
```

死块可能彼此使用，甚至出现 `φ → add → φ`。逐条直接 erase 会因仍有使用者失败。建议在 `impl.ir` 包内实现以下批处理。

1. 新建 CFGraph，取全体块减去可达块得到 dead。空集返回 false。先验证不存在死定义在存活普通指令或幸存边被使用的情形。
2. 对活块的每个 φ 倒序移除来自 dead 的全部输入。不可把没有存活输入的值随意替换为 0。
3. 对死块内全部 φ 倒序删 incoming，对剩余死指令用包内 `removeOperand` 从末到头断开 Use。确认死定义的 uses 全空，随后逐条 erase。先清所有操作数，再删任一条定义。
4. 给 Function 增加包内删除空非入口块的方法。删除 dead，重建图。重新核对每个存活后继的 φ 数量及前驱多重集。

### 4.4 发给 B 的验收证据

| 测试 | 必须检查 |
|---|---|
| call 位置拆块，后继含 φ | call 属于返回的新块，旧块跳向它，原后继不再引用旧前驱 |
| 在自环块终结指令前拆块 | 循环 φ 的回边来自新块，入口输入不变 |
| 同目标两条边只改一条 | 原目标和新目标各有一份对应的 φ 输入 |
| 非法 map | 返回异常前未改动分支及任何 Use |
| 不可达的循环经 dead2 指向出口 | 死环整体消失，出口 φ 移除死输入，活块仍合法 |

复用 [Mem2RegTest](src/test/java/impl/analysis/Mem2RegTest.java) 的平行边和不可达前驱形状。每个正例都打印到 ll 并用 LLVM verify。仅完成 C0、C1 后就可发布这两个提交，B 无需合并 cfg 或 loop。

## 5. Day 2 · SimplifyCFG 与 DCE

### 5.1 建议的私有目录

```text
src/main/java/impl/opt/
  cfg/SimplifyCFG.java         分支、空块、直线合并、平凡 φ
  cfg/DCE.java                 无使用者纯指令工作队列
  loop/LoopInfo.java           回边、成员、退出边、嵌套
  loop/LoopCanonicalize.java   唯一前置块
  loop/LICM.java               循环不变量
  loop/LoopStrengthReduce.java 归纳变量识别与索引递推
  loop/LoopUnroll.java         预检、复制、余数循环
src/test/java/impl/probe/c/
  EmitC.java  EditorTest.java  CfgTest.java  LoopTest.java
```

### 5.2 先折叠一条边

Day 1 的 Lowering 会把 `if (1)` 降成 `icmp ne i32 1, 0`，并非直接的 i1 常量。用 `createCondBr(ConstantInt.i1(true), t, f)` 手工构造第一例。也可在本地实现对两个 ConstantInt 的比较求值，不依赖 A 的 IntFold。

```text
找到 i1 常量条件或真、假目标相同的分支
保存保留的目标以及要删边对应的 φ 输入
旧条件跳转改为单条无条件跳转
只删失去的那一份输入
删除新产生的不可达块，折叠平凡 φ
重新建图，再找下一个候选
```

只有一个有效外部值的 φ 可以替换。忽略自身引用后若全为同一值，确认该值可支配替换位置再提交。只剩自引用、无外部值或无法确认支配时保留。不要把“φ 不再有意义”解释成常量零。

### 5.3 两种块合并各自的前提

- **绕过空跳转块 E**。E 非入口，仅有 `br S`，S 不等于 E。先保存 S 各 φ 从 E 收到的值，检查把每条入边改到 S 后是否出现同一前驱对应不同 φ 值。若冲突则整体放弃。全部通过后按边重定向，最后删除已不可达的 E 和它对 S 的贡献。
- **合并 P → Q**。P 无条件跳 Q，Q 非入口，只有 P 这一条入边且不是 P。先处理 Q 的单入 φ，删除 P 的跳转，把 Q 剩余指令连终结指令移到 P，后继 φ 的 Q 输入换成 P，移除空 Q。预检可能的自环和重复边。不要用公开 moveBefore 移终结指令。

```text
P ──────────► S: φ [1,P], [2,E]
 └──► E ────► S
```

这个图不能直接绕过 E，否则 P 到 S 的平行边会给同一个 φ 送两个不同值。把这个反例固定在 CfgTest 中。重复清理到稳定或小的轮数上限，避免在不同规则间反复造块和删块。

### 5.4 DCE 的局部工作队列

```text
候选 = 无使用者且在纯操作白名单中的指令
while 队列非空
    取一条，重新检查 parent、uses、操作码
    保存每个操作数里的指令定义
    eraseFromParent()
    如果某条旧定义也变成无使用者纯指令，入队
```

先允许 ADD、SUB、MUL、ICMP、ZEXT、普通 GEP、无用 φ。保留 BR、RET、STORE、CALL、可能危险的运算及未识别指令。先不处理互相引用的无用活块 φ 环。第 2 节的死表达式应连删两条，但无使用者的 read 仍要保留。建议另测 `read(); write(read());` 输入 3、8，必须输出 8。DCE 与 SimplifyCFG 各自测试，然后组合检查 CFG 清理暴露的新死定义。

## 6. 循环分析与前置块，建议在 Day 2 提前开始

### 6.1 从真实循环头出发

在第 2 节的 before.ll 中，循环头含 i 和 s 两个 φ 及 `icmp slt → zext → icmp ne`。循环体计算 s 的新值以及 i+1。不能假定 A 已把三条比较相关指令合成一条。也不能按 `nameHint` 识别循环，B 改写的尾递归头块同样可能形成自然循环。

```text
       entry
         ↓
      header ◄───────────┐
         ├─ true → body/latch
         └─ false → exit
```

```java
record Edge(BasicBlock from, int slot, BasicBlock to) {}
record Loop(BasicBlock header, Set<BasicBlock> members,
            List<Edge> backEdges, List<Edge> exits,
            BasicBlock preheader) {}
```

LoopInfo 是 C 内部按函数生成的快照。定义退出边为从成员指向循环外的边。函数内提前 RET 没有 successor，要单独记录。若数据只记录退出边，带 return 的循环可能会被错误判定为单出口。

### 6.2 自然循环算法

```text
cfg = new CFGraph(f)
dom = new DominatorTree(cfg)
遍历 cfg.reachableBlocks() 中每条边 tail → head
    若 dom.dominates(head, tail)，记录为回边
    S = {head}
    若 tail != head，将 tail 加入 S 和栈
    反向遍历栈中节点的前驱
        忽略不可达前驱，遇到 head 停止向前扩展
        新发现节点加入 S 和栈
    同一个 head 的所有回边取成员并集
按成员集合的严格包含关系选最小父循环，先处理内层
```

补查所有成员是否受头块支配、外部进入是否都到头块。不可约区域、非嵌套重叠和异常入口保留原样。自回边要得到单块集合。分析可识别多回边，强度削弱与展开初版只接收单回边。每次改变 CFG 之后丢弃旧 LoopInfo、CFG 和支配树。

### 6.3 规范化外部入口

若唯一外部前驱只有一条无条件跳转到 H，直接复用它作为 preheader。若有多个外来值，需要在新块中先合流。

```text
原图  P → H ← Q          H: i = φ [a,P], [b,Q], [next,L]
          ↑ L
新图  P → PH ← Q         PH: start = φ [a,P], [b,Q]
           ↓             H:  i = φ [start,PH], [next,L]
           H ← L
```

1. 先按外部边保存每个 H φ 的输入，保留所有循环回边。预检入口、可达性和对应关系。
2. 新建 PH。先不建 PH 中的 φ，对所有外来边执行 `redirectEdge(from, slot, PH, Map.of())`。可先在 PH 放好 `br H`，这一组编辑完成前不运行其他 Pass。
3. 在 PH 给每个需要合并的值建 φ，按原外部边逐一添加。若只有一条来源或已证明相同值支配 PH，可直接复用。
4. 给 H 每个 φ 增加唯一 `[merged, PH]`。对新图做前驱计数与 LLVM 验证。再次执行规范化不应新增同类 PH。

测试单独手造 P、Q 传 5 和 8 的循环，零次迭代分别要返回 5 和 8。再测一个外部前驱可直接走 exit 的分支，必须拆出专用前置块。

## 7. Day 3 · LICM 和归纳变量

### 7.1 可移动性的两个问题

判断“操作数是否不变”和“提前执行是否安全”。例如 `n*3+1` 只用循环外的 n，且无副作用。`42/d` 即便 d 是循环外参数，零次循环时原指令可能永远不会执行。

```text
按内层到外层处理每个有 preheader 的循环
反复扫描直至无新增不变量
    操作数为常量、参数、可用全局地址
        或定义在循环外且支配 preheader 的指令
        或已经外提到 preheader 的结果
    检查 opcode 和提前执行安全性
    moveBefore(candidate, preheader.terminator())
    先移动定义，后移动依赖它的使用者
```

首版对无溢出标记的 ADD、SUB、MUL、ICMP、ZEXT 以及本项目普通的非 inbounds GEP 做白名单。只移动地址计算并不意味着可以提前解引用。排除 φ、调用、Store、栈分配、除余、未知操作。为防止低收益改写，可以先看使用次数和是否在内层热点，再观察实际汇编。

**Load 单独做证明。** 可以先只接收地址固定、生命周期覆盖前置块、已初始化且可安全读取的全局标量，整个循环无任何 store 或未知调用。进一步放宽时，C 可自行检查每个写目标是否为可证明独立的局部存储。无法确认就不外提。C 可以独立构建和测试这一版 LICM。

```c
int main0() {
    int n = read();
    int d = read();
    int i = 0;
    int s = 0;
    while (i < n) {
        s = s + 42 / d;
        i = i + 1;
    }
    write(s);
    return 0;
}
```

输入 0、0 时输出 0，不应在前置块引入除法。输入 3、2 时输出 63。两种输入都让 verify 通过才运行，然后核查 IR 里的指令位置。用第 2 节的 n*3+1 作正例。

### 7.2 识别归纳变量

先认这个形状，暂不依赖 A 的 RangeAnalysis。

```llvm
%i = phi i32 [ %init, %pre ], [ %next, %latch ]
; ...
%next = add i32 %i, 1
```

根据 incomingBlock 区分初值与回边，不能用下标 0、1 猜测。要求 init 在 pre 末可用，next 是 i 加常步长或 i 减常步长，且支配回边。`step - i` 不符合。多个回边、会变化的步长、溢出语义不明确时先跳过。

### 7.3 用递推代替重复索引乘法

```text
i(t+1) = i(t) + step
j(t)   = i(t) * scale + offset
j(0)   = init * scale + offset
j(t+1) = j(t) + step * scale
```

对于 `a[i*4+3]`，初始 i 为 0，步长 1，索引依次为 3、7、11。优先在 GEP 的整数下标上变换，保留 GEP 的 sourceType、基址和多维索引层次。避免依赖本项目没有实现的指针类型推算。

1. 只匹配循环内、由当前版本 i 导出的仿射表达式。确认 scale 与 offset 是常量，旧表达式使用位置均被新定义支配。不能把使用 i.next 的索引当成当前 i。
2. 在前置块 terminator 前计算 j0。头块创建 jφ，在 latch 终结指令前建立 jNext。填 `[j0,pre]` 和 `[jNext,latch]`，先建定义再补回边。
3. 只改已验证的下标 use。保留原 i 和比较，使退出条件不变。若原乘法还被循环外使用，不整体替换。无用链由 C 的 DCE 清理。
4. 初版只处理原符号语义下无额外溢出承诺的 i32。迭代次数分析另行证明无回绕，不能从递推恒等式推出循环一定结束。

```c
int main0() {
    int a[12];
    a[3] = 4;
    a[7] = 6;
    a[11] = 9;
    int i = 0;
    int s = 0;
    while (i < 3) {
        s = s + a[i * 4 + 3];
        i = i + 1;
    }
    write(s);
    return 0;
}
```

独立运行输出 19。断言新 φ 初值为 3 或等价常量表达式、回边步长为 4，原边界比较仍用 i。另加 i 初始为 1、步长为 2 的测试，防止写死初值或步长。

## 8. Day 3 · 循环展开

### 8.1 先限定一个可以验证的形状

初版只接受单入口、唯一前置块、一个纯条件头、直线循环体、单 latch、唯一正常出口。i 从 0 开始，每轮加 1，带符号比较 i < n，n 是不变值。确认条件方向及 `zext → icmp ne` 包装，头部无额外副作用。提前 return、其他出口、嵌套未处理、别名或未知操作造成无法准确复制时，预检失败就保留原图。

先给出每函数复制预算，例如新增普通指令不超过 64 条。初始测试候选为不展开、2 倍、4 倍。每次只对本轮原始候选做一次改写，防止展开结果再次进入同一工作队列。阈值用实际输出与耗时调整。

### 8.2 复制时并行更新循环状态

```text
state = 每个头部 φ 到这一组起始值的映射
重复 U 次
    env = state 的副本
    按原顺序克隆一份循环体，操作数从 env 或循环外取
    每生成一条新指令就登记 old → new
    从同一个 env 为全部头部 φ 读取旧回边表达式
    一次性把 nextState 赋给 state
```

i 和 s 必须同时更新。若 s 的公式使用旧 i，先把 i 替换成 i+1 再算 s 会多加一次。对 GEP、比较保留 sourceType 和 predicate。复制只在本函数内进行，C 不调用 B 的克隆器。未知 opcode、无法映射的循环外使用、会改变顺序的访存先跳过。初版可只对纯体开放，再严格按原次序复制已支持的普通访存，不重排相邻迭代。

### 8.3 两条路径

**小常量完全展开**。要求已精确证明迭代次数 N 且无回绕。用初值作为 state，在前置块末尾克隆 N 轮。N 为 0 时不复制体。将所有循环外使用对应到最终状态。出口有 φ 时按原退出边的值重映射，再把 pre 到 H 的边改到 exit。原循环变为不可达后批量清理。遇到体内定义在外部直接使用而无法确定最终值时，整次放弃。

**运行时边界的部分展开**。保留原循环做余数循环，可减少一次复杂的出口修复。推荐先手构 U=2 的图。

```text
pre → guard (n >= U?) ──否──────────────────┐
        │ 是                                 │
        ▼                                    ▼
      groupHeader (i <= n-U?) ──否──────→ tailPre → 原循环头 → 原出口
        │ 是              ▲
        ▼                 │
      groupBody (U 份体) ─┘
```

精确边表为 `guard.true → groupHeader`、`guard.false → tailPre`、`groupHeader.true → groupBody`、`groupBody → groupHeader`、`groupHeader.false → tailPre`。仅在 n ≥ U 的区域计算 n−U，防止有符号下溢。不要直接用可能溢出的 `i+U <= n`。

- groupHeader 的每个状态 φ 取 guard 的初值和 groupBody 最后一个副本的值。guard 的判断不读写程序内存。
- tailPre 的每个 φ 从 guard 取原初值，从 groupHeader 取处理完整组后的当前值。把原循环头来自 pre 的输入换成 tailPre 的相应值。原回边和原出口不变。
- n 为负或比 U 小时直接执行原循环。n 恰好是倍数时余数循环执行零次。先验证每个 φ 的前驱多重集，再做后续清理。

### 8.4 用边界输入验收

```c
int main0() {
    int n = read();
    int i = 0;
    int s = 0;
    while (i < n) {
        s = s + i;
        i = i + 1;
    }
    write(s);
    return 0;
}
```

| n | -1 | 0 | 1 | 2 | 3 | 4 | 5 | 7 | 8 | 9 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 结果 | 0 | 0 | 0 | 1 | 3 | 6 | 10 | 21 | 28 | 36 |

对 U=2、4 分别运行整张表。把体改成 `s=s*3+i` 检查顺序，再加一个内部提前返回的反例确认不展开。对 [control.spl](local-baseline/cases/control.spl) 运行 0、3、-2，输出分别为 20、14、20。它含嵌套循环和未必被提升的局部槽，必须允许安全跳过。

## 9. 交付给另外两人的测试数据

每项性能测试单独建 `local-baseline/bench/c/<id>/`，文件名统一为 `program.spl`、`reference.c`、`input.txt`、`expected.txt`。保留末尾换行。参考 C 声明 `int read(void); int write(int);`，定义 `int main0(void)`，链接仓库 Runtime。用明确的输入范围避免 C 有符号溢出，必要时显式使用无符号运算保持低 32 位。先算小输入的手工答案，再用独立参考校验大输入。把 I/O 放到热点循环外。

| 日期 | id | 设计与观察项 |
|---|---|---|
| Day 2 | `diamond` | 反复经过分支汇合与同值 φ，保留可观察结果 |
| Day 2 | `jump_chain` | 多层空语句块与跳转，检查跳转次数 |
| Day 2 | `dead_chain` | 循环内死乘加和有效累加并存，检查死链被删 |
| Day 3 | `matrix` | 有限维矩阵乘法，观察行地址与嵌套循环 |
| Day 3 | `stride` | 保证数组不越界的仿射下标，检查索引递推 |
| Day 3 | `unroll_tail` | 固定每轮代价，非整倍数边界，分别测 1、2、4 倍 |

C 新建本地 `local-baseline/bench.py`，读取上述目录并计入公开样例。Day 2 三人各 3 项加公开样例共 10 项，Day 3 再加 10 项。C 汇总 v2，B 汇总 v3。A 负责提供已接入的候选 JAR。约定从根目录执行下面的命令，第三行需等新脚本合入。

```bash
make test
python3 -B local-baseline/run.py --candidate target/project.jar
python3 -B local-baseline/bench.py --candidate target/project.jar --json target/bench.json
```

[现有脚本](local-baseline/README.md) 对三个额外程序做正确性回归，只给公开样例计时。新检出目录若缺 `local-baseline/artifacts/`，按该 README 从 `94fb30f` 重建原始快照。个人测试不需要该快照。新增报告约定顶层 `cases` 数组，每行有 `id, correct, c_ms, original_ms, candidate_ms, speedup, runs`，时间为平均 CPU 毫秒，`speedup = c_ms / candidate_ms`。错误行保留失败信息，耗时和比值填 `null`。报告同时记录提交、开关、CPU 核心和轮数。

性能对比用同一核心、Clang 19 `-O0`、预热后每版 10 轮，C 与候选交替先后，每次核对输出。原始 SPL 另作对照。个人验收关注“变换触发、反例保留、输出正确”，默认启用再看机器码与多轮时间。遵循 [项目要求](project6.pdf)，不改官方固定文件，不借用 LLVM 优化 Pass。

### 9.1 C 负责的计时入口

优先另建脚本，在 `local-baseline/` 中复用 [run.py](local-baseline/run.py) 里的 compile_spl、run 和 check。保留原脚本的用法，避免影响其他人回归。遍历时只认包含约定四个文件的目录，按成员和 id 排序，重复 id 或缺文件明确报错。原有控制流、数组和副作用回归不能重复计入性能数量。

```text
读取 --candidate 和 --json，取允许的逻辑核心并固定
将 examples/sample.* 与 local-baseline/cases/sample.c 配成首项
追加 bench/a、bench/b、bench/c 下的各项
每个 id 在独立临时目录
    编译 C、原始 SPL、候选 SPL，先 verify 再链接同一 Runtime
    预热并按字节核对输出，失败记录错误并跳过计时
    对 round = 0..9
        偶数轮 C 先、候选后，奇数轮交换
        原始 SPL 串行另测，不与这两者并跑
        保存每轮子进程 CPU 时间和输出检查结果
    报告平均时间与加速比，保留原始轮次供分析波动
```

当 A 还没给出合并 JAR，先用 Day 1 的 JAR 或自己已经接入的本地试验版本跑脚本，标记实际版本。个人 EmitC 的结果只用于自己的差分与汇编。报告不能把未接入的优化写成已参与评测。

### 9.2 v2 的报告交接

建议把汇总放到 `local-baseline/reports/v2.md`，JSON 留在 target。列出提交号、开关、工具版本、执行核心、是否全部通过、各项三组平均 CPU 时间、加速比与波动。把同一脚本和 JSON 字段交给 B，v3 由 B 接着汇总。测试机器有其他计时任务时串行测，避免互相影响。

## 10. 分阶段交付与故障定位

| 节点 | 时间安排 | 验收条件 |
|---|---|---|
| C0 | 首个独立提交，额外开销 | A 可构图和插入，B 可在调用前构造指令，Mem2Reg 仍通过 |
| C1 | 紧接 C0，额外开销 | B 可拆分调用点，平行边、自环与死环测试通过 |
| C2 | Day 2，1 h | SimplifyCFG 和 DCE 正反例，无需 A、B |
| C3 | Day 2，0.5 h 加脚本开销 | 10 项 v2 报告，确保确实使用合并版 |
| C4 | 1 h，可前移 | LoopInfo 和规范化，单回边、多入口、嵌套识别 |
| C5 | 1.5 h，可部分前移 | LICM 外提正例，零次循环不新增危险运算 |
| C6 | 2 h | 强度削弱的步长、初值、GEP 类型均正确 |
| C7 | 2 h | 完全展开、2/4 倍展开和边界矩阵，提前退出保留 |
| C8 | 0.5 h | 对比循环热点汇编，另 3 项基准交 B |

原预算 8.5 小时，未含两个公共接口提交及完整计时脚本。若时间紧，优先完成公共接口和每个变换的安全子集。先让纯整数循环通过全套测试，再扩大到复杂访存和多出口。

| 现象 | 首先检查 |
|---|---|
| LLVM 报 φ 前驱不符 | 按边计数，检查删边、拆块和出口重映射 |
| LLVM 报定义不支配使用 | 查看移动锚点、φ 对应前驱末尾和 preheader 可用值 |
| 零次迭代崩溃 | 检查除法、Load 或调用是否错误提前 |
| 奇数边界多一次或少一次 | 同时打印 groupHeader、tailPre 与原 H 的所有状态输入 |
| 展开后 IR 减少但时间更长 | 查看内层栈读写、代码体积和分支，比较关闭展开的版本 |

- [ ] 公共接口分两次提交并各附调用样例，C0 之后避免与 A 同改指令构造代码。
- [ ] 每个改图变换单独输出合法 IR，关掉 A、B 也能处理原始布尔链与平行边。
- [ ] 新循环结构通过零次、一次、奇数次、嵌套、提前返回和出口 φ 检查。
- [ ] 交给 A 可单独启用的 cfg、loop，交给 B 同一计时脚本、六项个人用例及 v2 报告格式。
