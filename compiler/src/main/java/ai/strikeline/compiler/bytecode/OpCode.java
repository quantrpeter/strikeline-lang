package ai.strikeline.compiler.bytecode;

import java.util.HashMap;
import java.util.Map;

/**
 * StrikeLine stack-VM instruction set. Each instruction is one opcode byte, followed by a big-endian
 * {@code int32} operand when {@link #hasOperand()}. Jump operands are instruction indexes within the chunk.
 */
public enum OpCode {
    NOP(0x00, false),

    PUSH_CONST(0x01, true),          // push constants[k]
    PUSH_NULL(0x02, false),
    PUSH_TRUE(0x03, false),
    PUSH_FALSE(0x04, false),

    LOAD_LOCAL(0x10, true),
    STORE_LOCAL(0x11, true),
    LOAD_CONST(0x12, true),          // declared `const` slot
    LOAD_INPUT(0x13, true),
    LOAD_SERIES(0x14, true),         // series handle; derefs to current value in arithmetic
    LOAD_STATE(0x15, true),
    STORE_STATE(0x16, true),
    LOAD_GLOBAL(0x17, true),         // built-in / imported / extern name: constants[k]
    LOAD_FUNC(0x18, true),           // function chunk index

    GET_MEMBER(0x20, true),          // name: constants[k]
    GET_MEMBER_SAFE(0x21, true),     // ?. → null when receiver is null
    SET_MEMBER(0x22, true),          // [obj, value] → []
    INDEX(0x23, false),              // [target, offset] → value (series offsets are causal: >= 0)
    SET_INDEX(0x24, false),          // [target, index, value] → []

    CALL(0x30, true),                // [callee, args...] → result; operand = argc
    CALL_KW(0x31, true),             // operand = NAMES constant ("" for positional args)

    NEW_ARRAY(0x38, true),           // operand = element count
    NEW_OBJECT(0x39, true),          // operand = NAMES constant (keys)
    NEW_STRUCT(0x3A, true),          // operand = STRUCT_SHAPE constant

    ADD(0x40, false),
    SUB(0x41, false),
    MUL(0x42, false),
    DIV(0x43, false),
    MOD(0x44, false),
    NEG(0x45, false),
    NOT(0x46, false),

    EQ(0x50, false),
    NE(0x51, false),
    LT(0x52, false),
    LE(0x53, false),
    GT(0x54, false),
    GE(0x55, false),

    JUMP(0x60, true),
    JUMP_IF_FALSE(0x61, true),           // pops condition
    JUMP_IF_FALSE_OR_POP(0x62, true),    // short-circuit `and`
    JUMP_IF_TRUE_OR_POP(0x63, true),     // short-circuit `or`
    JUMP_IF_NOT_NULL_OR_POP(0x64, true), // `??`

    ITER_INIT(0x68, false),          // [iterable] → [iterator]
    ITER_NEXT(0x69, true),           // [iterator] → [iterator, value], or jump when exhausted

    POP(0x70, false),
    DUP(0x71, false),
    DUP2(0x72, false),

    RETURN(0x78, false),
    RETURN_VALUE(0x79, false);

    private static final Map<Integer, OpCode> BY_CODE = new HashMap<>();

    static {
        for (OpCode op : values()) {
            BY_CODE.put(op.code, op);
        }
    }

    private final int code;
    private final boolean hasOperand;

    OpCode(int code, boolean hasOperand) {
        this.code = code;
        this.hasOperand = hasOperand;
    }

    public int code() {
        return code;
    }

    public boolean hasOperand() {
        return hasOperand;
    }

    public boolean isJump() {
        return this == JUMP || this == JUMP_IF_FALSE || this == JUMP_IF_FALSE_OR_POP || this == JUMP_IF_TRUE_OR_POP
                || this == JUMP_IF_NOT_NULL_OR_POP || this == ITER_NEXT;
    }

    public static OpCode fromCode(int code) {
        OpCode op = BY_CODE.get(code);
        if (op == null) {
            throw new IllegalArgumentException("Unknown opcode 0x%02X".formatted(code));
        }
        return op;
    }
}
