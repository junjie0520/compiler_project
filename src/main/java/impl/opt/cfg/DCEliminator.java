package impl.opt.cfg;

import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.IRModule;
import impl.ir.Instruction;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.Set;

public class DCEliminator {
    public DCEliminator(){}

    public boolean run(IRModule module){
        boolean changed = false;
        for (Function function : module.functions()) {
            if (!function.isDeclaration()) changed |= eliminateDeadInstructions(function);
        }
        return changed;
    }

    private static boolean eliminateDeadInstructions(Function function) {
        Deque<Instruction> pending = new ArrayDeque<>();
        for (BasicBlock block : function.blocks()) {
            for (Instruction instruction : block.instructions()) {
                if (isTriviallyDead(instruction)) pending.addLast(instruction);
            }
        }

        boolean changed = false;
        while (!pending.isEmpty()) {
            Instruction instruction = pending.removeFirst();
            if (!isTriviallyDead(instruction)) continue;

            Set<Instruction> definitions = operandDefinitions(instruction);
            instruction.eraseFromParent();
            changed = true;
            for (Instruction definition : definitions) {
                if (isTriviallyDead(definition)) pending.addLast(definition);
            }
        }
        return changed;
    }

    private static boolean isTriviallyDead(Instruction instruction) {
        if (instruction.parent() == null || !instruction.uses().isEmpty()) return false;
        return switch (instruction.opcode()) {
            case ADD, SUB, MUL, AND, ASHR, INSERT, SHUFFLE, EXTRACT, PTR_LE, PTR_EQ, ICMP, ZEXT, SEXT, TRUNC, SELECT, GEP, PHI -> true;
            default -> false;
        };
    }

    private static Set<Instruction> operandDefinitions(Instruction instruction) {
        Set<Instruction> definitions = new LinkedHashSet<>();
        for (int i = 0; i < instruction.operandCount(); i++) {
            if (instruction.operand(i) instanceof Instruction definition) {
                definitions.add(definition);
            }
        }
        return definitions;
    }
}
