package impl;

import generated.Splc;
import generated.SplcBaseVisitor;
import java.util.*;

/**
 * Walks the SPL parse tree and emits one complete LLVM IR module:
 * struct types, globals and function signatures first, then function bodies.
 */
public class IRGenerator extends SplcBaseVisitor<Void> {

    private enum ResultKind { VALUE, ADDRESS }

    private record Value(Type type, String operand, ResultKind kind) {}

    private final IRBuilder out = new IRBuilder();
    private final SymbolTable symbols = new SymbolTable();
    private final TempNamer names = new TempNamer();

    // state of the function currently being emitted
    private String currentBlock = "entry";        // label of the open block, no '%'
    private boolean terminated = false;           // current block already ends in ret/br
    private Type currentReturnType = Type.intType();

    // filled by the declaration pass
    private final Map<String, Splc.StructDeclContext> structDecls = new LinkedHashMap<>();
    private final Map<String, Type> structTypes = new LinkedHashMap<>();
    private final List<Splc.GlobalVarDeclContext> globalVars = new ArrayList<>();
    private final List<Splc.FunctionDeclContext> functions = new ArrayList<>();

    /** Framework entry point: returns the complete module text. */
    public String generate(Splc.ProgramContext tree) {
        // pass 1: collect declarations and register function signatures
        collectGlobals(tree);

        // module header and runtime declarations
        out.emitRuntimeDeclares();

        // struct types, resolved on demand
        emitStructTypes();

        // global variables
        for (Splc.GlobalVarDeclContext g : globalVars) emitGlobalVar(g);

        // function bodies
        for (Splc.FunctionDeclContext f : functions) visitFunctionDecl(f);

        return out.finish();
    }

    // declaration pass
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
        // placeholders, resolved recursively in emitStructTypes
        for (String name : structDecls.keySet()) structTypes.put(name, null);

        // register signatures up front so recursion and forward calls work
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

    // type resolution
    private Type resolveType(Splc.TypeContext t) {
        if (t.INT() != null) return Type.intType();
        return structType(t.Identifier().getText());
    }

    private Type structType(String name) {
        if (!structTypes.containsKey(name))
            throw new IllegalStateException("unknown struct: " + name);
        return resolveStruct(name, new HashSet<>());
    }

    /** Dimensions wrap right to left: int a[2][3] is [2 x [3 x i32]]. */
    private Type resolveVariableDeclType(Splc.VariableDeclContext v) {
        Type base = resolveType(v.type());
        List<Splc.ArrayDimensionContext> dims = v.arrayDimension();
        for (int i = dims.size() - 1; i >= 0; i--) {
            int n = Integer.parseInt(dims.get(i).Number().getText());
            base = Type.arrayType(base, n);
        }
        return base;
    }

