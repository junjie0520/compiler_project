package impl.ir;

import impl.Type;
import java.util.Objects;

/** LLVM types used when lowering SPL, including opaque addresses and branch conditions. */
public sealed interface IRType permits IRType.Vector, IRType.Scalar, IRType.Array, IRType.Struct {
    enum Vector implements IRType { I32X4 }
    enum Scalar implements IRType { I1, I32, I64, PTR, VOID }

    record Array(int length, IRType element) implements IRType {
        public Array {
            if (length < 0) throw new IllegalArgumentException("negative array length");
            requireValueType(element);
        }
    }

    /** Identified structs use their name for type equality. The module owns the field layout. */
    record Struct(String name) implements IRType {
        public Struct {
            Objects.requireNonNull(name);
        }
    }

    static IRType fromSPL(Type type) {
        return switch (type.kind()) {
            case INT -> Scalar.I32;
            case ARRAY -> new Array(type.arraySize(), fromSPL(type.elementType()));
            case STRUCT -> new Struct(type.structName());
        };
    }

    static IRType requireValueType(IRType type) {
        if (Objects.requireNonNull(type) == Scalar.VOID) {
            throw new IllegalArgumentException("expected a value type");
        }
        return type;
    }
}
