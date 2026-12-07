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

    private final IRBuilder out = new IRBuilder();
    private final SymbolTable symbols = new SymbolTable();
    private final TempNamer names = new TempNamer();

    // 第一遍扫描结果
    private final Map<String, Splc.StructDeclContext> structDecls = new LinkedHashMap<>();
    private final Map<String, Type> structTypes = new LinkedHashMap<>();
    private final List<Splc.GlobalVarDeclContext> globalVars = new ArrayList<>();
    private final List<Splc.FunctionDeclContext> functions = new ArrayList<>();

    // B、C 就绪后在这里挂接（先留 null 保护）
    // private ExprGen exprGen;
    // private StmtGen stmtGen;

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
            String slot = names.newTemp();
            out.emit(slot + " = alloca " + pt.toLLVMString());
            out.emit("store " + pt.toLLVMString() + " " + p + ", ptr " + slot);
            symbols.declare(new Symbol(sig.paramNames.get(i), pt, Symbol.Storage.PARAM, slot));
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
            // TODO(B): 由 B 的 ExprGen.emitValue 生成右值并 store
            // String val = exprGen.emitValue(ctx.localVarDef().expression());
            // out.emit("store " + t.toLLVMString() + " " + val + ", ptr " + slot);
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
        // TODO(B/C): 表达式语句，求值即可
        return null;
    }

    // ================= 表达式（B 接管前先占位） =================
    @Override public Void visitNumberExpr(Splc.NumberExprContext ctx)  { /* TODO(B) */ return null; }
    @Override public Void visitVarExpr(Splc.VarExprContext ctx)        { /* TODO(B) */ return null; }
    @Override public Void visitParenExpr(Splc.ParenExprContext ctx)    { /* TODO(B) */ return null; }
    @Override public Void visitCallExpr(Splc.CallExprContext ctx)      { /* TODO(B) */ return null; }
    @Override public Void visitArrayIndexExpr(Splc.ArrayIndexExprContext ctx) { /* TODO(B) */ return null; }
    @Override public Void visitMemberExpr(Splc.MemberExprContext ctx)  { /* TODO(B) */ return null; }
    @Override public Void visitUnaryExpr(Splc.UnaryExprContext ctx)    { /* TODO(B) */ return null; }
    @Override public Void visitMulDivModExpr(Splc.MulDivModExprContext ctx) { /* TODO(B) */ return null; }
    @Override public Void visitAddSubExpr(Splc.AddSubExprContext ctx)  { /* TODO(B) */ return null; }
    @Override public Void visitRelExpr(Splc.RelExprContext ctx)        { /* TODO(B) */ return null; }
    @Override public Void visitEqExpr(Splc.EqExprContext ctx)          { /* TODO(B) */ return null; }
    @Override public Void visitPowExpr(Splc.PowExprContext ctx)        { /* TODO(B) */ return null; }
    @Override public Void visitAssignExpr(Splc.AssignExprContext ctx)  { /* TODO(B) */ return null; }
    @Override public Void visitAndExpr(Splc.AndExprContext ctx)        { /* TODO(C) 短路 */ return null; }
    @Override public Void visitOrExpr(Splc.OrExprContext ctx)          { /* TODO(C) 短路 */ return null; }
}