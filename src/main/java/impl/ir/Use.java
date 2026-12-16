package impl.ir;

/** One operand slot. Repeated operands have distinct Use objects. */
public final class Use {
    private final Instruction user;
    private int index;
    private Value value;

    Use(Instruction user, int index, Value value) {
        this.user = user;
        this.index = index;
        this.value = value;
        value.addUse(this);
    }

    public Instruction user() {
        return user;
    }

    public int index() {
        return index;
    }

    public Value value() {
        return value;
    }

    void setValue(Value replacement) {
        value.removeUse(this);
        value = replacement;
        replacement.addUse(this);
    }

    void setIndex(int index) {
        this.index = index;
    }

    void disconnect() {
        value.removeUse(this);
    }
}
