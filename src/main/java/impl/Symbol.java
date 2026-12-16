package impl;

/** A symbol table entry for a variable, parameter or global. */
public final class Symbol {
    public enum Storage { GLOBAL, LOCAL, PARAM }

    public final String name;       // SPL identifier
    public final Type type;         // SPL type
    public final Storage storage;   // storage class
    public final String llvmName;   // e.g. "%a", "@counter", "%p0"

    public Symbol(String name, Type type, Storage storage, String llvmName) {
        this.name = name;
        this.type = type;
        this.storage = storage;
        this.llvmName = llvmName;
    }

    public boolean isGlobal() { return storage == Storage.GLOBAL; }
    public boolean isParam()  { return storage == Storage.PARAM; }
    public boolean isLocal()  { return storage == Storage.LOCAL; }
}