    // struct types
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
            // a field type may reference a struct not resolved yet; recursion handles it
            ftypes.add(resolveVariableDeclType(v));
        }
        Type t = Type.structType(name, fnames, ftypes);
        structTypes.put(name, t);
        visiting.remove(name);
        return t;
    }

    // global variables
    private void emitGlobalVar(Splc.GlobalVarDeclContext g) {
        Splc.VariableDeclContext v = g.globalVarDef().variableDecl();
        Type t = resolveVariableDeclType(v);
        String name = v.Identifier().getText();
        out.emitRaw("@" + name + " = global " + t.toLLVMString() + " zeroinitializer");
        symbols.declareGlobal(new Symbol(name, t, Symbol.Storage.GLOBAL, "@" + name));
    }

    // function definitions
    @Override
    public Void visitFunctionDecl(Splc.FunctionDeclContext ctx) {
        Splc.FunctionDefContext fd = ctx.functionDef();
        String fname = fd.Identifier().getText();
        FunctionSig sig = symbols.lookupFunction(fname);
        if (sig == null) throw new IllegalStateException("missing function sig: " + fname);

        out.emitRaw(sig.toDefineHeader());   // define i32 @fact(i32 %p0) {
        beginBlock("entry");
        currentReturnType = sig.returnType;

        symbols.resetFunctionScopes();
        names.reset();

        // parameters: alloca, store the incoming value and register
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

        // function body
        visit(fd.block());

        // only add a fallback return if the last block is still open
        if (!terminated) {
            out.emit("ret " + sig.returnType.toLLVMString()
                    + (sig.returnType.isInt() ? " 0" : " zeroinitializer"));
        }
        out.emitRaw("}");
        out.emitRaw("");
        return null;
    }

    // blocks and local variables
    @Override
    public Void visitBlockStmt(Splc.BlockStmtContext ctx) {
        ensureOpenBlock(); // code after a return goes into a fresh unreachable block
        symbols.enterScope();
        visit(ctx.block());
        symbols.exitScope();
        return null;
    }

    @Override
    public Void visitLocalVarStmt(Splc.LocalVarStmtContext ctx) {
        ensureOpenBlock();
        Splc.VariableDeclContext v = ctx.localVarDef().variableDecl();
        Type t = resolveVariableDeclType(v);
        String name = v.Identifier().getText();
        String slot = names.newTemp();
        out.emit(slot + " = alloca " + t.toLLVMString());
        symbols.declare(new Symbol(name, t, Symbol.Storage.LOCAL, slot));

        // optional initializer
        if (ctx.localVarDef().expression() != null) {
            Value value = emitValue(ctx.localVarDef().expression());
            requireSameType(t, value.type(), "initializer for " + name);
            if (value.kind() == ResultKind.ADDRESS)
                throw new IllegalStateException("array value cannot initialize " + name);
            out.emit("store " + t.toLLVMString() + " " + value.operand() + ", ptr " + slot);
        }
        return null;
    }

    // statements and control flow
    @Override
    public Void visitIfStmt(Splc.IfStmtContext ctx) {
        ensureOpenBlock();
        String condition = emitCondition(ctx.ifStatement().expression(), "if condition");
        String thenLabel = names.newBlock();
        String mergeLabel = names.newBlock();
        boolean hasElse = ctx.ifStatement().block().size() > 1;
        String elseLabel = hasElse ? names.newBlock() : mergeLabel;

        branchCond(condition, thenLabel, elseLabel);

        beginBlock(thenLabel);
        emitScopedBlock(ctx.ifStatement().block(0));
        branchIfOpen(mergeLabel);

        if (hasElse) {
            beginBlock(elseLabel);
            emitScopedBlock(ctx.ifStatement().block(1));
            branchIfOpen(mergeLabel);
        }

        // no predecessors if both branches returned, which is still valid LLVM
        beginBlock(mergeLabel);
        return null;
    }

    @Override
    public Void visitWhileStmt(Splc.WhileStmtContext ctx) {
        ensureOpenBlock();
        String condLabel = names.newBlock();
        String bodyLabel = names.newBlock();
        String exitLabel = names.newBlock();

        branchIfOpen(condLabel);

        beginBlock(condLabel);
        String condition = emitCondition(ctx.whileStatement().expression(), "while condition");
        branchCond(condition, bodyLabel, exitLabel);

        beginBlock(bodyLabel);
        emitScopedBlock(ctx.whileStatement().block());
        branchIfOpen(condLabel);

        beginBlock(exitLabel);
        return null;
    }

    @Override
    public Void visitReturnStmt(Splc.ReturnStmtContext ctx) {
        ensureOpenBlock();
        Value value = emitValue(ctx.returnStatement().expression());
        requireSameType(currentReturnType, value.type(), "return value");
        if (value.kind() == ResultKind.ADDRESS)
            throw new IllegalStateException("cannot return an array");
        out.emit("ret " + currentReturnType.toLLVMString() + " " + value.operand());
        terminated = true;
        return null;
    }

    @Override
    public Void visitExprStmt(Splc.ExprStmtContext ctx) {
        ensureOpenBlock();
        emitValue(ctx.expressionStatement().expression());
        return null;
    }

    // basic block helpers
    /** Opens a new basic block at the given label. */
    private void beginBlock(String label) {
        out.emitLabel(label);
        currentBlock = label;
        terminated = false;
    }

    /** Adds an unconditional branch to target unless the block already ends. */
    private void branchIfOpen(String target) {
        if (!terminated) {
            out.emit("br label %" + target);
            terminated = true;
        }
    }

    /** Emits a conditional branch, which terminates the block. */
    private void branchCond(String condition, String ifTrue, String ifFalse) {
        out.emit("br i1 " + condition + ", label %" + ifTrue + ", label %" + ifFalse);
        terminated = true;
    }

    /** Keeps the IR valid by opening an unreachable block for dead code. */
    private void ensureOpenBlock() {
        if (terminated) beginBlock(names.newBlock());
    }

    /** Evaluates an SPL condition (non-zero is true) to an i1 operand. */
    private String emitCondition(Splc.ExpressionContext expression, String context) {
        Value value = requireInt(emitValue(expression), context);
        String bit = names.newTemp();
        out.emit(bit + " = icmp ne i32 " + value.operand() + ", 0");
        return bit;
    }

    /** Emits an if/while body in its own lexical scope. */
    private void emitScopedBlock(Splc.BlockContext block) {
        symbols.enterScope();
        visit(block);
        symbols.exitScope();
    }

    /** Short-circuit && / ||: the right side is skipped once the left decides. */
    private Value emitShortCircuit(Splc.ExpressionContext leftExpression,
                                   Splc.ExpressionContext rightExpression, boolean isAnd) {
        String condition = emitCondition(leftExpression, "logical operand");
        String shortEdge = currentBlock;
        String rhsLabel = names.newBlock();
        String mergeLabel = names.newBlock();
        if (isAnd) branchCond(condition, rhsLabel, mergeLabel);
        else       branchCond(condition, mergeLabel, rhsLabel);

        beginBlock(rhsLabel);
        String rhsCondition = emitCondition(rightExpression, "logical operand");
        String rhsValue = names.newTemp();
        out.emit(rhsValue + " = zext i1 " + rhsCondition + " to i32");
        String rhsEdge = currentBlock;
        branchIfOpen(mergeLabel);

        beginBlock(mergeLabel);
        String result = names.newTemp();
        out.emit(result + " = phi i32 [ " + (isAnd ? "0" : "1") + ", %" + shortEdge
                + " ], [ " + rhsValue + ", %" + rhsEdge + " ]");
        return new Value(Type.intType(), result, ResultKind.VALUE);
    }

    // expression values and lvalue addresses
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
        if (expression instanceof Splc.AndExprContext ctx)
            return emitShortCircuit(ctx.expression(0), ctx.expression(1), true);
        if (expression instanceof Splc.OrExprContext ctx)
            return emitShortCircuit(ctx.expression(0), ctx.expression(1), false);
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
    @Override public Void visitAndExpr(Splc.AndExprContext ctx)        { emitValue(ctx); return null; }
    @Override public Void visitOrExpr(Splc.OrExprContext ctx)          { emitValue(ctx); return null; }
}