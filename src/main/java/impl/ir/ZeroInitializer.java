package impl.ir;

/** A typed LLVM zeroinitializer, including for aggregate return values. */
public final class ZeroInitializer extends Value {
    public ZeroInitializer(IRType type) {
        super(IRType.requireValueType(type));
    }
}
