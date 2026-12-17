package impl.ir;

/** Operations for editing existing IR instructions and blocks. */
public final class IREditor {
    private IREditor() {}
    /**
     * Moves a non-Phi, non-terminator instruction before an anchor in the same function.
     * The caller is responsible for preserving dominance and execution semantics.
     */
    public static void moveBefore(Instruction inst, Instruction anchor) {
        inst.requireParent();
        anchor.requireParent();
        BasicBlock source = inst.parent();
        BasicBlock target = anchor.parent();
        if (source.function() != target.function()) {
            throw new IllegalArgumentException("cannot move an instruction to a different function");
        }
        if (inst.opcode() == Instruction.Opcode.PHI || inst.isTerminator()) {
            throw new IllegalArgumentException("cannot move a phi or terminator");
        }

        int sourceIndex = source.checkedAnchorIndex(inst);
        int targetIndex = target.checkedAnchorIndex(anchor);
        if (source == target) {
            if (sourceIndex == targetIndex || sourceIndex + 1 == targetIndex) return;
            // Removing an earlier instruction shifts the anchor one position left.
            if (sourceIndex < targetIndex) targetIndex--;
        }
        inst.moveTo(target, targetIndex);
    }
}
