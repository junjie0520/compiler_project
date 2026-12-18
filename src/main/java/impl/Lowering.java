package impl;

import generated.Splc;
import generated.SplcBaseVisitor;
import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.IRBuilder;
import impl.ir.IRModule;
import impl.ir.IRType;
import impl.ir.Instruction;
import impl.ir.Instruction.Opcode;
import impl.ir.Instruction.Predicate;
import impl.ir.PhiInst;
import impl.ir.Value;
import impl.ir.ZeroInitializer;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.IRType.Scalar.PTR;

/** Translates the SPL parse tree into the unoptimized, structured IR. */
public final class Lowering {
    public IRModule lower(Splc.ProgramContext tree) {
        return new Translation().lower(tree);
    }

    /** The SPL type is needed alongside an IR value, particularly for opaque array addresses. */
    private record TypedValue(Type type, Value operand) {}

    private record AddressPath(TypedValue base, Type type) {}

    private static final class Translation extends SplcBaseVisitor<Void> {
        private final IRModule module = new IRModule();
        private final SymbolTable symbols = new SymbolTable();
        private final Map<String, Splc.StructDefContext> structDecls = new LinkedHashMap<>();
        private final Map<String, Type> structTypes = new LinkedHashMap<>();
        private final Set<String> resolvingStructs = new HashSet<>();

        private IRBuilder builder;
        private IRBuilder entryBuilder;
        private FunctionSig currentFunction;
        private Function power;
        private int loopDepth;

        IRModule lower(Splc.ProgramContext tree) {
            declareFunction("read", Type.intType(), List.of(), List.of());
            declareFunction("write", Type.intType(), List.of(Type.intType()), List.of("value"));
            power = module.addFunction("__spl_pow", I32, List.of(I32, I32));

            collectGlobals(tree);
            for (Splc.GlobalDefContext declaration : tree.globalDef()) {
                if (declaration instanceof Splc.FunctionDeclContext function) visitFunctionDecl(function);
            }
            return module;
        }

        private void collectGlobals(Splc.ProgramContext tree) {
            for (Splc.GlobalDefContext declaration : tree.globalDef()) {
                if (declaration instanceof Splc.StructDeclContext struct) {
                    Splc.StructDefContext definition = struct.structDef();
                    structDecls.put(definition.Identifier().getText(), definition);
                }
            }
            for (String name : structDecls.keySet()) {
                Type type = resolveStruct(name);
                module.defineStruct(name, type.fieldTypes().stream().map(IRType::fromSPL).toList());
            }
            for (Splc.GlobalDefContext declaration : tree.globalDef()) {
                if (declaration instanceof Splc.GlobalVarDeclContext global) {
                    declareGlobalVar(global.globalVarDef().variableDecl());
                } else if (declaration instanceof Splc.FunctionDeclContext function) {
                    declareFunction(function.functionDef());
                }
            }
        }

        private void declareGlobalVar(Splc.VariableDeclContext declaration) {
            Type type = resolveVariableDeclType(declaration);
            String name = declaration.Identifier().getText();
            Value address = module.addGlobal(name, IRType.fromSPL(type));
            symbols.declareGlobal(new Symbol(name, type, Symbol.Storage.GLOBAL, address));
        }

        private void declareFunction(Splc.FunctionDefContext definition) {
            List<Type> paramTypes = new ArrayList<>();
            List<String> paramNames = new ArrayList<>();
            if (definition.parameterList() != null) {
                for (Splc.ParameterContext parameter : definition.parameterList().parameter()) {
                    Splc.VariableDeclContext declaration = parameter.variableDecl();
                    paramTypes.add(resolveVariableDeclType(declaration));
                    paramNames.add(declaration.Identifier().getText());
                }
            }
            declareFunction(definition.Identifier().getText(), resolveType(definition.type()), paramTypes, paramNames);
        }

        private void declareFunction(String name, Type returnType, List<Type> paramTypes, List<String> paramNames) {
            List<IRType> irParams = paramTypes.stream()
                    .map(type -> type.isArray() ? PTR : IRType.fromSPL(type))
                    .toList();
            Function function = module.addFunction(name, IRType.fromSPL(returnType), irParams);
            symbols.declareFunction(new FunctionSig(function, returnType, paramTypes, paramNames));
        }

        private Type resolveType(Splc.TypeContext type) {
            return type.INT() != null ? Type.intType() : resolveStruct(type.Identifier().getText());
        }

