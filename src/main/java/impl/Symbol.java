package impl;

/** 符号表条目：变量 / 参数 / 全局。 */
public final class Symbol {
    public enum Storage { GLOBAL, LOCAL, PARAM }

    public final String name;       // SPL 标识符
    public final Type type;         // SPL 类型
    public final Storage storage;   // 存储类别
    public final String llvmName;   // 如 "%a"、"@counter"、"%p0"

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