package impl.opt.memory;

import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.IRBuilder;
import impl.ir.IREditor;
import impl.ir.IRModule;
import impl.ir.Instruction;
import impl.ir.PhiInst;
import impl.ir.Value;
import impl.opt.loop.LoopInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static impl.ir.IRType.Scalar.I32;
import static impl.ir.Instruction.Opcode.*;

/** Cache an invariant i32 location across a rotated, straight-line loop. */
public final class LoopMemoryPromotion {
    private final AliasAnalysis aliases = new AliasAnalysis();

    public boolean run(IRModule module) {
        boolean changed = false;
        for (Function f : module.functions()) {
            if (f.isDeclaration()) continue;
            for (LoopInfo.Loop loop : new LoopInfo(f).loops()) {
                if (loop.members().size() != 1 || loop.entries().size() != 1 || loop.exits().size() != 1) continue;
                // An adjacent loop processed above may already have split a shared edge.
                if (!current(loop.entries().get(0)) || !current(loop.exits().get(0))) continue;
                changed |= promote(loop, module);
            }
        }
        return changed;
    }

    private static boolean current(LoopInfo.Edge edge) {
        return ((Instruction.Branch) edge.from().terminator()).targets().get(edge.slot()) == edge.to();
    }

    private boolean promote(LoopInfo.Loop loop, IRModule module) {
        BasicBlock body = loop.header();
        List<Access> memory = new ArrayList<>();
        for (Instruction inst : body.instructions()) {
            if (inst.opcode() == CALL) return false;
            if (inst.opcode() != LOAD && inst.opcode() != STORE) continue;
            boolean load = inst.opcode() == LOAD;
            Value address = inst.operand(load ? 0 : 1);
            if ((load ? inst.type() : inst.operand(0).type()) != I32) return false;
            memory.add(new Access(inst, address, AddressKey.of(address, I32)));
        }

        // Limit new loop-carried state. A larger set can cause spills at -O0.
        for (Access first : memory) {
            if (first.inst().opcode() != LOAD || !invariant(first.address(), body)) continue;
            // Dynamic groups still have a scalar tail. For a direct stack slot the
            // extra transfers at the guard and tail can cost more than a stack load.
            if (first.address() instanceof Instruction.Alloca && loop.preheader() == null) continue;
            List<Instruction> group = new ArrayList<>();
            boolean writes = false;
            for (Access other : memory) {
                AliasAnalysis.Relation relation = aliases.alias(first.key(), other.key(), module);
                if (relation == AliasAnalysis.Relation.MAY) {
                    group.clear();
                    break;
                }
                if (relation == AliasAnalysis.Relation.MUST) {
                    group.add(other.inst());
                    writes |= other.inst().opcode() == STORE;
                }
            }
            if (!writes || group.isEmpty() || group.get(0) != first.inst()) continue;
            rewrite(loop, first.address(), group);
            return true;
        }
        return false;
    }

    private static boolean invariant(Value address, BasicBlock body) {
        while (address instanceof Instruction inst && inst.parent() == body) {
            if (!(inst instanceof Instruction.Gep)) return false;
            for (int i = 1; i < inst.operandCount(); i++) {
                if (inst.operand(i) instanceof Instruction index && index.parent() == body) return false;
            }
            address = inst.operand(0);
        }
        return true;
    }

    private static void rewrite(LoopInfo.Loop loop, Value address, List<Instruction> accesses) {
        BasicBlock body = loop.header();
        // Only take the load and writeback on paths which actually executed a group.
        BasicBlock entry = split(loop.entries().get(0), "cache.init");
        BasicBlock exit = split(loop.exits().get(0), "cache.flush");
        List<Instruction> path = new ArrayList<>();
        for (Value p = address; p instanceof Instruction inst && inst.parent() == body; p = inst.operand(0)) {
            path.add(inst);
        }
        for (int i = path.size() - 1; i >= 0; i--) IREditor.moveBefore(path.get(i), entry.terminator());

        IRBuilder b = new IRBuilder(body.function());
        b.positionBefore(entry.terminator());
        Value initial = b.createLoad(I32, address);
        b.positionAtEnd(body);
        PhiInst phi = b.createPhi(I32);
        phi.addIncoming(entry, initial);
        Value value = phi;
        for (Instruction inst : accesses) {
            if (inst.opcode() == LOAD) inst.replaceAllUsesWith(value);
            else value = inst.operand(0);
            inst.eraseFromParent();
        }
        phi.addIncoming(body, value);
        b.positionBefore(exit.terminator());
        b.createStore(value, address);
    }

    private static BasicBlock split(LoopInfo.Edge edge, String name) {
        BasicBlock mid = edge.from().function().addBlock(name);
        for (Instruction inst : edge.to().instructions()) {
            if (!(inst instanceof PhiInst phi)) break;
            for (int i = 0; i < phi.operandCount(); i++) {
                if (phi.incomingBlock(i) == edge.from()) {
                    phi.addIncoming(mid, phi.operand(i));
                    break;
                }
            }
        }
        IREditor.redirectEdge(edge.from(), edge.slot(), mid, Map.of());
        IRBuilder b = new IRBuilder(mid.function());
        b.positionAtEnd(mid);
        b.createBr(edge.to());
        return mid;
    }

    private record Access(Instruction inst, Value address, AddressKey key) {}
}
