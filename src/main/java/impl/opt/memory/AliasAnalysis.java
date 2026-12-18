package impl.opt.memory;

import impl.ir.ConstantInt;
import impl.ir.IRModule;
import impl.ir.IRType;
import impl.ir.Value;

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
            return Relation.MAY;
        }
        return Relation.MAY;
    }
}