        /** Dimensions wrap right to left, so int a[2][3] is [2 x [3 x i32]]. */
        private Type resolveVariableDeclType(Splc.VariableDeclContext declaration) {
            Type type = resolveType(declaration.type());
            List<Splc.ArrayDimensionContext> dimensions = declaration.arrayDimension();
            for (int i = dimensions.size() - 1; i >= 0; i--) {
                int size = Integer.parseInt(dimensions.get(i).Number().getText());
                type = Type.arrayType(type, size);
            }
            return type;
        }

        private Type resolveStruct(String name) {
            Type cached = structTypes.get(name);
            if (cached != null) return cached;
            Splc.StructDefContext definition = structDecls.get(name);
            if (definition == null) throw new IllegalStateException("unknown struct: " + name);
            if (!resolvingStructs.add(name)) throw new IllegalStateException("recursive struct: " + name);

            List<String> fieldNames = new ArrayList<>();
            List<Type> fieldTypes = new ArrayList<>();
            for (Splc.FieldDefContext field : definition.fieldDef()) {
                Splc.VariableDeclContext declaration = field.variableDecl();
                fieldNames.add(declaration.Identifier().getText());
                fieldTypes.add(resolveVariableDeclType(declaration));
            }
            Type type = Type.structType(name, fieldNames, fieldTypes);
            structTypes.put(name, type);
            resolvingStructs.remove(name);
            return type;
        }

        @Override
        public Void visitFunctionDecl(Splc.FunctionDeclContext ctx) {
            Splc.FunctionDefContext definition = ctx.functionDef();
            currentFunction = symbols.lookupFunction(definition.Identifier().getText());
            Function function = currentFunction.function;
            builder = new IRBuilder(function);
            entryBuilder = new IRBuilder(function);
            builder.positionAtEnd(function.addBlock("entry"));
            symbols.resetFunctionScopes();

            for (int i = 0; i < currentFunction.paramTypes.size(); i++) {
                Type type = currentFunction.paramTypes.get(i);
                Value argument = function.parameters().get(i);
                Value address = argument;
                if (!type.isArray()) {
                    address = builder.createAlloca(IRType.fromSPL(type));
                    builder.createStore(argument, address);
                }
                symbols.declare(new Symbol(currentFunction.paramNames.get(i), type, Symbol.Storage.PARAM, address));
            }

            visit(definition.block());
            if (builder.insertionBlock().terminator() == null) {
                builder.createRet(currentFunction.returnType.isInt()
                        ? i32(0) : new ZeroInitializer(function.returnType()));
            }
            return null;
        }

        @Override
        public Void visitBlockStmt(Splc.BlockStmtContext ctx) {
            ensureOpenBlock();
            emitScopedBlock(ctx.block());
            return null;
        }

        @Override
        public Void visitLocalVarStmt(Splc.LocalVarStmtContext ctx) {
            ensureOpenBlock();
            Splc.VariableDeclContext declaration = ctx.localVarDef().variableDecl();
            Type type = resolveVariableDeclType(declaration);
            String name = declaration.Identifier().getText();
            Value address = allocateLocal(type);
            symbols.declare(new Symbol(name, type, Symbol.Storage.LOCAL, address));

            if (ctx.localVarDef().expression() != null) {
                TypedValue value = emitValue(ctx.localVarDef().expression());
                requireSameType(type, value.type(), "initializer for " + name);
                if (type.isArray()) throw new IllegalStateException("array value cannot initialize " + name);
                builder.createStore(value.operand(), address);
            }
            return null;
        }

        private Value allocateLocal(Type type) {
            // Fixed-size slots live in the entry block. The initializer uses the main builder.
            BasicBlock entry = currentFunction.function.entry();
            Instruction terminator = entry.terminator();
            if (terminator == null) entryBuilder.positionAtEnd(entry);
            else entryBuilder.positionBefore(terminator);
            return entryBuilder.createAlloca(IRType.fromSPL(type));
        }

        @Override
        public Void visitIfStmt(Splc.IfStmtContext ctx) {
            ensureOpenBlock();
            Splc.IfStatementContext statement = ctx.ifStatement();
            BasicBlock thenBlock = newBlock("if.then");
            boolean hasElse = statement.block().size() > 1;
            BasicBlock elseBlock = hasElse ? newBlock("if.else") : null;
            BasicBlock mergeBlock = newBlock("if.end");
            emitConditionBranch(statement.expression(), thenBlock, hasElse ? elseBlock : mergeBlock, "if condition");

            builder.positionAtEnd(thenBlock);
            emitScopedBlock(statement.block(0));
            branchIfOpen(mergeBlock);
            if (hasElse) {
                builder.positionAtEnd(elseBlock);
                emitScopedBlock(statement.block(1));
                branchIfOpen(mergeBlock);
            }
            builder.positionAtEnd(mergeBlock);
            return null;
        }

