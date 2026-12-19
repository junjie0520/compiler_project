package impl.ir;

import impl.TempNamer;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.StringJoiner;

import static impl.ir.IRType.Scalar.VOID;

/** Serializes a complete structured IR module as LLVM IR. */
public final class IRPrinter {
    public String print(IRModule module) {
        StringBuilder out = new StringBuilder();
        for (Function function : module.functions()) {
            if (function.isDeclaration()) emitDeclaration(out, function);
        }
        out.append('\n');

        emitStructTypes(out, module);
        for (GlobalVariable global : module.globals()) emitGlobalVar(out, global);
        for (Function function : module.functions()) {
            if (!function.isDeclaration()) new FunctionPrinter(function).emitFunction(out, function);
        }
        return out.toString();
    }

    private static void emitDeclaration(StringBuilder out, Function function) {
        StringJoiner parameters = new StringJoiner(", ");
        for (Function.Parameter parameter : function.parameters()) {
            parameters.add(toLLVMString(parameter.type()));
        }
        out.append("declare ").append(toLLVMString(function.returnType()))
                .append(" @").append(function.name()).append('(').append(parameters).append(")\n");
    }

    private static void emitStructTypes(StringBuilder out, IRModule module) {
        for (var entry : module.structs().entrySet()) {
            StringJoiner fields = new StringJoiner(", ");
            for (IRType field : entry.getValue()) fields.add(toLLVMString(field));
            out.append(toLLVMString(entry.getKey())).append(" = type { ")
                    .append(fields).append(" }\n");
        }
        out.append('\n');
    }

    private static void emitGlobalVar(StringBuilder out, GlobalVariable global) {
        out.append('@').append(global.name()).append(" = global ")
                .append(toLLVMString(global.storedType())).append(" zeroinitializer\n");
    }

    private static String toLLVMString(IRType type) {
        if (type == IRType.Vector.I32X4) return "<4 x i32>";
        if (type instanceof IRType.Array array) {
            return "[" + array.length() + " x " + toLLVMString(array.element()) + "]";
        }
        if (type instanceof IRType.Struct struct) return "%struct." + struct.name();
        return switch ((IRType.Scalar) type) {
            case I1 -> "i1";
            case I32 -> "i32";
            case I64 -> "i64";
            case PTR -> "ptr";
            case VOID -> "void";
        };
    }

    private static final class FunctionPrinter {
        private final Map<Value, String> valueNames = new IdentityHashMap<>();
        private final Map<BasicBlock, String> blockNames = new IdentityHashMap<>();

        FunctionPrinter(Function function) {
            TempNamer names = new TempNamer();
            for (Function.Parameter parameter : function.parameters()) {
                valueNames.put(parameter, names.newParam());
            }
            // Assign names first because branches and Phi inputs can refer forward.
            for (BasicBlock block : function.blocks()) {
                blockNames.put(block, block == function.entry() ? "entry" : names.newBlock());
                for (Instruction instruction : block.instructions()) {
                    if (instruction.type() != VOID) valueNames.put(instruction, names.newTemp());
                }
            }
        }

        void emitFunction(StringBuilder out, Function function) {
            StringJoiner parameters = new StringJoiner(", ");
            for (Function.Parameter parameter : function.parameters()) {
                parameters.add(typedOperand(parameter));
            }
            out.append("define ").append(toLLVMString(function.returnType()))
                    .append(" @").append(function.name()).append('(').append(parameters).append(") {\n");
            for (BasicBlock block : function.blocks()) {
                out.append(blockNames.get(block)).append(":\n");
                for (Instruction instruction : block.instructions()) {
                    out.append("  ");
                    if (instruction.type() != VOID) out.append(operand(instruction)).append(" = ");
                    out.append(emitInstruction(instruction)).append('\n');
                }
            }
            out.append("}\n\n");
        }

