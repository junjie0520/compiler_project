package impl;

import java.util.*;

/** SPL function signature: builds declare/define headers and is used for call checking. */
public final class FunctionSig {
    public final String name;
    public final Type returnType;
    public final List<Type> paramTypes;
    public final List<String> paramNames;

    public FunctionSig(String name, Type returnType,
                       List<Type> paramTypes, List<String> paramNames) {
        this.name = name;
        this.returnType = returnType;
        this.paramTypes = new ArrayList<>(paramTypes);
        this.paramNames = new ArrayList<>(paramNames);
    }

    public String toDeclare() {
        StringBuilder s = new StringBuilder("declare " + returnType.toLLVMString()
                + " @" + name + "(");
        for (int i = 0; i < paramTypes.size(); i++) {
            if (i > 0) s.append(", ");
            s.append(llvmParameterType(paramTypes.get(i)));
        }
        return s.append(")").toString();
    }

    /** Parameters are named %p0, %p1... in the define header, then copied into allocas. */
    public String toDefineHeader() {
        StringBuilder s = new StringBuilder("define " + returnType.toLLVMString()
                + " @" + name + "(");
        for (int i = 0; i < paramTypes.size(); i++) {
            if (i > 0) s.append(", ");
            s.append(llvmParameterType(paramTypes.get(i))).append(" %p").append(i);
        }
        return s.append(") {").toString();
    }

    private String llvmParameterType(Type type) {
        return type.isArray() ? "ptr" : type.toLLVMString();
    }
}