        @Override
        public Void visitWhileStmt(Splc.WhileStmtContext ctx) {
            ensureOpenBlock();
            BasicBlock condBlock = newBlock("while.cond");
            BasicBlock bodyBlock = newBlock("while.body");
            BasicBlock exitBlock = newBlock("while.end");
            branchIfOpen(condBlock);

            loopDepth++;
            builder.positionAtEnd(condBlock);
            emitConditionBranch(ctx.whileStatement().expression(), bodyBlock, exitBlock, "while condition");

            builder.positionAtEnd(bodyBlock);
            emitScopedBlock(ctx.whileStatement().block());
            branchIfOpen(condBlock);
            loopDepth--;
            builder.positionAtEnd(exitBlock);
            return null;
        }

        @Override
        public Void visitReturnStmt(Splc.ReturnStmtContext ctx) {
            ensureOpenBlock();
            TypedValue value = emitValue(ctx.returnStatement().expression());
            requireSameType(currentFunction.returnType, value.type(), "return value");
            builder.createRet(value.operand());
            return null;
        }

        @Override
        public Void visitExprStmt(Splc.ExprStmtContext ctx) {
            ensureOpenBlock();
            emitValue(ctx.expressionStatement().expression());
            return null;
        }

        private BasicBlock newBlock(String nameHint) {
            return currentFunction.function.addBlock(nameHint);
        }

        private void ensureOpenBlock() {
            if (builder.insertionBlock().terminator() != null) {
                builder.positionAtEnd(newBlock("unreachable"));
            }
        }

        private void branchIfOpen(BasicBlock target) {
            if (builder.insertionBlock().terminator() == null) builder.createBr(target);
        }

        private void emitScopedBlock(Splc.BlockContext block) {
            symbols.enterScope();
            visit(block);
            symbols.exitScope();
        }

        /** Routes short-circuit conditions directly to their successors. */
        private void emitConditionBranch(Splc.ExpressionContext expression, BasicBlock ifTrue, BasicBlock ifFalse,
                                         String context) {
            if (expression instanceof Splc.ParenExprContext paren) {
                emitConditionBranch(paren.expression(), ifTrue, ifFalse, context);
            } else if (expression instanceof Splc.UnaryExprContext unary && unary.op.getType() == Splc.NOT) {
                emitConditionBranch(unary.expression(), ifFalse, ifTrue, "unary operator");
            } else if (expression instanceof Splc.AndExprContext and) {
                BasicBlock rhs = newBlock("logic.rhs");
                emitConditionBranch(and.expression(0), rhs, ifFalse, "logical operand");
                builder.positionAtEnd(rhs);
                emitConditionBranch(and.expression(1), ifTrue, ifFalse, "logical operand");
            } else if (expression instanceof Splc.OrExprContext or) {
                BasicBlock rhs = newBlock("logic.rhs");
                emitConditionBranch(or.expression(0), ifTrue, rhs, "logical operand");
                builder.positionAtEnd(rhs);
                emitConditionBranch(or.expression(1), ifTrue, ifFalse, "logical operand");
            } else {
                builder.createCondBr(emitCondition(expression, context), ifTrue, ifFalse);
            }
        }

        /** SPL conditions are integers. LLVM branch conditions are i1. */
        private Value emitCondition(Splc.ExpressionContext expression, String context) {
            if (expression instanceof Splc.RelExprContext ctx) {
                return emitComparison(ctx.expression(0), ctx.expression(1), ctx.op.getType());
            }
            if (expression instanceof Splc.EqExprContext ctx) {
                return emitComparison(ctx.expression(0), ctx.expression(1), ctx.op.getType());
            }
            Value value = requireInt(emitValue(expression), context);
            return builder.createICmp(Predicate.NE, value, i32(0));
        }

        private TypedValue emitShortCircuit(Splc.ExpressionContext leftExpression,
                                            Splc.ExpressionContext rightExpression, boolean isAnd) {
            Value condition = emitCondition(leftExpression, "logical operand");
            BasicBlock shortEdge = builder.insertionBlock();
            BasicBlock rhsBlock = newBlock("logic.rhs");
            BasicBlock mergeBlock = newBlock("logic.end");
            if (isAnd) builder.createCondBr(condition, rhsBlock, mergeBlock);
            else builder.createCondBr(condition, mergeBlock, rhsBlock);

            builder.positionAtEnd(rhsBlock);
            Value rhsCondition = emitCondition(rightExpression, "logical operand");
            Value rhsValue = builder.createZExt(rhsCondition);
            // Nested short-circuit evaluation may finish in a different block.
            BasicBlock rhsEdge = builder.insertionBlock();
            builder.createBr(mergeBlock);

            builder.positionAtEnd(mergeBlock);
            PhiInst phi = builder.createPhi(I32);
            phi.addIncoming(shortEdge, i32(isAnd ? 0 : 1));
            phi.addIncoming(rhsEdge, rhsValue);
            return intValue(phi);
        }

