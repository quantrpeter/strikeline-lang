package ai.strikeline.compiler.bytecode;

import java.util.List;
import java.util.Map;

/**
 * In-memory form of a {@code .slbc} file. Every executable expression is a {@link Chunk}; tables reference
 * chunks by index. Table order matches the operands of LOAD_CONST / LOAD_INPUT / LOAD_SERIES / LOAD_STATE.
 */
public record SlbcModule(
        int majorVersion,
        int minorVersion,
        String sourceName,
        UnitKind unitKind,
        String unitName,
        int warmupBars,
        int maxWarmupBars,
        List<Constant> constants,
        List<Import> imports,
        List<Struct> structs,
        List<Extern> externs,
        List<NamedChunk> headerParams,
        List<Slot> consts,
        List<Input> inputs,
        List<Series> series,
        List<Slot> states,
        List<NamedChunk> risk,
        List<Event> events,
        List<Chunk> chunks) {

    public static final int MAJOR_VERSION = 0;
    public static final int MINOR_VERSION = 1;

    public enum UnitKind { LIBRARY, STRATEGY, INDICATOR }

    public record Field(String name, String type) {
    }

    public record Import(String path, List<String> names) {
    }

    public record Struct(String name, boolean exported, List<Field> fields) {
    }

    public record Extern(String abi, String module, String name, List<Field> params, String returnType,
                         List<String> attributes) {
    }

    public record NamedChunk(String name, int chunk) {
    }

    public record Slot(String name, String type, int chunk) {
    }

    public record Input(String name, String type, int defaultChunk, Map<String, Integer> metaChunks) {
    }

    public record Series(String name, String type, int chunk, int lookbackBars) {
    }

    /** {@code argChunk} is the schedule expression for onSchedule, otherwise -1. */
    public record Event(String name, int chunk, int argChunk) {
    }
}
