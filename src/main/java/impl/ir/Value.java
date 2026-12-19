package impl.ir;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** A constant, global address, parameter or instruction result. */
public abstract class Value {
    private final IRType type;
    private final Set<Use> uses = new LinkedHashSet<>();

    Value(IRType type) {
        this.type = Objects.requireNonNull(type);
    }

    public final IRType type() {
        return type;
    }

    public final Set<Use> uses() {
        return Collections.unmodifiableSet(uses);
    }

    /** Checks types and ownership. The caller is responsible for SSA dominance. */
    public final void replaceAllUsesWith(Value replacement) {
        Objects.requireNonNull(replacement);
        if (this == replacement) return;
        if (!type.equals(replacement.type)) {
            throw new IllegalArgumentException("replacement has a different type");
        }
        List<Use> currentUses = List.copyOf(uses);
        for (Use use : currentUses) use.user().checkOperand(replacement);
        // 类型已在上面统一检查，且所有使用点都已通过作用域检查。
        for (Use use : currentUses) use.setValue(replacement);
    }

    final void addUse(Use use) {
        uses.add(use);
    }

    final void removeUse(Use use) {
        uses.remove(use);
    }

    void checkScope(Function function) {
        // Constants can be reused in any function.
    }
}