        private TypedValue emitValue(Splc.ExpressionContext expression) {
            if (expression instanceof Splc.NumberExprContext ctx) {
                // Preserve the low 32 bits that LLVM used when parsing the original i32 literal.
                return intValue(i32(new BigInteger(ctx.Number().getText()).intValue()));
            }
            if (expression instanceof Splc.ParenExprContext ctx) return emitValue(ctx.expression());
            if (expression instanceof Splc.CallExprContext ctx) return emitCall(ctx);
            if (expression instanceof Splc.VarExprContext || expression instanceof Splc.ArrayIndexExprContext
                    || expression instanceof Splc.MemberExprContext) {
                return load(emitAddress(expression));
            }
            if (expression instanceof Splc.UnaryExprContext ctx) {
                Value operand = requireInt(emitValue(ctx.expression()), "unary operator");
                return switch (ctx.op.getType()) {
                    case Splc.PLUS -> intValue(operand);
                    case Splc.MINUS -> intValue(builder.createBinary(Opcode.SUB, i32(0), operand));
                    case Splc.NOT -> intValue(builder.createZExt(builder.createICmp(Predicate.EQ, operand, i32(0))));
                    default -> throw new IllegalStateException("unknown unary operator: " + ctx.op.getText());
                };
            }
            if (expression instanceof Splc.MulDivModExprContext ctx) {
                Opcode opcode = switch (ctx.op.getType()) {
                    case Splc.MUL -> Opcode.MUL;
                    case Splc.DIV -> Opcode.SDIV;
                    case Splc.MOD -> Opcode.SREM;
                    default -> throw new IllegalStateException("unknown arithmetic operator: " + ctx.op.getText());
                };
                return emitBinaryInt(opcode, ctx.expression(0), ctx.expression(1));
            }
            if (expression instanceof Splc.AddSubExprContext ctx) {
                Opcode opcode = ctx.op.getType() == Splc.PLUS ? Opcode.ADD : Opcode.SUB;
                return emitBinaryInt(opcode, ctx.expression(0), ctx.expression(1));
            }
            if (expression instanceof Splc.RelExprContext ctx) {
                return intValue(builder.createZExt(emitComparison(ctx.expression(0), ctx.expression(1), ctx.op.getType())));
            }
            if (expression instanceof Splc.EqExprContext ctx) {
                return intValue(builder.createZExt(emitComparison(ctx.expression(0), ctx.expression(1), ctx.op.getType())));
            }
            if (expression instanceof Splc.PowExprContext ctx) {
                Value left = requireInt(emitValue(ctx.expression(0)), "power operator");
                Value right = requireInt(emitValue(ctx.expression(1)), "power operator");
                return intValue(builder.createCall(power, List.of(left, right)));
            }
            if (expression instanceof Splc.AssignExprContext ctx) {
                TypedValue destination = emitAddress(ctx.expression(0));
                if (destination.type().isArray()) throw new IllegalStateException("arrays cannot be assigned");
                TypedValue value = emitValue(ctx.expression(1));
                requireSameType(destination.type(), value.type(), "assignment");
                builder.createStore(value.operand(), destination.operand());
                return value;
            }
            if (expression instanceof Splc.AndExprContext ctx) {
                return emitShortCircuit(ctx.expression(0), ctx.expression(1), true);
            }
            if (expression instanceof Splc.OrExprContext ctx) {
                return emitShortCircuit(ctx.expression(0), ctx.expression(1), false);
            }
            throw new IllegalStateException("unsupported expression: " + expression.getText());
        }

        private TypedValue emitAddress(Splc.ExpressionContext expression) {
            List<Value> indices = new ArrayList<>();
            AddressPath path = collectAddressPath(expression, indices);
            return emitAddressPath(path, indices);
        }

        private TypedValue emitAddressPath(AddressPath path, List<Value> indices) {
            TypedValue base = path.base();
            if (indices.isEmpty()) return base;

            // One leading zero selects the pointed-to object before traversing its aggregate type.
            indices.add(0, i32(0));
            Value address = builder.createGep(IRType.fromSPL(base.type()), base.operand(), indices);
            return new TypedValue(path.type(), address);
        }

