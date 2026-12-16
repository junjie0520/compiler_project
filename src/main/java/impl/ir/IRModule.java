package impl.ir;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class IRModule {
    private final Map<String, Function> functions = new LinkedHashMap<>();
    private final Map<String, GlobalVariable> globals = new LinkedHashMap<>();
    private final Map<IRType.Struct, List<IRType>> structs = new LinkedHashMap<>();

    public IRType.Struct defineStruct(String name, List<IRType> fields) {
        IRType.Struct type = new IRType.Struct(name);
        List<IRType> layout = List.copyOf(fields);
        layout.forEach(IRType::requireValueType);
        if (structs.putIfAbsent(type, layout) != null) {
            throw new IllegalArgumentException("duplicate struct " + name);
        }
        return type;
    }

    public Map<IRType.Struct, List<IRType>> structs() {
        return Collections.unmodifiableMap(structs);
    }

    public List<IRType> fields(IRType.Struct struct) {
        List<IRType> fields = structs.get(struct);
        if (fields == null) throw new IllegalArgumentException("unknown struct " + struct.name());
        return fields;
    }

    /** SPL globals have a zero initializer. */
    public GlobalVariable addGlobal(String name, IRType storedType) {
        checkSymbolName(name);
        GlobalVariable global = new GlobalVariable(this, name, storedType);
        globals.put(name, global);
        return global;
    }

    /** Register a signature before building its body, so forward and recursive calls can use it. */
    public Function addFunction(String name, IRType returnType, List<IRType> parameterTypes) {
        checkSymbolName(name);
        Function function = new Function(this, name, returnType, parameterTypes);
        functions.put(name, function);
        return function;
    }

    private void checkSymbolName(String name) {
        Objects.requireNonNull(name);
        if (functions.containsKey(name) || globals.containsKey(name)) {
            throw new IllegalArgumentException("duplicate module symbol " + name);
        }
    }

    public Collection<GlobalVariable> globals() {
        return Collections.unmodifiableCollection(globals.values());
    }

    public Collection<Function> functions() {
        return Collections.unmodifiableCollection(functions.values());
    }
}
