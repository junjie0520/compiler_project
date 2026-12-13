package impl;

import java.util.*;

/** SPL type: int, struct or array. */
public final class Type {
    public enum Kind { INT, STRUCT, ARRAY }

    private final Kind kind;
    private final String structName;          // only for STRUCT
    private final List<Type> fieldTypes;      // only for STRUCT, in declaration order
    private final Map<String, Integer> fieldIndex; // field name -> index, only for STRUCT
    private final Type elementType;           // only for ARRAY
    private final int arraySize;              // only for ARRAY

    private Type(Kind kind, String structName, List<Type> fieldTypes,
                 Type elementType, int arraySize) {
        this.kind = kind;
        this.structName = structName;
        this.fieldTypes = fieldTypes;
        this.elementType = elementType;
        this.arraySize = arraySize;
        this.fieldIndex = new HashMap<>();
        if (fieldTypes != null) {
            for (int i = 0; i < fieldTypes.size(); i++) {
                fieldIndex.put(fieldNameOf(i), i); // overwritten by structType() with real field names
            }
        }
    }

    // factories
    public static Type intType() { return new Type(Kind.INT, null, null, null, 0); }

    public static Type structType(String name, List<String> fieldNames, List<Type> fieldTypes) {
        Type t = new Type(Kind.STRUCT, name, new ArrayList<>(fieldTypes), null, 0);
        t.fieldIndex.clear();
        for (int i = 0; i < fieldNames.size(); i++) t.fieldIndex.put(fieldNames.get(i), i);
        return t;
    }

    public static Type arrayType(Type elem, int size) {
        return new Type(Kind.ARRAY, null, null, elem, size);
    }

    private static String fieldNameOf(int i) { return "f" + i; }

    // queries
    public Kind kind() { return kind; }
    public boolean isInt() { return kind == Kind.INT; }
    public boolean isStruct() { return kind == Kind.STRUCT; }
    public boolean isArray() { return kind == Kind.ARRAY; }

    public String structName() { return structName; }
    public List<Type> fieldTypes() { return fieldTypes; }
    public Type elementType() { return elementType; }
    public int arraySize() { return arraySize; }

    public Type fieldType(int index) { return fieldTypes.get(index); }
    public int fieldIndex(String name) {
        Integer i = fieldIndex.get(name);
        if (i == null) throw new IllegalArgumentException("no field: " + name);
        return i;
    }

    public boolean isSameAs(Type other) {
        if (other == null) return false;
        if (kind != other.kind) return false;
        switch (kind) {
            case INT: return true;
            case STRUCT: return structName.equals(other.structName);
            case ARRAY: return arraySize == other.arraySize && elementType.isSameAs(other.elementType);
            default: return false;
        }
    }

    /** LLVM type text: i32, %struct.Point, [3 x i32], [2 x [3 x i32]]. */
    public String toLLVMString() {
        switch (kind) {
            case INT: return "i32";
            case STRUCT: return "%struct." + structName;
            case ARRAY: return "[" + arraySize + " x " + elementType.toLLVMString() + "]";
            default: throw new IllegalStateException();
        }
    }
}