        private AddressPath collectAddressPath(Splc.ExpressionContext expression, List<Value> indices) {
            if (expression instanceof Splc.ParenExprContext ctx) return collectAddressPath(ctx.expression(), indices);
            if (expression instanceof Splc.VarExprContext ctx) {
                String name = ctx.Identifier().getText();
                Symbol symbol = symbols.lookup(name);
                if (symbol == null) throw new IllegalStateException("unknown variable: " + name);
                return new AddressPath(new TypedValue(symbol.type, symbol.address), symbol.type);
            }
            if (expression instanceof Splc.ArrayIndexExprContext ctx) {
                AddressPath path = collectAddressPath(ctx.expression(0), indices);
                if (!path.type().isArray()) throw new IllegalStateException("subscripted expression is not an array");
                Value index = requireInt(emitValue(ctx.expression(1)), "array index");
                TypedValue base = path.base();
                // Preserve separately reusable array addresses in loops.
                if (loopDepth > 0 && !indices.isEmpty() && path.base().type().isArray()) {
                    base = emitAddressPath(path, indices);
                    indices.clear();
                }
                indices.add(index);
                return new AddressPath(base, path.type().elementType());
            }
            if (expression instanceof Splc.MemberExprContext ctx) {
                AddressPath path = collectAddressPath(ctx.expression(), indices);
                if (!path.type().isStruct()) throw new IllegalStateException("member access requires a struct");
                int index = path.type().fieldIndex(ctx.Identifier().getText());
                indices.add(i32(index));
                return new AddressPath(path.base(), path.type().fieldType(index));
            }
            throw new IllegalStateException("expression is not assignable: " + expression.getText());
        }

        private TypedValue emitCall(Splc.CallExprContext ctx) {
            String name = ctx.Identifier().getText();
            FunctionSig signature = symbols.lookupFunction(name);
            if (signature == null) throw new IllegalStateException("unknown function: " + name);
            List<Splc.ExpressionContext> arguments = ctx.argumentList() == null
                    ? List.of() : ctx.argumentList().expression();
            if (arguments.size() != signature.paramTypes.size()) {
                throw new IllegalStateException(name + " expects " + signature.paramTypes.size()
                        + " arguments, got " + arguments.size());
            }

            List<Value> operands = new ArrayList<>();
            for (int i = 0; i < arguments.size(); i++) {
                Type parameterType = signature.paramTypes.get(i);
                TypedValue argument = parameterType.isArray()
                        ? emitAddress(arguments.get(i)) : emitValue(arguments.get(i));
                requireSameType(parameterType, argument.type(), "argument " + (i + 1) + " of " + name);
                operands.add(argument.operand());
            }
            return new TypedValue(signature.returnType, builder.createCall(signature.function, operands));
        }

        private TypedValue emitBinaryInt(Opcode opcode, Splc.ExpressionContext leftExpression,
                                          Splc.ExpressionContext rightExpression) {
            Value left = requireInt(emitValue(leftExpression), "binary operator");
            Value right = requireInt(emitValue(rightExpression), "binary operator");
            return intValue(builder.createBinary(opcode, left, right));
        }

        private Value emitComparison(Splc.ExpressionContext leftExpression,
                                     Splc.ExpressionContext rightExpression, int operator) {
            Value left = requireInt(emitValue(leftExpression), "comparison");
            Value right = requireInt(emitValue(rightExpression), "comparison");
            Predicate predicate = switch (operator) {
                case Splc.LT -> Predicate.SLT;
                case Splc.LE -> Predicate.SLE;
                case Splc.GT -> Predicate.SGT;
                case Splc.GE -> Predicate.SGE;
                case Splc.EQ -> Predicate.EQ;
                case Splc.NEQ -> Predicate.NE;
                default -> throw new IllegalStateException("unknown comparison operator");
            };
            return builder.createICmp(predicate, left, right);
        }

        private TypedValue load(TypedValue address) {
            if (address.type().isArray()) return address;
            return new TypedValue(address.type(),
                    builder.createLoad(IRType.fromSPL(address.type()), address.operand()));
        }

        private static TypedValue intValue(Value value) {
            return new TypedValue(Type.intType(), value);
        }

        private static Value requireInt(TypedValue value, String context) {
            if (!value.type().isInt()) throw new IllegalStateException(context + " requires an integer value");
            return value.operand();
        }

        private static void requireSameType(Type expected, Type actual, String context) {
            if (!expected.isSameAs(actual)) {
                throw new IllegalStateException(context + " has type " + actual.toLLVMString()
                        + ", expected " + expected.toLLVMString());
            }
        }
    }
}
