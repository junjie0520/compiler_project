package impl.opt.call;

import impl.ir.BasicBlock;
import impl.ir.Function;
import impl.ir.IRModule;
import impl.ir.IRType;
import impl.ir.Instruction;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Pre-checks call sites and estimates inlining budgets without modifying IR. */
public final class InlinePlan {
    private static final int MAX_CALLEE_INSTRUCTIONS = 24;
    private static final int MAX_CALLER_GROWTH = 80;

    public record Candidate(Instruction.Call call, Function caller, Function callee,
                            int calleeInstructions, boolean multiBlock, boolean multiReturn) {}

    private final Map<Instruction.Call, Candidate> candidates = new LinkedHashMap<>();

    private InlinePlan() {}

    public static InlinePlan build(IRModule module, CallGraph callGraph, SideEffectAnalysis effects) {
        InlinePlan plan = new InlinePlan();
        for (Function caller : module.functions()) {
            if (caller.isDeclaration()) continue;
            for (BasicBlock block : caller.blocks()) {
                for (Instruction instruction : block.instructions()) {
                    if (instruction.opcode() != Instruction.Opcode.CALL) continue;
                    Instruction.Call call = (Instruction.Call) instruction;
                    Candidate candidate = evaluate(call, caller, callGraph, effects);
                    if (candidate != null) plan.candidates.put(call, candidate);
                }
            }
        }
        return plan;
    }

    private static Candidate evaluate(Instruction.Call call, Function caller,
                                      CallGraph callGraph, SideEffectAnalysis effects) {
        Function callee = call.callee();
        if (callee.isDeclaration() || callee == caller) return null;
        if (callGraph.isRecursive(callee)) return null;
        if (!callGraph.recursiveComponent(callee).isEmpty()) return null;
        if (callee.returnType() != IRType.Scalar.I32) return null;
        for (Function.Parameter parameter : callee.parameters()) {
            if (parameter.type() != IRType.Scalar.I32) return null;
        }
        // The cloned entry must be phi-free so redirectEdge can attach it with an empty map.
        List<Instruction> entryInstructions = callee.entry().instructions();
        if (!entryInstructions.isEmpty()
                && entryInstructions.get(0).opcode() == Instruction.Opcode.PHI) {
            return null;
        }
        int instructionCount = 0;
        boolean multiReturn = false;
        for (BasicBlock block : callee.blocks()) {
            Instruction terminator = block.terminator();
            if (terminator != null && terminator.opcode() == Instruction.Opcode.RET) {
                multiReturn = true;
            }
            for (Instruction instruction : block.instructions()) {
                instructionCount++;
                if (instruction.opcode() == Instruction.Opcode.ALLOCA) return null;
            }
        }
        if (instructionCount > MAX_CALLEE_INSTRUCTIONS) return null;
        boolean multiBlock = callee.blocks().size() > 1;
        int growth = instructionCount - 1;
        if (growth > MAX_CALLER_GROWTH) return null;
        return new Candidate(call, caller, callee, instructionCount, multiBlock, multiReturn);
    }

    public List<Candidate> candidates() {
        return new ArrayList<>(candidates.values());
    }

    public Candidate candidateFor(Instruction.Call call) {
        return candidates.get(call);
    }
}