package impl.opt.loop;

import impl.analysis.CFGraph;
import impl.analysis.DominatorTree;
import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.GlobalVariable;
import impl.ir.IREditor;
import impl.ir.IRModule;
import impl.ir.Instruction;
import impl.ir.Use;
import impl.opt.loop.LoopInfo.Loop;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;

import static impl.ir.IRType.Scalar.I32;

/** Moves loop-invariant computations that are safe to execute before the first iteration. */
public final class LICM {
    public boolean run(IRModule module) {
        boolean changed = false;
        for (Function function : module.functions()) {
            if (!function.isDeclaration()) changed |= hoistInFunction(function);
        }
        return changed;
    }

    private static boolean hoistInFunction(Function function) {
        DominatorTree dominators = null;
        boolean changed = false;
        for (Loop loop : new LoopInfo(function).loops()) {
            BasicBlock preheader = loop.preheader();
            if (preheader == null) continue;
            if (dominators == null) dominators = new DominatorTree(new CFGraph(function));
            if (dominators.dominates(preheader, loop.header())) {
                changed |= hoistInLoop(loop, dominators);
            }
        }
        return changed;
    }

    private static boolean hoistInLoop(Loop loop, DominatorTree dominators) {
        BasicBlock preheader = loop.preheader();
        Instruction anchor = preheader.terminator();
        boolean stableMemory = hasNoStoresOrCalls(loop);
        Set<Instruction> queued = new HashSet<>();
        Deque<Instruction> pending = new ArrayDeque<>();
        for (BasicBlock block : loop.members()) {
            for (Instruction instruction : block.instructions()) {
                enqueue(instruction, stableMemory, queued, pending);
            }
        }

        boolean changed = false;
        while (!pending.isEmpty()) {
            Instruction instruction = pending.removeFirst();
            queued.remove(instruction);
            if (!operandsAvailable(instruction, loop, dominators)) continue;

            IREditor.moveBefore(instruction, anchor);
            changed = true;
            // Moving a definition may make a previously rejected user invariant.
            for (Use use : instruction.uses()) {
                Instruction user = use.user();
                if (loop.members().contains(user.parent())) {
                    enqueue(user, stableMemory, queued, pending);
                }
            }
        }
        return changed;
    }

    private static void enqueue(Instruction instruction, boolean stableMemory,
                                Set<Instruction> queued, Deque<Instruction> pending) {
        if (!instruction.uses().isEmpty() && canSpeculate(instruction, stableMemory) && queued.add(instruction)) {
            pending.addLast(instruction);
        }
    }

    private static boolean operandsAvailable(Instruction instruction, Loop loop, DominatorTree dominators) {
        for (int i = 0; i < instruction.operandCount(); i++) {
            if (instruction.operand(i) instanceof Instruction definition) {
                BasicBlock block = definition.parent();
                if (loop.members().contains(block) || !dominators.dominates(block, loop.preheader())) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean canSpeculate(Instruction instruction, boolean stableMemory) {
        return switch (instruction.opcode()) {
            case ADD, SUB, MUL, ICMP, ZEXT, GEP -> true;
            case LOAD -> stableMemory && instruction.type() == I32
                    && instruction.operand(0) instanceof GlobalVariable global && global.storedType() == I32;
            default -> false;
        };
    }

    private static boolean hasNoStoresOrCalls(Loop loop) {
        for (BasicBlock block : loop.members()) {
            for (Instruction instruction : block.instructions()) {
                if (instruction.opcode() == Instruction.Opcode.STORE || instruction.opcode() == Instruction.Opcode.CALL) {
                    return false;
                }
            }
        }
        return true;
    }
}
