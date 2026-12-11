package impl;

import generated.Splc;
import generated.SplcBaseVisitor;
import java.util.*;

/**
 * A 负责的模块级代码生成：
 *  - 模块头 + Runtime declare
 *  - 结构体类型（按依赖顺序）
 *  - 全局变量
 *  - 函数签名预登记（支持递归/前向调用）
 *  - 函数入口参数 alloca/store、局部变量 alloca、块作用域
 *
 * 表达式与语句的具体生成由 B 的 ExprGen、C 的 StmtGen 接管；
 * 本类保留 visitXxxExpr / visitXxxStmt 的挂接点。
 */
public class IRGenerator extends SplcBaseVisitor<Void> {

    private enum ResultKind { VALUE, ADDRESS }

    private record Value(Type type, String operand, ResultKind kind) {}

    private final IRBuilder out = new IRBuilder();
    private final SymbolTable symbols = new SymbolTable();
    private final TempNamer names = new TempNamer();

    // 第一遍扫描结果
    private final Map<String, Splc.StructDeclContext> structDecls = new LinkedHashMap<>();
    private final Map<String, Type> structTypes = new LinkedHashMap<>();
    private final List<Splc.GlobalVarDeclContext> globalVars = new ArrayList<>();
    private final List<Splc.FunctionDeclContext> functions = new ArrayList<>();

    /** 固定框架唯一接口。 */
    public String generate(Splc.ProgramContext tree) {
        // 1. 第一遍：收集声明、登记函数签名
        collectGlobals(tree);

        // 2. 模块头 + Runtime declare
        out.emitRuntimeDeclares();

        // 3. 结构体类型（先解析再输出）
        emitStructTypes();

        // 4. 全局变量
        for (Splc.GlobalVarDeclContext g : globalVars) emitGlobalVar(g);

        // 5. 函数定义
        for (Splc.FunctionDeclContext f : functions) visitFunctionDecl(f);

        return out.finish();
    }

    // ================= 第一遍扫描 =================
    private void collectGlobals(Splc.ProgramContext tree) {
        for (Splc.GlobalDefContext g : tree.globalDef()) {
            if (g instanceof Splc.StructDeclContext s) {
                structDecls.put(s.structDef().Identifier().getText(), s);
            } else if (g instanceof Splc.GlobalVarDeclContext v) {
                globalVars.add(v);
            } else if (g instanceof Splc.FunctionDeclContext f) {
                functions.add(f);
            }
        }
        // 先占位，emitStructTypes 里递归解析
        for (String name : structDecls.keySet()) structTypes.put(name, null);

        // 登记所有函数签名（支持递归、前向调用）
        for (Splc.FunctionDeclContext f : functions) {
            Splc.FunctionDefContext fd = f.functionDef();
            Type ret = resolveType(fd.type());
            List<Type> pts = new ArrayList<>();
            List<String> pns = new ArrayList<>();
            if (fd.parameterList() != null) {
                for (Splc.ParameterContext p : fd.parameterList().parameter()) {
                    pts.add(resolveVariableDeclType(p.variableDecl()));
                    pns.add(p.variableDecl().Identifier().getText());
                }
            }
            symbols.declareFunction(new FunctionSig(fd.Identifier().getText(), ret, pts, pns));
        }
    }

    // ================= 类型解析 =================
    private Type resolveType(Splc.TypeContext t) {
        if (t.INT() != null) return Type.intType();
        return structType(t.Identifier().getText());
    }

    private Type structType(String name) {
        if (!structTypes.containsKey(name))
            throw new IllegalStateException("unknown struct: " + name);
        return resolveStruct(name, new HashSet<>());
    }

    /** variableDecl: type Identifier arrayDimension*，维度从右往左包。 */
    private Type resolveVariableDeclType(Splc.VariableDeclContext v) {
        Type base = resolveType(v.type());
        List<Splc.ArrayDimensionContext> dims = v.arrayDimension();
        for (int i = dims.size() - 1; i >= 0; i--) {
            int n = Integer.parseInt(dims.get(i).Number().getText());
            base = Type.arrayType(base, n);
        }
        return base;
    }

    // ================= 结构体类型 =================
    private void emitStructTypes() {
        for (String name : structDecls.keySet()) resolveStruct(name, new HashSet<>());
        for (var e : structTypes.entrySet()) {
            out.emitStructType(e.getKey(), e.getValue().fieldTypes());
        }
        out.emitRaw("");
    }

