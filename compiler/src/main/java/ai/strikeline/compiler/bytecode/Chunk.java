package ai.strikeline.compiler.bytecode;

import java.util.List;

/** A compiled code block: expression initializer, function body or event handler. */
public record Chunk(Kind kind, String name, List<SlbcModule.Field> params, int maxLocals, List<Instruction> code) {

    public enum Kind {
        HEADER_PARAM, CONST_INIT, INPUT_DEFAULT, INPUT_META, SERIES, STATE_INIT, RISK, FUNCTION, EVENT, EVENT_ARG
    }

    public record Instruction(OpCode op, int operand) {
        public Instruction(OpCode op) {
            this(op, 0);
        }
    }
}
