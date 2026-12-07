package impl;

import java.util.*;

/** 作用域栈 + 全局表。B、C 只通过它查符号。 */
public final class SymbolTable {
    private final Map<String, Symbol> globals = new HashMap<>();
    private final Map<String, FunctionSig> functions = new HashMap<>();
    private final Deque<Map<String, Symbol>> scopes = new ArrayDeque<>();

    public SymbolTable() { scopes.push(new HashMap<>()); } // 函数体最外层

    // ---- 全局 ----
    public void declareGlobal(Symbol s) { globals.put(s.name, s); }
    public Symbol lookupGlobal(String name) { return globals.get(name); }

    public void declareFunction(FunctionSig sig) { functions.put(sig.name, sig); }
    public FunctionSig lookupFunction(String name) { return functions.get(name); }

    // ---- 作用域 ----
    public void enterScope() { scopes.push(new HashMap<>()); }
    public void exitScope()  { if (scopes.size() > 1) scopes.pop(); }

    public void declare(Symbol s) {
        Map<String, Symbol> cur = scopes.peek();
        if (cur.containsKey(s.name))
            throw new IllegalStateException("duplicate in same scope: " + s.name);
        cur.put(s.name, s);
    }

    /** 从内到外查，实现变量遮蔽；找不到返回 null。 */
    public Symbol lookup(String name) {
        for (Map<String, Symbol> scope : scopes) {
            Symbol s = scope.get(name);
            if (s != null) return s;
        }
        return globals.get(name);
    }

    public void resetFunctionScopes() {
        scopes.clear();
        scopes.push(new HashMap<>());
    }
}