    private Type resolveStruct(String name, Set<String> visiting) {
        Type cached = structTypes.get(name);
        if (cached != null) return cached;
        if (!visiting.add(name)) throw new IllegalStateException("recursive struct: " + name);
        Splc.StructDeclContext s = structDecls.get(name);
        if (s == null) throw new IllegalStateException("unknown struct: " + name);
        List<String> fnames = new ArrayList<>();
        List<Type> ftypes = new ArrayList<>();
        for (Splc.FieldDefContext f : s.structDef().fieldDef()) {
            Splc.VariableDeclContext v = f.variableDecl();
            fnames.add(v.Identifier().getText());
            // 字段类型可能引用尚未解析的 struct，递归会处理
            ftypes.add(resolveVariableDeclType(v));
        }
        Type t = Type.structType(name, fnames, ftypes);
        structTypes.put(name, t);
        visiting.remove(name);
        return t;
    }

    // ================= 全局变量 =================
    private void emitGlobalVar(Splc.GlobalVarDeclContext g) {
        Splc.VariableDeclContext v = g.globalVarDef().variableDecl();
        Type t = resolveVariableDeclType(v);
        String name = v.Identifier().getText();
        out.emitRaw("@" + name + " = global " + t.toLLVMString() + " zeroinitializer");
        symbols.declareGlobal(new Symbol(name, t, Symbol.Storage.GLOBAL, "@" + name));
    }

    // ================= 函数定义 =================
    @Override
    public Void visitFunctionDecl(Splc.FunctionDeclContext ctx) {
        Splc.FunctionDefContext fd = ctx.functionDef();
        String fname = fd.Identifier().getText();
        FunctionSig sig = symbols.lookupFunction(fname);
        if (sig == null) throw new IllegalStateException("missing function sig: " + fname);

        out.emitRaw(sig.toDefineHeader());   // define i32 @fact(i32 %p0) {
        out.emitLabel("entry");

        symbols.resetFunctionScopes();
        names.reset();

        // 参数：alloca + store，登记为 PARAM
        for (int i = 0; i < sig.paramTypes.size(); i++) {
            Type pt = sig.paramTypes.get(i);
            String p = "%p" + i;
            if (pt.isArray()) {
                symbols.declare(new Symbol(sig.paramNames.get(i), pt, Symbol.Storage.PARAM, p));
            } else {
                String slot = names.newTemp();
                out.emit(slot + " = alloca " + pt.toLLVMString());
                out.emit("store " + pt.toLLVMString() + " " + p + ", ptr " + slot);
                symbols.declare(new Symbol(sig.paramNames.get(i), pt, Symbol.Storage.PARAM, slot));
            }
        }

        // 函数体（A 先只处理局部变量声明与块作用域；表达式/语句委托 B、C）
        visit(fd.block());

        // 兜底 ret（SPL 函数体应都有 return；C 实现 return 后可移除或保留为不可达）
        out.emit("ret i32 0");
        out.emitRaw("}");
        out.emitRaw("");
        return null;
    }

    // ================= 块与局部变量（A 负责） =================
    @Override
    public Void visitBlockStmt(Splc.BlockStmtContext ctx) {
        symbols.enterScope();
        visit(ctx.block());
        symbols.exitScope();
        return null;
    }

    @Override
    public Void visitLocalVarStmt(Splc.LocalVarStmtContext ctx) {
        Splc.VariableDeclContext v = ctx.localVarDef().variableDecl();
        Type t = resolveVariableDeclType(v);
        String name = v.Identifier().getText();
        String slot = names.newTemp();
        out.emit(slot + " = alloca " + t.toLLVMString());
        symbols.declare(new Symbol(name, t, Symbol.Storage.LOCAL, slot));

        // 可选初始化：等 B 的 emitValue 就绪后接
        if (ctx.localVarDef().expression() != null) {
            Value value = emitValue(ctx.localVarDef().expression());
            requireSameType(t, value.type(), "initializer for " + name);
            if (value.kind() == ResultKind.ADDRESS)
                throw new IllegalStateException("array value cannot initialize " + name);
            out.emit("store " + t.toLLVMString() + " " + value.operand() + ", ptr " + slot);
        }
        return null;
    }

