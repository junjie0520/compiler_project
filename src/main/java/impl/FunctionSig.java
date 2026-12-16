package impl;

import impl.ir.Function;
import java.util.List;

/** SPL signature and its corresponding IR function. */
public final class FunctionSig {
    public final Function function;
    public final Type returnType;
    public final List<Type> paramTypes;
    public final List<String> paramNames;

    public FunctionSig(Function function, Type returnType, List<Type> paramTypes, List<String> paramNames) {
        this.function = function;
        this.returnType = returnType;
        this.paramTypes = List.copyOf(paramTypes);
        this.paramNames = List.copyOf(paramNames);
    }
}
