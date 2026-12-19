package impl.opt.loop;

import impl.ir.*;
import impl.opt.loop.CountedLoop.State;
import impl.opt.memory.AddressKey;

import java.util.*;

import static impl.ir.ConstantInt.i32;
import static impl.ir.IRType.Scalar.I32;
import static impl.ir.IRType.Vector.I32X4;
import static impl.ir.Instruction.Opcode.*;
import static impl.ir.Instruction.Predicate.*;

/** Strip-mine a checked zero-based counted loop into groups of four i32 lanes. */
final class LoopVectorize {
    private final CountedLoop plan;
    private final IRBuilder b;
    private final Map<Value, Value> broadcasts = new LinkedHashMap<>();
    private final Set<Value> aliasChecks = new LinkedHashSet<>();
    private Value write;
    private State sum;
    private boolean usesIndex;

    private LoopVectorize(CountedLoop plan) {
        this.plan = plan;
        b = new IRBuilder(plan.loop().header().function());
    }

    // 先检查循环形状和数据依赖，再按预算选择生成方案。返回 0 表示没有改写 IR。
    static int tryVectorize(CountedLoop plan, int budget) {
        int size = plan.bodyInstructions().size();
        if (plan.states().size() > 2 || size > 20) return 0;
        int bound = plan.bound() instanceof ConstantInt c ? c.value() : Integer.MAX_VALUE;
        if (bound < 16) return 0;

        LoopVectorize vectorizer = new LoopVectorize(plan);
        if (!vectorizer.analyze()) return 0;
        Schedule schedule = vectorizer.schedule(size, bound);
        if (schedule.cost() > budget) return 0;
        vectorizer.emit(schedule.step(), schedule.factor());
        return schedule.cost();
    }

    /** step 是向量主循环每轮处理的元素数，factor 是标量尾循环的展开倍数。 */
    private record Schedule(int step, int factor, int cost) {}

    private Schedule schedule(int size, int bound) {
        // 已知长度如 48，选 16 可以消除整段尾循环。动态长度的小循环体优先选 32。
        boolean preferWide = bound == Integer.MAX_VALUE || bound % 32 < 16;
        int step = size <= 10 && bound >= 32 && preferWide ? 32 : 16;
        int factor = size <= 10 ? 4 : 2;
        // 若运行时可能因别名回退，标量路径需要处理整个数组。
        if (plan.bound() instanceof ConstantInt && bound % step < factor && aliasChecks.isEmpty()) factor = 1;
        int vectorCost = step / 4 * size + 12;
        int tailCost = factor > 1 ? factor * size + 6 : 0;
        return new Schedule(step, factor, vectorCost + tailCost);
    }

    private boolean analyze() {
        for (State state : plan.states()) {
            if (state.phi() == plan.index()) continue;
            if (!additiveChain(state)) return false;
            sum = state;
        }
        if (plan.increment().uses().size() != 1) return false;
        Set<Value> reads = new LinkedHashSet<>();
        for (Instruction inst : plan.bodyInstructions()) {
            if (inst != plan.increment() && !analyzeInstruction(inst, reads)) return false;
        }
        if (write == null) return sum != null && (usesIndex || !reads.isEmpty());

        // 已知同址或属于不同对象的读写无需生成运行时判断。
        for (Value read : reads) {
            if (read != write && !separateObjects(read, write)) aliasChecks.add(read);
        }
        return true;
    }

    private boolean analyzeInstruction(Instruction inst, Set<Value> reads) {
        return switch (inst.opcode()) {
            case GEP -> contiguousAccess((Instruction.Gep) inst);
            case LOAD -> {
                if (inst.type() != I32 || !(inst.operand(0) instanceof Instruction.Gep addr)
                        || plan.invariant(addr)) yield false;
                reads.add(addr.operand(0));
                yield true;
            }
            case STORE -> {
                if (write != null || !(inst.operand(1) instanceof Instruction.Gep addr)
                        || plan.invariant(addr) || !data(inst.operand(0))) yield false;
                write = addr.operand(0);
                yield true;
            }
            case ADD, SUB, MUL -> data(inst.operand(0)) && data(inst.operand(1));
            case SDIV, SREM -> CountedLoop.safeDivisor(inst.operand(1))
                    && data(inst.operand(0)) && data(inst.operand(1));
            default -> false;
        };
    }