    // ================= 语句分派（C 接管前先占位） =================
    @Override
    public Void visitIfStmt(Splc.IfStmtContext ctx) {
        // TODO(C): stmtGen.emitIf(ctx);
        return null;
    }

    @Override
    public Void visitWhileStmt(Splc.WhileStmtContext ctx) {
        // TODO(C): stmtGen.emitWhile(ctx);
        return null;
    }

    @Override
    public Void visitReturnStmt(Splc.ReturnStmtContext ctx) {
        // TODO(C): stmtGen.emitReturn(ctx);
        return null;
    }

    @Override
    public Void visitExprStmt(Splc.ExprStmtContext ctx) {
        emitValue(ctx.expressionStatement().expression());
        return null;
    }

    // ================= 表达式与左值地址 =================
    private Value emitValue(Splc.ExpressionContext expression) {
        if (expression instanceof Splc.NumberExprContext ctx)
            return new Value(Type.intType(), ctx.Number().getText(), ResultKind.VALUE);
        if (expression instanceof Splc.VarExprContext ctx) {
            Symbol symbol = lookupVariable(ctx.Identifier().getText());
            if (symbol.type.isArray())
                return new Value(symbol.type, symbol.llvmName, ResultKind.ADDRESS);
            return load(new Value(symbol.type, symbol.llvmName, ResultKind.ADDRESS));
        }
        if (expression instanceof Splc.ParenExprContext ctx)
            return emitValue(ctx.expression());
        if (expression instanceof Splc.CallExprContext ctx)
            return emitCall(ctx);
        if (expression instanceof Splc.ArrayIndexExprContext
                || expression instanceof Splc.MemberExprContext)
            return load(emitAddress(expression));
        if (expression instanceof Splc.UnaryExprContext ctx) {
            Value operand = requireInt(emitValue(ctx.expression()), "unary operator");
            return switch (ctx.op.getType()) {
                case Splc.PLUS -> operand;
                case Splc.MINUS -> {
                    String result = names.newTemp();
                    out.emit(result + " = sub i32 0, " + operand.operand());
                    yield new Value(Type.intType(), result, ResultKind.VALUE);
                }
                case Splc.NOT -> {
                    String comparison = names.newTemp();
                    out.emit(comparison + " = icmp eq i32 " + operand.operand() + ", 0");
                    String result = names.newTemp();
                    out.emit(result + " = zext i1 " + comparison + " to i32");
                    yield new Value(Type.intType(), result, ResultKind.VALUE);
                }
                default -> throw new IllegalStateException("unknown unary operator: " + ctx.op.getText());
            };
        }
        if (expression instanceof Splc.MulDivModExprContext ctx) {
            Value left = requireInt(emitValue(ctx.expression(0)), "binary operator");
            Value right = requireInt(emitValue(ctx.expression(1)), "binary operator");
            String instruction = switch (ctx.op.getType()) {
                case Splc.MUL -> "mul";
                case Splc.DIV -> "sdiv";
                case Splc.MOD -> "srem";
                default -> throw new IllegalStateException("unknown arithmetic operator: " + ctx.op.getText());
            };
            return emitBinaryInt(instruction, left, right);
        }
        if (expression instanceof Splc.AddSubExprContext ctx) {
            Value left = requireInt(emitValue(ctx.expression(0)), "binary operator");
            Value right = requireInt(emitValue(ctx.expression(1)), "binary operator");
            return emitBinaryInt(ctx.op.getType() == Splc.PLUS ? "add" : "sub", left, right);
        }
        if (expression instanceof Splc.RelExprContext ctx)
            return emitComparison(ctx.expression(0), ctx.expression(1), ctx.op.getType());
        if (expression instanceof Splc.EqExprContext ctx)
            return emitComparison(ctx.expression(0), ctx.expression(1), ctx.op.getType());
        if (expression instanceof Splc.PowExprContext ctx) {
            Value left = requireInt(emitValue(ctx.expression(0)), "power operator");
            Value right = requireInt(emitValue(ctx.expression(1)), "power operator");
            String result = names.newTemp();
            out.emit(result + " = call i32 @__spl_pow(i32 " + left.operand()
                    + ", i32 " + right.operand() + ")");
            return new Value(Type.intType(), result, ResultKind.VALUE);
        }
        if (expression instanceof Splc.AssignExprContext ctx) {
            Value destination = emitAddress(ctx.expression(0));
            if (destination.type().isArray())
                throw new IllegalStateException("arrays cannot be assigned as whole values");
            Value value = emitValue(ctx.expression(1));
            requireSameType(destination.type(), value.type(), "assignment");
            if (value.kind() == ResultKind.ADDRESS)
                throw new IllegalStateException("cannot assign an array address as a value");
            out.emit("store " + destination.type().toLLVMString() + " "
                    + value.operand() + ", ptr " + destination.operand());
            return value;
        }
        if (expression instanceof Splc.AndExprContext || expression instanceof Splc.OrExprContext)
            throw new IllegalStateException("&& and || must be emitted with short-circuit control flow");
        throw new IllegalStateException("unsupported expression: " + expression.getText());
    }

