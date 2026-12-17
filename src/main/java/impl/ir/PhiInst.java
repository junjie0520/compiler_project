package impl.ir;

import java.util.ArrayList;
import java.util.List;

/** Incoming values are normal operands. Their indexes also identify the incoming edges. */
public final class PhiInst extends Instruction {
    private final List<BasicBlock> incomingBlocks = new ArrayList<>();

    PhiInst(BasicBlock parent, Instruction target, IRType type) {
        super(parent, target, Opcode.PHI, IRType.requireValueType(type), List.of());
    }

    public void addIncoming(BasicBlock predecessor, Value value) {
        requireParent();
        if (predecessor.function() != parent().function() || !value.type().equals(type())) {
            throw new IllegalArgumentException("phi incoming block or value has the wrong function or type");
        }
        addOperand(value);
        incomingBlocks.add(predecessor);
    }

    public BasicBlock incomingBlock(int index) {
        return incomingBlocks.get(index);
    }

    /** Relabels a checked incoming edge while keeping its value and Use at the same index. */
    void replaceIncomingBlock(int index, BasicBlock predecessor) {
        incomingBlocks.set(index, predecessor);
    }

    public void removeIncoming(int index) {
        requireParent();
        incomingBlocks.remove(index);
        removeOperand(index);
    }

    @Override
    void onErase() {
        incomingBlocks.clear();
    }
}
