// Generated from Splc.g4 by ANTLR 4.13.2
package generated;
import org.antlr.v4.runtime.tree.ParseTreeVisitor;

/**
 * This interface defines a complete generic visitor for a parse tree produced
 * by {@link Splc}.
 *
 * @param <T> The return type of the visit operation. Use {@link Void} for
 * operations with no return type.
 */
public interface SplcVisitor<T> extends ParseTreeVisitor<T> {
	/**
	 * Visit a parse tree produced by {@link Splc#program}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitProgram(Splc.ProgramContext ctx);
	/**
	 * Visit a parse tree produced by the {@code StructDecl}
	 * labeled alternative in {@link Splc#globalDef}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitStructDecl(Splc.StructDeclContext ctx);
	/**
	 * Visit a parse tree produced by the {@code FunctionDecl}
	 * labeled alternative in {@link Splc#globalDef}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitFunctionDecl(Splc.FunctionDeclContext ctx);
	/**
	 * Visit a parse tree produced by the {@code GlobalVarDecl}
	 * labeled alternative in {@link Splc#globalDef}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitGlobalVarDecl(Splc.GlobalVarDeclContext ctx);
	/**
	 * Visit a parse tree produced by {@link Splc#structDef}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitStructDef(Splc.StructDefContext ctx);
	/**
	 * Visit a parse tree produced by {@link Splc#fieldDef}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitFieldDef(Splc.FieldDefContext ctx);
	/**
	 * Visit a parse tree produced by {@link Splc#globalVarDef}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitGlobalVarDef(Splc.GlobalVarDefContext ctx);
	/**
	 * Visit a parse tree produced by {@link Splc#functionDef}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitFunctionDef(Splc.FunctionDefContext ctx);
	/**
	 * Visit a parse tree produced by {@link Splc#parameterList}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitParameterList(Splc.ParameterListContext ctx);
	/**
	 * Visit a parse tree produced by {@link Splc#parameter}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitParameter(Splc.ParameterContext ctx);
	/**
	 * Visit a parse tree produced by {@link Splc#type}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitType(Splc.TypeContext ctx);
	/**
	 * Visit a parse tree produced by {@link Splc#variableDecl}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitVariableDecl(Splc.VariableDeclContext ctx);
	/**
	 * Visit a parse tree produced by {@link Splc#arrayDimension}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitArrayDimension(Splc.ArrayDimensionContext ctx);
	/**
	 * Visit a parse tree produced by {@link Splc#block}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitBlock(Splc.BlockContext ctx);
	/**
	 * Visit a parse tree produced by the {@code BlockStmt}
	 * labeled alternative in {@link Splc#statement}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitBlockStmt(Splc.BlockStmtContext ctx);
	/**
	 * Visit a parse tree produced by the {@code LocalVarStmt}
	 * labeled alternative in {@link Splc#statement}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitLocalVarStmt(Splc.LocalVarStmtContext ctx);
	/**
	 * Visit a parse tree produced by the {@code IfStmt}
	 * labeled alternative in {@link Splc#statement}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitIfStmt(Splc.IfStmtContext ctx);
	/**
	 * Visit a parse tree produced by the {@code WhileStmt}
	 * labeled alternative in {@link Splc#statement}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitWhileStmt(Splc.WhileStmtContext ctx);
	/**
	 * Visit a parse tree produced by the {@code ReturnStmt}
	 * labeled alternative in {@link Splc#statement}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitReturnStmt(Splc.ReturnStmtContext ctx);
	/**
	 * Visit a parse tree produced by the {@code ExprStmt}
	 * labeled alternative in {@link Splc#statement}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitExprStmt(Splc.ExprStmtContext ctx);
	/**
	 * Visit a parse tree produced by {@link Splc#localVarDef}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitLocalVarDef(Splc.LocalVarDefContext ctx);
	/**
	 * Visit a parse tree produced by {@link Splc#ifStatement}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitIfStatement(Splc.IfStatementContext ctx);
	/**
	 * Visit a parse tree produced by {@link Splc#whileStatement}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitWhileStatement(Splc.WhileStatementContext ctx);
	/**
	 * Visit a parse tree produced by {@link Splc#returnStatement}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitReturnStatement(Splc.ReturnStatementContext ctx);
	/**
	 * Visit a parse tree produced by {@link Splc#expressionStatement}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitExpressionStatement(Splc.ExpressionStatementContext ctx);
	/**
	 * Visit a parse tree produced by {@link Splc#argumentList}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitArgumentList(Splc.ArgumentListContext ctx);
	/**
	 * Visit a parse tree produced by the {@code AndExpr}
	 * labeled alternative in {@link Splc#expression}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitAndExpr(Splc.AndExprContext ctx);
	/**
	 * Visit a parse tree produced by the {@code ArrayIndexExpr}
	 * labeled alternative in {@link Splc#expression}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitArrayIndexExpr(Splc.ArrayIndexExprContext ctx);
	/**
	 * Visit a parse tree produced by the {@code RelExpr}
	 * labeled alternative in {@link Splc#expression}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitRelExpr(Splc.RelExprContext ctx);
	/**
	 * Visit a parse tree produced by the {@code PowExpr}
	 * labeled alternative in {@link Splc#expression}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitPowExpr(Splc.PowExprContext ctx);
	/**
	 * Visit a parse tree produced by the {@code UnaryExpr}
	 * labeled alternative in {@link Splc#expression}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitUnaryExpr(Splc.UnaryExprContext ctx);
	/**
	 * Visit a parse tree produced by the {@code OrExpr}
	 * labeled alternative in {@link Splc#expression}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitOrExpr(Splc.OrExprContext ctx);
	/**
	 * Visit a parse tree produced by the {@code AssignExpr}
	 * labeled alternative in {@link Splc#expression}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitAssignExpr(Splc.AssignExprContext ctx);
	/**
	 * Visit a parse tree produced by the {@code NumberExpr}
	 * labeled alternative in {@link Splc#expression}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitNumberExpr(Splc.NumberExprContext ctx);
	/**
	 * Visit a parse tree produced by the {@code MulDivModExpr}
	 * labeled alternative in {@link Splc#expression}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitMulDivModExpr(Splc.MulDivModExprContext ctx);
	/**
	 * Visit a parse tree produced by the {@code MemberExpr}
	 * labeled alternative in {@link Splc#expression}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitMemberExpr(Splc.MemberExprContext ctx);
	/**
	 * Visit a parse tree produced by the {@code EqExpr}
	 * labeled alternative in {@link Splc#expression}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitEqExpr(Splc.EqExprContext ctx);
	/**
	 * Visit a parse tree produced by the {@code VarExpr}
	 * labeled alternative in {@link Splc#expression}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitVarExpr(Splc.VarExprContext ctx);
	/**
	 * Visit a parse tree produced by the {@code CallExpr}
	 * labeled alternative in {@link Splc#expression}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitCallExpr(Splc.CallExprContext ctx);
	/**
	 * Visit a parse tree produced by the {@code ParenExpr}
	 * labeled alternative in {@link Splc#expression}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitParenExpr(Splc.ParenExprContext ctx);
	/**
	 * Visit a parse tree produced by the {@code AddSubExpr}
	 * labeled alternative in {@link Splc#expression}.
	 * @param ctx the parse tree
	 * @return the visitor result
	 */
	T visitAddSubExpr(Splc.AddSubExprContext ctx);
}