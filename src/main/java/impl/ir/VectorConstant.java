package impl.ir;

/** Four i32 lanes, also used as constant shuffle masks. */
public final class VectorConstant extends Value {
    private final int[] lanes;

    public VectorConstant(int a, int b, int c, int d) {
        super(IRType.Vector.I32X4);
        lanes = new int[]{a, b, c, d};
    }

    public static VectorConstant splat(int n) {
        return new VectorConstant(n, n, n, n);
    }

    public int lane(int index) {
        return lanes[index];
    }
}