    /** 仅允许固定基址的 i32 数组按原始计数器连续访问。 */
    private boolean contiguousAccess(Instruction.Gep gep) {
        return plan.unitStride(gep) && gep.operand(1) instanceof ConstantInt
                && ((IRType.Array) gep.sourceType()).element() == I32 && plan.invariant(gep.operand(0));
    }

    // 沿累加器的唯一使用链走到回边。若中途写出前缀和，四路累加会改变可见结果。
    private boolean additiveChain(State state) {
        if (state.phi().type() != I32 || state.next() == state.phi()) return false;
        Value current = state.phi();
        while (current != state.next()) {
            Instruction next = null;
            for (Use use : current.uses()) {
                if (current == state.phi() && !plan.loop().members().contains(use.user().parent())) continue;
                if (next != null || !plan.bodyInstructions().contains(use.user())) return false;
                next = use.user();
                if (next.opcode() != ADD && !(next.opcode() == SUB && use.index() == 0)) return false;
            }
            if (next == null) return false;
            current = next;
        }
        return current.uses().size() == 1 && current.uses().iterator().next().user() == state.phi();
    }

    private boolean data(Value x) {
        if (x.type() != I32) return false;
        if (x == plan.index()) usesIndex = true;
        else if (plan.invariant(x)) broadcasts.put(x, null);
        return true;
    }

    private static boolean separateObjects(Value a, Value b) {
        Object x = AddressKey.of(a, I32).root(), y = AddressKey.of(b, I32).root();
        return x != y && (x instanceof Instruction.Alloca || x instanceof GlobalVariable)
                && (y instanceof Instruction.Alloca || y instanceof GlobalVariable);
    }

    private Value guard(int step) {
        Value ok = b.createICmp(SGE, plan.bound(), i32(step));
        // 每个地址都是 base[i]，所以同址只影响当前元素。部分重叠必须保持迭代顺序。
        for (Value read : aliasChecks) {
            Value aEnd = b.createGep(I32, read, List.of(plan.bound()));
            Value bEnd = b.createGep(I32, write, List.of(plan.bound()));
            Value disjoint = b.createSelect(b.createPointerLE(aEnd, write), i32(1),
                    b.createZExt(b.createPointerLE(bEnd, read)));
            Value safe = b.createSelect(b.createPointerEq(read, write), i32(1), disjoint);
            ok = b.createICmp(NE, b.createSelect(ok, safe, i32(0)), i32(0));
        }
        return ok;
    }

    private void emit(int step, int factor) {
        BasicBlock pre = plan.loop().preheader();
        Function f = pre.function();
        BasicBlock loop = f.addBlock("vector.loop"), done = f.addBlock("vector.done");
        BasicBlock tail = f.addBlock("vector.tail");
        IREditor.redirectEdge(pre, 0, loop, Map.of());
        pre.terminator().eraseFromParent();
        b.positionAtEnd(pre);
        Value limit = b.createBinary(AND, plan.bound(), i32(-step));
        broadcasts.replaceAll((x, ignored) -> x instanceof ConstantInt c ? VectorConstant.splat(c.value())
                : x instanceof ZeroInitializer ? VectorConstant.splat(0) : b.createBroadcast(x));
        b.createCondBr(guard(step), loop, tail);

        b.positionAtEnd(loop);
        PhiInst i = b.createPhi(I32);
        i.addIncoming(pre, i32(0));
        PhiInst lanes = usesIndex ? b.createPhi(I32X4) : null;
        if (usesIndex) lanes.addIncoming(pre, new VectorConstant(0, 1, 2, 3));
        PhiInst acc = sum == null ? null : b.createPhi(I32X4);
        if (acc != null) acc.addIncoming(pre, VectorConstant.splat(0));
        Value partial = emitPacks(step, i, lanes, acc);
        if (acc != null) acc.addIncoming(loop, partial);
        if (usesIndex) lanes.addIncoming(loop, b.createBinary(ADD, lanes, VectorConstant.splat(step)));
        Value next = b.createBinary(ADD, i, i32(step));
        i.addIncoming(loop, next);
        b.createCondBr(b.createICmp(SLT, next, limit), loop, done);

        b.positionAtEnd(done);
        if (sum != null) partial = horizontalSum(partial);
        emitTail(f, pre, done, tail, next, partial, factor);
    }

