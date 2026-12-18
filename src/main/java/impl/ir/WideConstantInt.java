package impl.ir;

/** An i64 constant used in widened integer arithmetic. */
public final class WideConstantInt extends Value {
    private final long value;

    public WideConstantInt(long value) {
        super(IRType.Scalar.I64);
        this.value = value;
    }

    public long value() {
        return value;
    }
}