    private Value emitAddress(Splc.ExpressionContext expression) {
        if (expression instanceof Splc.ParenExprContext ctx)
            return emitAddress(ctx.expression());
        if (expression instanceof Splc.VarExprContext ctx) {
            Symbol symbol = lookupVariable(ctx.Identifier().getText());
            return new Value(symbol.type, symbol.llvmName, ResultKind.ADDRESS);
        }
        if (expression instanceof Splc.ArrayIndexExprContext ctx) {
            Value base = emitAddress(ctx.expression(0));
            if (!base.type().isArray())
                throw new IllegalStateException("subscripted expression is not an array");
            Value index = requireInt(emitValue(ctx.expression(1)), "array index");
            String pointer = names.newTemp();
            out.emit(pointer + " = getelementptr inbounds " + base.type().toLLVMString()
                    + ", ptr " + base.operand() + ", i32 0, i32 " + index.operand());
            return new Value(base.type().elementType(), pointer, ResultKind.ADDRESS);
        }
        if (expression instanceof Splc.MemberExprContext ctx) {
            Value base = emitAddress(ctx.expression());
            if (!base.type().isStruct())
                throw new IllegalStateException("member access requires a struct value");
            String fieldName = ctx.Identifier().getText();
            int index = base.type().fieldIndex(fieldName);
            Type fieldType = base.type().fieldType(index);
            String pointer = names.newTemp();
            out.emit(pointer + " = getelementptr inbounds " + base.type().toLLVMString()
                    + ", ptr " + base.operand() + ", i32 0, i32 " + index);
            return new Value(fieldType, pointer, ResultKind.ADDRESS);
        }
        throw new IllegalStateException("expression is not assignable: " + expression.getText());
    }

    private Value emitCall(Splc.CallExprContext ctx) {
        String name = ctx.Identifier().getText();
        List<Splc.ExpressionContext> arguments = ctx.argumentList() == null
                ? List.of() : ctx.argumentList().expression();
        if (name.equals("read")) {
            requireArity(name, arguments.size(), 0);
            String result = names.newTemp();
            out.emit(result + " = call i32 @read()");
            return new Value(Type.intType(), result, ResultKind.VALUE);
        }
        if (name.equals("write")) {
            requireArity(name, arguments.size(), 1);
            Value argument = requireInt(emitValue(arguments.get(0)), "write argument");
            String result = names.newTemp();
            out.emit(result + " = call i32 @write(i32 " + argument.operand() + ")");
            return new Value(Type.intType(), result, ResultKind.VALUE);
        }

        FunctionSig signature = symbols.lookupFunction(name);
        if (signature == null)
            throw new IllegalStateException("unknown function: " + name);
        requireArity(name, arguments.size(), signature.paramTypes.size());
        List<String> operands = new ArrayList<>();
        for (int i = 0; i < arguments.size(); i++) {
            Type parameterType = signature.paramTypes.get(i);
            if (parameterType.isArray()) {
                Value argument = emitAddress(arguments.get(i));
                requireSameType(parameterType, argument.type(), "argument " + (i + 1) + " of " + name);
                operands.add("ptr " + argument.operand());
            } else {
                Value argument = emitValue(arguments.get(i));
                requireSameType(parameterType, argument.type(), "argument " + (i + 1) + " of " + name);
                operands.add(parameterType.toLLVMString() + " " + argument.operand());
            }
        }
        String result = names.newTemp();
        out.emit(result + " = call " + signature.returnType.toLLVMString() + " @" + name
                + "(" + String.join(", ", operands) + ")");
        return new Value(signature.returnType, result, ResultKind.VALUE);
    }