    /** 每组复制四个相邻元素的运算，下一组复用首地址并加常量偏移。 */
    private Value emitPacks(int step, Value i, Value lanes, Value partial) {
        Map<Value, Value> bases = new HashMap<>();
        for (int offset = 0; offset < step; offset += 4) {
            Map<Value, Value> values = new HashMap<>(broadcasts);
            if (sum != null) values.put(sum.phi(), partial);
            if (usesIndex) values.put(plan.index(), offset == 0 ? lanes
                    : b.createBinary(ADD, lanes, VectorConstant.splat(offset)));
            for (Instruction inst : plan.bodyInstructions()) {
                if (inst == plan.increment()) continue;
                Value x = values.get(inst.operand(0));
                switch (inst.opcode()) {
                    case GEP -> {
                        Value base = bases.computeIfAbsent(inst.operand(0),
                                ptr -> b.createGep(I32, ptr, List.of(i)));
                        values.put(inst, offset == 0 ? base : b.createGep(I32, base, List.of(i32(offset))));
                    }
                    case LOAD -> values.put(inst, b.createLoad(I32X4, x));
                    case STORE -> b.createStore(x, values.get(inst.operand(1)));
                    default -> values.put(inst, b.createBinary(inst.opcode(), x, values.get(inst.operand(1))));
                }
            }
            if (sum != null) partial = values.get(sum.next());
        }
        return partial;
    }

    // 两轮交换相加得到四路总和。初值只在最后加入一次。
    private Value horizontalSum(Value partial) {
        Value pairs = b.createBinary(ADD, partial, b.createShuffle(partial, new VectorConstant(2, 3, 0, 1)));
        Value total = b.createBinary(ADD, pairs, b.createShuffle(pairs, new VectorConstant(1, 0, 3, 2)));
        return b.createBinary(ADD, sum.initial(), b.createExtractFirst(total));
    }

    /** 标量路径既处理尾部，也处理未通过运行时检查的完整输入。 */
    private void emitTail(Function f, BasicBlock pre, BasicBlock done, BasicBlock tail,
                          Value next, Value partial, int factor) {
        BasicBlock header = plan.loop().header();
        // 恰好整除时，直接回到原循环头完成退出判断。
        if (factor > 1) {
            b.createCondBr(b.createICmp(EQ, next, plan.bound()), header, tail);
            for (State s : plan.states()) s.phi().addIncoming(done, s.phi() == plan.index() ? next : partial);
        } else {
            b.createBr(tail);
        }
        b.positionAtEnd(tail);
        Map<Value, Value> starts = new HashMap<>();
        for (State s : plan.states()) {
            PhiInst start = b.createPhi(I32);
            start.addIncoming(pre, s.initial());
            start.addIncoming(done, s.phi() == plan.index() ? next : partial);
            starts.put(s.phi(), start);
        }
        if (factor > 1) starts = scalarGroups(f, tail, starts, factor);
        for (State s : plan.states()) s.phi().addIncoming(b.insertionBlock(), starts.get(s.phi()));
        b.createBr(header);
    }

    // 起点为零或向量步长的倍数。上界向下对齐，避免用 i + factor 比较时溢出。
    private Map<Value, Value> scalarGroups(Function f, BasicBlock pre, Map<Value, Value> starts, int factor) {
        BasicBlock group = f.addBlock("scalar.group"), rest = f.addBlock("scalar.rest");
        Value limit = b.createBinary(AND, plan.bound(), i32(-factor));
        b.createCondBr(b.createICmp(SLT, starts.get(plan.index()), limit), group, rest);
        Map<Value, Value> next = LoopUnroll.emitGroups(b, plan, factor, starts, pre, group, rest, limit);
        Map<Value, Value> current = new HashMap<>();
        b.positionAtEnd(rest);
        for (State s : plan.states()) {
            PhiInst phi = b.createPhi(I32);
            phi.addIncoming(pre, starts.get(s.phi()));
            phi.addIncoming(group, next.get(s.phi()));
            current.put(s.phi(), phi);
        }
        return current;
    }
}
