package impl.opt.memory;

import impl.ir.ConstantInt;
import impl.ir.Function;
import impl.ir.GlobalVariable;
import impl.ir.IRModule;
import impl.ir.IRType;
import impl.ir.Instruction;
import impl.ir.Value;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** A pointer's base object plus the ordered GEP path used to reach it. */
public final class AddressKey {
    public record Step(IRType sourceType, List<Value> indices) {
        public Step {
            indices = List.copyOf(indices);
        }
    }

    public enum RootKind { LOCAL, GLOBAL, PARAM, UNKNOWN }

    private final RootKind rootKind;
    private final Object root;
    private final List<Step> steps;
    private final IRType accessType;

    private AddressKey(RootKind rootKind, Object root, List<Step> steps, IRType accessType) {
        this.rootKind = rootKind;
        this.root = root;
        this.steps = List.copyOf(steps);
        this.accessType = Objects.requireNonNull(accessType);
    }

    public static AddressKey of(Value address, IRType accessType) {
        List<Step> steps = new ArrayList<>();
        Value current = address;
        while (current instanceof Instruction.Gep gep) {
            List<Value> indices = new ArrayList<>();
            for (int i = 1; i < gep.operandCount(); i++) indices.add(gep.operand(i));
            steps.add(0, new Step(gep.sourceType(), indices));
            current = gep.operand(0);
        }
        if (current instanceof Instruction.Alloca alloca) {
            return new AddressKey(RootKind.LOCAL, alloca, steps, accessType);
        }
        if (current instanceof GlobalVariable global) {
            return new AddressKey(RootKind.GLOBAL, global, steps, accessType);
        }
        if (current instanceof Function.Parameter parameter) {
            return new AddressKey(RootKind.PARAM, parameter, steps, accessType);
        }
        return new AddressKey(RootKind.UNKNOWN, current, steps, accessType);
    }

    public RootKind rootKind() { return rootKind; }
    public Object root() { return root; }
    public List<Step> steps() { return steps; }
    public IRType accessType() { return accessType; }

    public boolean samePath(AddressKey other) {
        if (rootKind != other.rootKind || root != other.root) return false;
        if (steps.size() != other.steps.size()) return false;
        for (int i = 0; i < steps.size(); i++) {
            Step a = steps.get(i), b = other.steps.get(i);
            if (!a.sourceType().equals(b.sourceType())) return false;
            if (a.indices().size() != b.indices().size()) return false;
            for (int j = 0; j < a.indices().size(); j++) {
                if (!indexEquals(a.indices().get(j), b.indices().get(j))) return false;
            }
        }
        return true;
    }

    private static boolean indexEquals(Value a, Value b) {
        if (a instanceof ConstantInt ca && b instanceof ConstantInt cb) {
            return ca.value() == cb.value() && ca.type().equals(cb.type());
        }
        return a == b;
    }
}