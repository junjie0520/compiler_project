package impl.ir;

import java.util.List;

import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.IRType.Scalar.PTR;
import static impl.ir.Instruction.Opcode.ADD;
import static impl.ir.Instruction.Opcode.SUB;

public final class StructuredIRTest {
    public static void main(String[] args) {
        buildFunctionWithLoopAndMemory();
        replaceAndEraseOperands();
        rejectInvalidConstruction();
        System.out.println("[PASS] structured IR construction and def-use");
    }

    static IRModule buildFunctionWithLoopAndMemory() {
        IRModule module = new IRModule();
        IRType.Array array = new IRType.Array(4, I32);
        IRType.Struct pair = module.defineStruct("Pair", List.of(I32, array));
        GlobalVariable global = module.addGlobal("pair", pair);
        Function write = module.addFunction("write", I32, List.of(I32));
        Function function = module.addFunction("fill", I32, List.of(I32));
        BasicBlock entry = function.addBlock("entry");
        BasicBlock header = function.addBlock("header");
        BasicBlock body = function.addBlock("body");
        BasicBlock exit = function.addBlock("exit");

        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        Instruction.Alloca slot = builder.createAlloca(I32);
        Value limit = function.parameters().get(0);
        builder.createStore(limit, slot);
        Instruction loaded = builder.createLoad(I32, slot);
        Instruction.Gep data = builder.createGep(pair, global, List.of(i32(0), i32(1)));
        builder.createBr(header);

        builder.positionAtEnd(header);
        PhiInst index = builder.createPhi(I32);
        index.addIncoming(entry, i32(0));
        Instruction.Compare condition = builder.createICmp(Instruction.Predicate.SLT, index, loaded);
        Instruction.Branch branch = builder.createCondBr(condition, body, exit);

        builder.positionAtEnd(body);
        Instruction.Gep element = builder.createGep(array, data, List.of(i32(0), index));
        builder.createStore(index, element);
        Instruction next = builder.createBinary(ADD, index, i32(1));
        builder.createBr(header);
        index.addIncoming(body, next);

        builder.positionAtEnd(exit);
        builder.createRet(builder.createCall(write, List.of(index)));

        check(module.fields(pair).get(1).equals(array), "struct layout");
        check(global.type() == PTR && global.storedType().equals(pair), "global type");
        check(write.isDeclaration() && function.entry() == entry, "function declaration and entry");
        check(branch.targets().equals(List.of(body, exit)), "conditional branch targets");
        check(header.instructions().get(0) == index && header.terminator() == branch, "header instruction order");
        check(index.incomingBlock(1) == body && index.operand(1) == next, "loop-carried phi input");
        check(element.sourceType().equals(array) && element.operand(2) == index, "typed array access");
        check(function.blocks().stream().allMatch(block -> block.terminator() != null), "complete function");
        return module;
    }

    private static void replaceAndEraseOperands() {
        Function function = new IRModule().addFunction("mutate", I32, List.of(I32));
        BasicBlock entry = function.addBlock("entry");
        BasicBlock merge = function.addBlock("merge");
        IRBuilder builder = new IRBuilder(function);
        builder.positionAtEnd(entry);
        Value parameter = function.parameters().get(0);
        Instruction original = builder.createBinary(ADD, parameter, i32(1));
        Instruction user = builder.createBinary(SUB, original, original);
        builder.createBr(merge);

        builder.positionAtEnd(merge);
        builder.createRet(user);
        PhiInst phi = builder.createPhi(I32);
        phi.addIncoming(entry, original);
        check(merge.instructions().get(0) == phi, "late phi insertion stays before the terminator");
        check(original.uses().size() == 3, "each operand slot owns a use");
        expect(IllegalStateException.class, original::eraseFromParent);

        user.setOperand(0, parameter);
        check(original.uses().size() == 2, "single-operand replacement");
        original.replaceAllUsesWith(parameter);
        check(user.operand(0) == parameter && user.operand(1) == parameter && phi.operand(0) == parameter,
                "replace all remaining uses including phi inputs");
        original.eraseFromParent();
        check(original.parent() == null && !entry.instructions().contains(original), "erased instruction detached");
        check(parameter.uses().size() == 3, "erasure disconnects operand uses");

        phi.addIncoming(entry, parameter);
        phi.removeIncoming(0);
        check(parameter.uses().stream().filter(use -> use.user() == phi).allMatch(use -> use.index() == 0),
                "remaining phi use reindexed");
        phi.eraseFromParent();
        check(parameter.uses().size() == 2, "phi erasure disconnects incoming values");
    }

    private static void rejectInvalidConstruction() {
        IRModule module = new IRModule();
        Function first = module.addFunction("first", I32, List.of(I32));
        Function second = module.addFunction("second", I32, List.of());
        BasicBlock entry = first.addBlock("entry");
        BasicBlock other = second.addBlock("entry");
        IRBuilder builder = new IRBuilder(first);
        builder.positionAtEnd(entry);

        Value shared = i32(7);
        Value parameter = first.parameters().get(0);
        builder.createBinary(ADD, shared, parameter);
        expect(IllegalArgumentException.class, () -> builder.createBr(other));
        expect(IllegalArgumentException.class, () -> builder.createStore(shared, parameter));
        check(shared.uses().size() == 1, "rejected construction leaves use list unchanged");
        builder.createRet(parameter);
        expect(IllegalStateException.class, () -> builder.createBinary(ADD, shared, shared));

        IRBuilder otherBuilder = new IRBuilder(second);
        otherBuilder.positionAtEnd(other);
        // The first operand is legal, but the second belongs to a different function.
        expect(IllegalArgumentException.class, () -> otherBuilder.createBinary(ADD, shared, parameter));
        check(other.instructions().isEmpty() && shared.uses().size() == 1,
                "validation must finish before linking any operand");
        Instruction ret = otherBuilder.createRet(shared);
        expect(IllegalArgumentException.class, () -> shared.replaceAllUsesWith(parameter));
        check(ret.operand(0) == shared && shared.uses().size() == 2, "rejected RAUW leaves every use unchanged");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void expect(Class<? extends RuntimeException> type, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException failure) {
            if (type.isInstance(failure)) return;
            throw failure;
        }
        throw new AssertionError("expected " + type.getSimpleName());
    }
}
