package impl;

import java.util.*;

/** SPL 类型表示：int / struct / 数组 / 函数签名。 */
public final class Type {
    public enum Kind { INT, STRUCT, ARRAY }

    private final Kind kind;
    private final String structName;          // STRUCT 时有效
    private final List<Type> fieldTypes;      // STRUCT 时有效（按声明顺序）
    private final Map<String, Integer> fieldIndex; // STRUCT 字段名 -> 下标
    private final Type elementType;           // ARRAY 时有效
    private final int arraySize;              // ARRAY 时有效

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
                fieldIndex.put(fieldNameOf(i), i); // 由外部 setFieldNames 覆盖
            }
        }
    }

    // ---- 工厂 ----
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

    // ---- 查询 ----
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

    /** LLVM 类型文本：i32 / %struct.Point / [3 x i32] / [2 x [3 x i32]] */
    public String toLLVMString() {
        switch (kind) {
            case INT: return "i32";
            case STRUCT: return "%struct." + structName;
            case ARRAY: return "[" + arraySize + " x " + elementType.toLLVMString() + "]";
            default: throw new IllegalStateException();
        }
    }
}