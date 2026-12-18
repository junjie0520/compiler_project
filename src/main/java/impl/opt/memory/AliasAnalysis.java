package impl.opt.memory;

import impl.ir.ConstantInt;
import impl.ir.GlobalVariable;
import impl.ir.IRModule;
import impl.ir.IRType;
import impl.ir.Instruction;

import java.util.ArrayList;
import java.util.List;

/** Classifies two address keys as must-alias, no-alias, or may-alias. */
public final class AliasAnalysis {
    public enum Relation { MUST, NO, MAY }

    public Relation alias(AddressKey a, AddressKey b, IRModule module) {
        if (a.rootKind() == AddressKey.RootKind.UNKNOWN || b.rootKind() == AddressKey.RootKind.UNKNOWN) {
            return Relation.MAY;
        }
        if (a.samePath(b) && a.accessType().equals(b.accessType())) {
            return Relation.MUST;
        }
        // Distinct local allocations or distinct globals cannot overlap.
        if (a.rootKind() == AddressKey.RootKind.LOCAL && b.rootKind() == AddressKey.RootKind.LOCAL
                && a.root() != b.root()) {
            return Relation.NO;
        }
        if (a.rootKind() == AddressKey.RootKind.GLOBAL && b.rootKind() == AddressKey.RootKind.GLOBAL
                && a.root() != b.root()) {
            return Relation.NO;
        }
        if (a.rootKind() == AddressKey.RootKind.LOCAL && b.rootKind() == AddressKey.RootKind.GLOBAL) {
            return Relation.NO;
        }
        if (a.rootKind() == AddressKey.RootKind.GLOBAL && b.rootKind() == AddressKey.RootKind.LOCAL) {
            return Relation.NO;
        }
        if (a.root() == b.root()) {
            List<Integer> left = constantPath(a, module);
            List<Integer> right = constantPath(b, module);
            if (left == null || right == null) return Relation.MAY;
            for (int i = 0; i < Math.min(left.size(), right.size()); i++) {
                if (!left.get(i).equals(right.get(i))) return Relation.NO;
            }
            if (left.equals(right) && a.accessType().equals(b.accessType())) return Relation.MUST;
        }
        return Relation.MAY;
    }

    /** Flattens only in-bounds aggregate accesses whose widths match the selected subobjects. */
    private static List<Integer> constantPath(AddressKey key, IRModule module) {
        IRType type;
        if (key.root() instanceof Instruction.Alloca alloca) type = alloca.allocatedType();
        else if (key.root() instanceof GlobalVariable global) type = global.storedType();
        else return null; // Opaque array parameters do not carry a verified root type here.

        List<Integer> path = new ArrayList<>();
        for (AddressKey.Step step : key.steps()) {
            if (!type.equals(step.sourceType()) || step.indices().isEmpty()
                    || !(step.indices().get(0) instanceof ConstantInt base) || base.value() != 0) return null;
            for (int i = 1; i < step.indices().size(); i++) {
                if (!(step.indices().get(i) instanceof ConstantInt constant)) return null;
                int index = constant.value();
                if (index < 0) return null;
                if (type instanceof IRType.Array array && index < array.length()) {
                    type = array.element();
                } else if (type instanceof IRType.Struct struct && index < module.fields(struct).size()) {
                    type = module.fields(struct).get(index);
                } else {
                    return null;
                }
                path.add(index);
            }
        }
        return type.equals(key.accessType()) ? path : null;
    }
}
