package impl.ir;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static impl.ir.IRType.Scalar.I1;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.IRType.Scalar.I64;
import static impl.ir.IRType.Scalar.PTR;
import static impl.ir.IRType.Scalar.VOID;
import static impl.ir.Instruction.Opcode.*;

/** Creates typed instructions in a function and maintains their operand use lists. */
public final class IRBuilder {
    private final Function function;
    private BasicBlock block;
    private Instruction inst;

    public IRBuilder(Function function) {
        this.function = Objects.requireNonNull(function);
    }

    public void positionAtEnd(BasicBlock target) {
        requireLocalBlock(target);
        block = target;
        inst = null;
    }

    public void positionBefore(Instruction target){
        BasicBlock target_block = target.parent();
        if(target.parent()==null) throw new IllegalStateException("no insertion block");
        requireLocalBlock(target_block);
        target_block.checkedAnchorIndex(target);
        block = target_block;
        inst = target;
    }

    public BasicBlock insertionBlock() {
        if (block == null) throw new IllegalStateException("no insertion block");
        return block;
    }

    public Instruction createBinary(Instruction.Opcode opcode, Value left, Value right) {
        switch (opcode) { // 检查算术操作码
            case ADD, SUB, MUL, SDIV, SREM, AND, ASHR -> { } // 允许算术右移
            default -> throw new IllegalArgumentException("expected an integer arithmetic opcode"); // 拒绝其他操作
        }
        IRType type = (opcode == MUL || opcode == ASHR) && left.type() == I64 ? I64 : I32;
        requireType(left, type);
        requireType(right, type);
        return new Instruction(insertionBlock(), inst, opcode, type, List.of(left, right));
    }

    public Instruction.Compare createICmp(Instruction.Predicate predicate, Value left, Value right) {
        Objects.requireNonNull(predicate);
        requireType(left, I32);
        requireType(right, I32);
        return new Instruction.Compare(insertionBlock(), inst, predicate, left, right);
    }

    public Instruction createZExt(Value condition) {
        requireType(condition, I1);
        return new Instruction(insertionBlock(), inst, ZEXT, I32, List.of(condition));
    }

    public Instruction createSExt(Value value) {
        requireType(value, I32);
        return new Instruction(insertionBlock(), inst, SEXT, I64, List.of(value));
    }

    public Instruction createTrunc(Value value) {
        requireType(value, I64);
        return new Instruction(insertionBlock(), inst, TRUNC, I32, List.of(value));
    }

    public Instruction createSelect(Value condition, Value ifTrue, Value ifFalse) {
        requireType(condition, I1);
        requireType(ifTrue, I32);
        requireType(ifFalse, I32);
        return new Instruction(insertionBlock(), inst, SELECT, I32, List.of(condition, ifTrue, ifFalse));
    }

    public Instruction.Alloca createAlloca(IRType type) {
        return new Instruction.Alloca(insertionBlock(), inst, IRType.requireValueType(type));
    }

    public Instruction createLoad(IRType type, Value address) {
        requireType(address, PTR);
        return new Instruction(insertionBlock(), inst, LOAD, IRType.requireValueType(type), List.of(address));
    }

    public Instruction createStore(Value value, Value address) {
        requireType(address, PTR);
        return new Instruction(insertionBlock(), inst, STORE, VOID, List.of(value, address));
    }

    public Instruction.Gep createGep(IRType sourceType, Value address, List<? extends Value> indices) {
        IRType.requireValueType(sourceType);
        requireType(address, PTR);
        if (indices.isEmpty()) throw new IllegalArgumentException("GEP requires an index");
        List<Value> operands = new ArrayList<>(indices.size() + 1);
        operands.add(address);
        for (Value index : indices) {
            requireType(index, I32);
            operands.add(index);
        }
        return new Instruction.Gep(insertionBlock(), inst, sourceType, operands);
    }

    public Instruction.Call createCall(Function callee, List<? extends Value> arguments) {
        if (callee.module() != function.module()) {
            throw new IllegalArgumentException("callee belongs to a different module");
        }
        if (arguments.size() != callee.parameters().size()) {
            throw new IllegalArgumentException("wrong number of arguments to " + callee.name());
        }
        for (int i = 0; i < arguments.size(); i++) {
            requireType(arguments.get(i), callee.parameters().get(i).type());
        }
        return new Instruction.Call(insertionBlock(), inst, callee, List.copyOf(arguments));
    }

    public PhiInst createPhi(IRType type) {
        return new PhiInst(insertionBlock(), inst, type);
    }

    public Instruction.Branch createBr(BasicBlock target) {
        requireLocalBlock(target);
        return new Instruction.Branch(insertionBlock(), inst, List.of(target), List.of());
    }

    public Instruction.Branch createCondBr(Value condition, BasicBlock ifTrue, BasicBlock ifFalse) {
        requireType(condition, I1);
        requireLocalBlock(ifTrue);
        requireLocalBlock(ifFalse);
        return new Instruction.Branch(insertionBlock(), inst, List.of(ifTrue, ifFalse), List.of(condition));
    }

    public Instruction createRet(Value value) {
        requireType(value, function.returnType());
        return new Instruction(insertionBlock(), inst, RET, VOID, List.of(value));
    }

    public Instruction createRetVoid() {
        if (function.returnType() != VOID) throw new IllegalStateException("function must return a value");
        return new Instruction(insertionBlock(), inst, RET, VOID, List.of());
    }

    private void requireLocalBlock(BasicBlock target) {
        if (target.function() != function) throw new IllegalArgumentException("block belongs to a different function");
    }

    private static void requireType(Value value, IRType expected) {
        if (!value.type().equals(expected)) {
            throw new IllegalArgumentException("expected " + expected + ", got " + value.type());
        }
    }
}
