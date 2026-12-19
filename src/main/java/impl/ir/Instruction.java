package impl.ir;

import java.util.ArrayList;
import java.util.List;

import static impl.ir.IRType.Scalar.I1;
import static impl.ir.IRType.Scalar.PTR;
import static impl.ir.IRType.Scalar.VOID;

public class Instruction extends Value {
    public enum Opcode { // 指令操作码
        ADD, SUB, MUL, SDIV, SREM, AND, ASHR, INSERT, SHUFFLE, EXTRACT, PTR_LE, PTR_EQ, ICMP, ZEXT, SEXT, TRUNC, SELECT, ALLOCA, LOAD, STORE, GEP, CALL, PHI, BR, RET
    }

    public enum Predicate { EQ, NE, SLT, SLE, SGT, SGE }

    private final Opcode opcode;
    private final List<Use> operands = new ArrayList<>();
    private BasicBlock parent;

    Instruction(BasicBlock parent, Instruction target, Opcode opcode, IRType type, List<Value> values) {
        super(type);
        this.parent = parent;
        this.opcode = opcode;
        int anchorIndex = -1;
        if (target == null) {
            parent.checkInsertion(opcode);
        } else {
            if (isTerminator()) {
                throw new IllegalStateException("terminators must be appended at the end of a block");
            }
            anchorIndex = parent.checkedAnchorIndex(target);
        }
        // 先检查全部操作数，再统一建立 Use。失败时不会留下半条指令的引用。
        values.forEach(this::checkOperand);
        values.forEach(this::linkOperand);
        if (target == null || opcode == Opcode.PHI) {
            parent.insert(this);
        } else {
            parent.insertBefore(this, anchorIndex);
        }
    }

    public final Opcode opcode() {
        return opcode;
    }

    /** Null after erasure. */
    public final BasicBlock parent() {
        return parent;
    }

    /** Updates ownership during a bulk transfer of the containing block's instructions. */
    final void reattachTo(BasicBlock target) {
        parent = target;
    }

    /** Transfers an already-validated non-Phi instruction without touching operands or Uses. */
    final void moveTo(BasicBlock target, int indexAfterRemoval) {
        parent.remove(this);
        parent = target;
        target.insertBefore(this, indexAfterRemoval);
    }

    public final boolean isTerminator() {
        return opcode == Opcode.BR || opcode == Opcode.RET;
    }

    public final int operandCount() {
        return operands.size();
    }

    public final Value operand(int index) {
        return operands.get(index).value();
    }

    public final void setOperand(int index, Value replacement) {
        Use use = operands.get(index);
        checkOperand(replacement);
        if (!use.value().type().equals(replacement.type())) {
            throw new IllegalArgumentException("operand replacement has a different type");
        }
        if (use.value() != replacement) use.setValue(replacement);
    }

    /** The caller decides whether the instruction is safe to erase. */
    public final void eraseFromParent() {
        requireParent();
        if (!uses().isEmpty()) throw new IllegalStateException("instruction still has uses");
        parent.remove(this);
        operands.forEach(Use::disconnect);
        operands.clear();
        onErase();
        parent = null;
    }

    void onErase() {}

    final void checkOperand(Value value) {
        requireParent();
        IRType.requireValueType(value.type());
        value.checkScope(parent.function());
    }

    final void addOperand(Value value) {
        checkOperand(value);
        linkOperand(value);
    }

    private void linkOperand(Value value) {
        operands.add(new Use(this, operands.size(), value));
    }

    final void removeOperand(int index) {
        operands.remove(index).disconnect();
        for (int i = index; i < operands.size(); i++) operands.get(i).setIndex(i);
    }

    @Override
    final void checkScope(Function function) {
        if (parent == null || parent.function() != function) {
            throw new IllegalArgumentException("operand instruction must belong to the same function");
        }
    }

    final void requireParent() {
        if (parent == null) throw new IllegalStateException("instruction was erased");
    }

    public static final class Compare extends Instruction {
        private final Predicate predicate;

        Compare(BasicBlock parent, Instruction inst, Predicate predicate, Value left, Value right) {
            super(parent, inst, Opcode.ICMP, I1, List.of(left, right));
            this.predicate = predicate;
        }

        public Predicate predicate() {
            return predicate;
        }
    }

    public static final class Alloca extends Instruction {
        private final IRType allocatedType;

        Alloca(BasicBlock parent, Instruction inst, IRType allocatedType) {
            super(parent, inst, Opcode.ALLOCA, PTR, List.of());
            this.allocatedType = allocatedType;
        }

        public IRType allocatedType() {
            return allocatedType;
        }
    }

    public static final class Gep extends Instruction {
        private final IRType sourceType;

        Gep(BasicBlock parent, Instruction inst, IRType sourceType, List<Value> operands) {
            super(parent, inst, Opcode.GEP, PTR, operands);
            this.sourceType = sourceType;
        }

        public IRType sourceType() {
            return sourceType;
        }
    }

    public static final class Call extends Instruction {
        private final Function callee;

        Call(BasicBlock parent, Instruction inst, Function callee, List<Value> arguments) {
            super(parent, inst, Opcode.CALL, callee.returnType(), arguments);
            this.callee = callee;
        }

        public Function callee() {
            return callee;
        }
    }

    public static final class Branch extends Instruction {
        private final List<BasicBlock> targets;

        Branch(BasicBlock parent, Instruction inst, List<BasicBlock> targets, List<Value> condition) {
            super(parent, inst, Opcode.BR, VOID, condition);
            this.targets = List.copyOf(targets);
        }

        /** True target before false target for a conditional branch. */
        public List<BasicBlock> targets() {
            return targets;
        }
    }
}
