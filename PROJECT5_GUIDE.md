# CS323 Project 5：SPL 到 LLVM IR 代码生成

> 根据 `project5(Chinese).pdf` 整理为 Markdown 阅读版。课程 PDF 是详细要求的来源；若与 Starter README 有冲突，应向课程/助教确认。

## 一句话说明

你要在现有 SPL 编译器前端之后实现一个 Java 代码生成器：读取 ANTLR 解析出的 SPL 语法树，输出完整、有效的 LLVM IR；框架会验证 IR、编译并运行程序，再比较运行输出。

## 截止时间与成绩

- PDF 标注截止时间：**2026 年 12 月 13 日 23:59**；逾期不收，按截止前最后一次提交评测。
- 每组由一位成员提交。
- PDF 写明总成绩由 **OJ 评测 70% + 现场答辩 30%** 构成；答辩要解释设计、代码和测试流程，并回答问题，超时每分钟扣 1 分。
- **需要核实的差异：**当前 `README.md` 写的是 OJ 满分 100 分，没有提到答辩占比。请向课程方确认最终计分规则，以 PDF 和课程公告为准。

## 要实现的范围

1. **声明、类型和作用域**
   - 输出结构体类型、全局变量和函数定义。
   - 为局部变量分配存储；正确维护嵌套块的词法作用域和变量遮蔽。
   - 在生成函数体前登记函数签名，以便处理当前函数递归和先前定义函数的调用。
2. **表达式**
   - 整数常量、变量读取、赋值、函数调用。
   - 有符号算术、比较、一元运算及逻辑表达式。
   - 数组下标、多维数组、结构体成员访问和结构体整体赋值。
   - 正确区分表达式的**值**（Rvalue）和可写的**地址**（Lvalue）。
3. **语句与控制流**
   - 语句块、`if/else`、`while` 和 `return`。
   - 构造合法的 LLVM Basic Block；每个块必须由 `br`、`ret` 等终结指令结束。
   - `&&` 和 `||` 必须短路：若左侧已决定结果，不执行右侧表达式。
4. **函数和整个模块**
   - 参数、返回值、调用顺序与递归。
   - 标量参数按值传递；结构体参数保持 SPL 的值传递语义；数组参数在本框架中按地址传递。
   - 输出完整 LLVM 模块，并声明所用 Runtime 外部函数。

## 关键语义与 LLVM 表示

| SPL 概念 | 常见 LLVM IR 表示 |
|---|---|
| `int` | `i32` |
| `struct Point` | `%struct.Point = type { i32, ... }` |
| `int a[3]` | `[3 x i32]` |
| 局部变量 | `alloca` 创建地址，`load` 读取，`store` 写入 |
| 数组元素/结构体字段地址 | `getelementptr`（GEP） |
| 条件跳转 | Basic Block、`br`、`ret` |
| 比较结果 | `icmp` 产生 `i1`；需要作为 SPL 整数结果时转换为 `i32` 的 `0/1` |

运算符使用与 SPL 对应的有符号指令，例如 `add`、`sub`、`mul`、`sdiv`、`srem` 和 `icmp slt/sle/sgt/sge`。`^` 可调用固定 Runtime 的 `@__spl_pow`。SPL 没有独立布尔类型：条件中 `0` 为假、非零为真，比较和逻辑表达式的结果应符合 SPL 的整数 `0/1` 语义。

不能把 `&&` / `||` 实现为无条件计算两边的按位操作；右边可能有赋值或函数调用等副作用。可用条件分支和汇合块（必要时用 `phi`）实现短路。

数组和结构体的字段次序、嵌套类型及数组维度都必须保留，才能正确计算 GEP 地址。数组不能作为整体赋值目标；结构体整体赋值需要复制结构体值。

## 项目接口与可修改文件

- 主实现：[src/main/java/impl/IRGenerator.java](./src/main/java/impl/IRGenerator.java)
  - 固定框架调用 `new IRGenerator().generate(Splc.ProgramContext)`。
  - `generate()` 必须返回完整 LLVM IR 模块文本。
  - 当前文件只有 `visitProgram` 和 `visitFunctionDef` 的 TODO；表达式、语句和类型处理尚待实现。
- 可按需修改：[Splc.g4](./Splc.g4)
  - 可以整理规则、增加 Alternative Label（如 `# AddExpr`）或为运算符命名，方便 Visitor 处理。
  - 必须保留 `grammar Splc`、`program` 入口以及固定 Lexer 的兼容性；不能改变 SPL 语言、优先级、结合性和语义。
  - 改了 Grammar 后要重新构建，让 ANTLR 重新生成 Parser/Visitor。
- 可以在 `src/main/java/impl/` 中添加辅助 Java 文件。
- 固定框架文件不要提交修改：`SplLexer.g4`、`src/main/java/Main.java`、Runtime、构建和 OJ 脚本等。
- 提交 ZIP 只包含 `Splc.g4` 和 `src/main/java/impl/` 下的 Java 文件。

## 建议的实现顺序

1. 设计类型表示（整数、结构体、数组、函数签名）、符号表和作用域栈，并决定如何区分地址与值。
2. 先输出结构体/全局变量/函数签名，再生成函数体；预先登记当前函数签名以支持递归。
3. 实现局部变量、常量、变量读写、算术和比较；用小程序逐步检查生成的 IR。
4. 实现赋值、调用、数组/结构体地址计算；验证遮蔽、参数传递和复合类型。
5. 实现 `if`、`while`、`return` 和短路逻辑，特别检查已返回分支不能再追加普通指令或错误跳转。
6. 用所有样例和公开测试验证，再准备答辩：能解释类型/作用域设计、控制流生成、测试覆盖和关键实现选择。

这只是建议的推进顺序；无需生成与教师完全相同的 IR 文本，正确性和 SPL 运行语义才是重点。

## 本地构建与测试

环境要求：JDK 17+、ANTLR4 complete JAR、LLVM 19（`opt-19`、`clang-19`）、Python 3 和 GNU Make。ANTLR JAR 路径通过 `ANTLR_JAR` 指定。

```bash
make build ANTLR_JAR=/path/to/antlr.jar
make test ANTLR_JAR=/path/to/antlr.jar
make test-public ANTLR_JAR=/path/to/antlr.jar
make ir SOURCE=examples/hello.spl
make run SOURCE=examples/branch.spl STDIN=examples/branch.stdin
make check-data
```

- `make build`：重新生成 ANTLR 代码并编译 Java。
- `make test`：运行 5 个基础样例及 3 份公开正式测试；Starter 尚未实现代码生成，初始行为测试失败是预期的。
- `make ir` / `make run`：查看单个程序的 IR / 编译运行单个程序。
- 每份测试 SPL 程序只编译一次，再用多组独立输入运行；每次执行时限为 5 秒。
- 公开测试位于 `testcases/project5/in/` 和 `testcases/project5/out/`；隐藏测试还会覆盖复合类型、数组、递归、控制流和算法组合。

完成后运行：

```bash
make handin
```

生成并提交 `submission.zip`，不要上传整个 Starter 压缩包。
