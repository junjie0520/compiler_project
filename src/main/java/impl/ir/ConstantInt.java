package impl.ir;

import static impl.ir.IRType.Scalar.I1;
import static impl.ir.IRType.Scalar.I32;

public final class ConstantInt extends Value {
    private final int value;

    private ConstantInt(IRType type, int value) {
        super(type);
        this.value = value;
    }

    public static ConstantInt i32(int value) {
        return new ConstantInt(I32, value);
    }

    public static ConstantInt i1(boolean value) {
        return new ConstantInt(I1, value ? 1 : 0);
    }

    public int value() {
        return value;
    }
}
