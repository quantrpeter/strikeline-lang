package ai.strikeline.compiler.bytecode;

import java.util.List;

/**
 * Constant pool entry. Value types by tag: INT/DURATION → {@link Long} (duration in nanoseconds),
 * FLOAT → {@link Double}, DECIMAL/STRING/SYMBOL/TIMESTAMP/NAME → {@link String},
 * NAMES → {@code List<String>}, STRUCT_SHAPE → {@code List<String>} (struct name followed by field names).
 */
public record Constant(Tag tag, Object value) {

    public enum Tag {
        INT(1), FLOAT(2), DECIMAL(3), STRING(4), SYMBOL(5), DURATION(6), TIMESTAMP(7), NAME(8), NAMES(9),
        STRUCT_SHAPE(10);

        private final int code;

        Tag(int code) {
            this.code = code;
        }

        public int code() {
            return code;
        }

        public static Tag fromCode(int code) {
            for (Tag t : values()) {
                if (t.code == code) {
                    return t;
                }
            }
            throw new IllegalArgumentException("Unknown constant tag " + code);
        }
    }

    @SuppressWarnings("unchecked")
    public List<String> names() {
        return (List<String>) value;
    }
}
