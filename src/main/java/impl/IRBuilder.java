package impl;

/** Tiny text emitter for LLVM IR instructions and module-level pieces. */
public final class IRBuilder {
    private final StringBuilder sb = new StringBuilder();
    private int indent = 0;

    public void emit(String line)      { sb.append("  ".repeat(indent)).append(line).append('\n'); }
    public void emitRaw(String line)   { sb.append(line).append('\n'); }
    public void emitLabel(String label){ sb.append(label).append(":\n"); }

    public void pushIndent() { indent++; }
    public void popIndent()  { if (indent > 0) indent--; }

    public String finish() { return sb.toString(); }

    // module-level output
    public void emitRuntimeDeclares() {
        emitRaw("declare i32 @read()");
        emitRaw("declare i32 @write(i32)");
        emitRaw("declare i32 @__spl_pow(i32, i32)");
        emitRaw("");
    }

    public void emitStructType(String name, java.util.List<Type> fields) {
        StringBuilder t = new StringBuilder("%struct." + name + " = type { ");
        for (int i = 0; i < fields.size(); i++) {
            if (i > 0) t.append(", ");
            t.append(fields.get(i).toLLVMString());
        }
        t.append(" }");
        emitRaw(t.toString());
    }
}