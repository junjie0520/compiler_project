package impl.ir;

public final class GlobalVariable extends Value {
    private final IRModule module;
    private final String name;
    private final IRType storedType;

    GlobalVariable(IRModule module, String name, IRType storedType) {
        super(IRType.Scalar.PTR);
        this.module = module;
        this.name = name;
        this.storedType = IRType.requireValueType(storedType);
    }

    public String name() {
        return name;
    }

    public IRType storedType() {
        return storedType;
    }

    @Override
    void checkScope(Function function) {
        if (function.module() != module) {
            throw new IllegalArgumentException("global belongs to a different module");
        }
    }
}
