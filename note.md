## Day 1
### M0-2
这部分重构了原先的代码。
与原先不同的是，增加了一种中间表示，这种表示的顶层为IRmodule，具体参照day1_plan的3.2节
截止目前，编译的流程主要分为两节：
首先是lowering，输入ANTLR语法树，输出IRModule。原本IRGenerator中的逻辑大多迁移到了此处。
接着是输出，由IRPrinter完成，只是简单地遍历并输出LLVM IR