    private Value emitComparison(Splc.ExpressionContext leftExpression,
                                 Splc.ExpressionContext rightExpression, int operator) {
        Value left = emitValue(leftExpression);
        Value right = emitValue(rightExpression);
        requireSameType(left.type(), right.type(), "comparison");
        if (!left.type().isInt() || left.kind() == ResultKind.ADDRESS
                || right.kind() == ResultKind.ADDRESS)
            throw new IllegalStateException("comparison operands must be integers");
        String predicate = switch (operator) {
            case Splc.LT -> "slt";
            case Splc.LE -> "sle";
            case Splc.GT -> "sgt";
            case Splc.GE -> "sge";
            case Splc.EQ -> "eq";
            case Splc.NEQ -> "ne";
            default -> throw new IllegalStateException("unknown comparison operator");
        };
        String comparison = names.newTemp();
        out.emit(comparison + " = icmp " + predicate + " i32 "
                + left.operand() + ", " + right.operand());
        String result = names.newTemp();
        out.emit(result + " = zext i1 " + comparison + " to i32");
        return new Value(Type.intType(), result, ResultKind.VALUE);
    }

    private Value emitBinaryInt(String instruction, Value left, Value right) {
        String result = names.newTemp();
        out.emit(result + " = " + instruction + " i32 "
                + left.operand() + ", " + right.operand());
        return new Value(Type.intType(), result, ResultKind.VALUE);
    }

    private Value load(Value address) {
        if (address.type().isArray())
            return new Value(address.type(), address.operand(), ResultKind.ADDRESS);
        String result = names.newTemp();
        out.emit(result + " = load " + address.type().toLLVMString()
                + ", ptr " + address.operand());
        return new Value(address.type(), result, ResultKind.VALUE);
    }

    private Value requireInt(Value value, String context) {
        if (!value.type().isInt() || value.kind() == ResultKind.ADDRESS)
            throw new IllegalStateException(context + " requires an integer value");
        return value;
    }

    private Symbol lookupVariable(String name) {
        Symbol symbol = symbols.lookup(name);
        if (symbol == null) throw new IllegalStateException("unknown variable: " + name);
        return symbol;
    }

    private void requireSameType(Type expected, Type actual, String context) {
        if (!expected.isSameAs(actual))
            throw new IllegalStateException(context + " has type "
                    + actual.toLLVMString() + ", expected " + expected.toLLVMString());
    }

    private void requireArity(String function, int actual, int expected) {
        if (actual != expected)
            throw new IllegalStateException(function + " expects " + expected
                    + " arguments, got " + actual);
    }

    @Override public Void visitNumberExpr(Splc.NumberExprContext ctx)  { emitValue(ctx); return null; }
    @Override public Void visitVarExpr(Splc.VarExprContext ctx)        { emitValue(ctx); return null; }
    @Override public Void visitParenExpr(Splc.ParenExprContext ctx)    { emitValue(ctx); return null; }
    @Override public Void visitCallExpr(Splc.CallExprContext ctx)      { emitValue(ctx); return null; }
    @Override public Void visitArrayIndexExpr(Splc.ArrayIndexExprContext ctx) { emitValue(ctx); return null; }
    @Override public Void visitMemberExpr(Splc.MemberExprContext ctx)  { emitValue(ctx); return null; }
    @Override public Void visitUnaryExpr(Splc.UnaryExprContext ctx)    { emitValue(ctx); return null; }
    @Override public Void visitMulDivModExpr(Splc.MulDivModExprContext ctx) { emitValue(ctx); return null; }
    @Override public Void visitAddSubExpr(Splc.AddSubExprContext ctx)  { emitValue(ctx); return null; }
    @Override public Void visitRelExpr(Splc.RelExprContext ctx)        { emitValue(ctx); return null; }
    @Override public Void visitEqExpr(Splc.EqExprContext ctx)          { emitValue(ctx); return null; }
    @Override public Void visitPowExpr(Splc.PowExprContext ctx)        { emitValue(ctx); return null; }
    @Override public Void visitAssignExpr(Splc.AssignExprContext ctx)  { emitValue(ctx); return null; }
    @Override public Void visitAndExpr(Splc.AndExprContext ctx)        { /* TODO(C) 短路 */ return null; }
    @Override public Void visitOrExpr(Splc.OrExprContext ctx)          { /* TODO(C) 短路 */ return null; }
}