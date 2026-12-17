package impl.ir;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

public final class BasicBlock {
    private final Function function;
    private final String nameHint;
    private final List<Instruction> instructions = new ArrayList<>();
    private int phiCount;

    BasicBlock(Function function, String nameHint) {
        this.function = function;
        this.nameHint = Objects.requireNonNull(nameHint);
    }

    public String nameHint() {
        return nameHint;
    }

    public Function function() {
        return function;
    }

    public List<Instruction> instructions() {
        return Collections.unmodifiableList(instructions);
    }

    public Instruction terminator() {
        if (instructions.isEmpty()) return null;
        Instruction last = instructions.get(instructions.size() - 1);
        return last.isTerminator() ? last : null;
    }

    void checkInsertion(Instruction.Opcode opcode) {
        if (terminator() != null && opcode != Instruction.Opcode.PHI) {
            throw new IllegalStateException("cannot append after a terminator");
        }
    }

    void insert(Instruction instruction) {
        if (instruction.opcode() == Instruction.Opcode.PHI) {
            instructions.add(phiCount++, instruction);
        } else {
            instructions.add(instruction);
        }
    }

    int checkedAnchorIndex(Instruction anchor) {
        if (anchor.parent() != this) {
            throw new IllegalStateException("insertion anchor is no longer in this block");
        }
        if (anchor.opcode() == Instruction.Opcode.PHI) {
            throw new IllegalArgumentException("cannot insert before a phi");
        }
        int index = instructions.indexOf(anchor);
        if (index < 0) {
            throw new IllegalStateException("insertion anchor is no longer in this block");
        }
        return index;
    }

    void insertBefore(Instruction instruction, int anchorIndex) {
        instructions.add(anchorIndex, instruction);
    }

    /** Appends a checked non-Phi suffix to a different, unterminated block in the same function. */
    void moveSuffixTo(int fromIndex, BasicBlock target) {
        List<Instruction> suffix = instructions.subList(fromIndex, instructions.size());
        target.instructions.addAll(suffix);
        for (Instruction instruction : suffix) instruction.reattachTo(target);
        suffix.clear();
    }

    void remove(Instruction instruction) {
        instructions.remove(instruction);
        if (instruction.opcode() == Instruction.Opcode.PHI) phiCount--;
    }
}
