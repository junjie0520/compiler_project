package impl.ir;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;

public final class Function {
    private final IRModule module;
    private final String name;
    private final IRType returnType;
    private final List<Parameter> parameters;
    private final List<BasicBlock> blocks = new ArrayList<>();

    Function(IRModule module, String name, IRType returnType, List<IRType> parameterTypes) {
        this.module = module;
        this.name = name;
        this.returnType = Objects.requireNonNull(returnType);
        this.parameters = parameterTypes.stream().map(type -> new Parameter(this, type)).toList();
    }

    public IRModule module() {
        return module;
    }

    public String name() {
        return name;
    }

    public IRType returnType() {
        return returnType;
    }

    public List<Parameter> parameters() {
        return parameters;
    }

    public List<BasicBlock> blocks() {
        return Collections.unmodifiableList(blocks);
    }

    public boolean isDeclaration() {
        return blocks.isEmpty();
    }

    public BasicBlock entry() {
        if (isDeclaration()) throw new IllegalStateException("function declaration has no entry block");
        return blocks.get(0);
    }

    public BasicBlock addBlock(String nameHint) {
        BasicBlock block = new BasicBlock(this, nameHint);
        blocks.add(block);
        return block;
    }

    void removeEmptyBlocks(Set<BasicBlock> removed) {
        BasicBlock entry = entry();
        for (BasicBlock block : removed) {
            if (block.function() != this || block == entry || !block.instructions().isEmpty()) {
                throw new IllegalArgumentException("can only remove empty non-entry blocks of this function");
            }
        }
        blocks.removeIf(removed::contains);
    }

    public static final class Parameter extends Value {
        private final Function function;

        private Parameter(Function function, IRType type) {
            super(IRType.requireValueType(type));
            this.function = function;
        }

        public Function function() {
            return function;
        }

        @Override
        void checkScope(Function userFunction) {
            if (userFunction != function) {
                throw new IllegalArgumentException("parameter belongs to a different function");
            }
        }
    }
}