        private String emitInstruction(Instruction instruction) {
            return switch (instruction.opcode()) {
                case ADD, SUB, MUL, SDIV, SREM, AND, ASHR -> emitBinaryInt(instruction); // 打印二元算术
                case INSERT -> "insertelement " + typedOperands(instruction);
                case SHUFFLE -> "shufflevector " + typedOperands(instruction);
                case EXTRACT -> "extractelement " + typedOperands(instruction);
                case PTR_EQ -> "icmp eq " + typedOperand(instruction.operand(0)) + ", "
                        + operand(instruction.operand(1));
                case PTR_LE -> "icmp ule " + typedOperand(instruction.operand(0)) + ", "
                        + operand(instruction.operand(1));
                case ICMP -> emitComparison((Instruction.Compare) instruction);
                case ZEXT, SEXT, TRUNC -> instruction.opcode().name().toLowerCase(Locale.ROOT) + " "
                        + typedOperand(instruction.operand(0)) + " to "
                        + toLLVMString(instruction.type());
                case SELECT -> "select " + typedOperand(instruction.operand(0)) + ", "
                        + typedOperand(instruction.operand(1)) + ", " + typedOperand(instruction.operand(2));
                case ALLOCA -> "alloca " + toLLVMString(((Instruction.Alloca) instruction).allocatedType());
                case LOAD -> "load " + toLLVMString(instruction.type()) + ", "
                        + typedOperand(instruction.operand(0))
                        + (instruction.type() == IRType.Vector.I32X4 ? ", align 4" : "");
                case STORE -> "store " + typedOperand(instruction.operand(0)) + ", "
                        + typedOperand(instruction.operand(1))
                        + (instruction.operand(0).type() == IRType.Vector.I32X4 ? ", align 4" : "");
                case GEP -> emitGep((Instruction.Gep) instruction);
                case CALL -> emitCall((Instruction.Call) instruction);
                case PHI -> emitPhi((PhiInst) instruction);
                case BR -> emitBranch((Instruction.Branch) instruction);
                case RET -> instruction.operandCount() == 0 ? "ret void"
                        : "ret " + typedOperand(instruction.operand(0));
            };
        }

        private String emitBinaryInt(Instruction instruction) {
            return instruction.opcode().name().toLowerCase(Locale.ROOT) + " "
                    + typedOperand(instruction.operand(0)) + ", " + operand(instruction.operand(1));
        }

        private String emitComparison(Instruction.Compare instruction) {
            return "icmp " + instruction.predicate().name().toLowerCase(Locale.ROOT) + " "
                    + typedOperand(instruction.operand(0)) + ", " + operand(instruction.operand(1));
        }

        private String emitGep(Instruction.Gep instruction) {
            return "getelementptr " + toLLVMString(instruction.sourceType()) + ", "
                    + typedOperands(instruction);
        }

        private String emitCall(Instruction.Call instruction) {
            return "call " + toLLVMString(instruction.type()) + " @" + instruction.callee().name()
                    + "(" + typedOperands(instruction) + ")";
        }

        private String typedOperands(Instruction instruction) {
            StringJoiner operands = new StringJoiner(", ");
            for (int i = 0; i < instruction.operandCount(); i++) {
                operands.add(typedOperand(instruction.operand(i)));
            }
            return operands.toString();
        }

        private String emitPhi(PhiInst phi) {
            StringJoiner incoming = new StringJoiner(", ");
            for (int i = 0; i < phi.operandCount(); i++) {
                incoming.add("[ " + operand(phi.operand(i)) + ", " + blockOperand(phi.incomingBlock(i)) + " ]");
            }
            return "phi " + toLLVMString(phi.type()) + " " + incoming;
        }

        private String emitBranch(Instruction.Branch instruction) {
            List<BasicBlock> targets = instruction.targets();
            if (instruction.operandCount() == 0) return "br label " + blockOperand(targets.get(0));
            return "br " + typedOperand(instruction.operand(0)) + ", label "
                    + blockOperand(targets.get(0)) + ", label " + blockOperand(targets.get(1));
        }

        private String typedOperand(Value value) {
            return toLLVMString(value.type()) + " " + operand(value);
        }

        private String operand(Value value) {
            if (value instanceof VectorConstant vector) {
                StringJoiner lanes = new StringJoiner(", ", "<", ">");
                for (int i = 0; i < 4; i++) lanes.add("i32 " + vector.lane(i));
                return lanes.toString();
            }
            if (value instanceof ConstantInt constant) return Integer.toString(constant.value());
            if (value instanceof WideConstantInt constant) return Long.toString(constant.value());
            if (value instanceof ZeroInitializer) return "zeroinitializer";
            if (value instanceof GlobalVariable global) return "@" + global.name();
            String name = valueNames.get(value);
            if (name == null) throw new IllegalStateException("operand has no name in this function");
            return name;
        }

        private String blockOperand(BasicBlock block) {
            String name = blockNames.get(block);
            if (name == null) throw new IllegalStateException("block has no name in this function");
            return "%" + name;
        }
    }
}
