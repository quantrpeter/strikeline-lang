package ai.strikeline.compiler.bytecode;

import java.util.List;
import java.util.stream.Collectors;

import ai.strikeline.compiler.sema.Literals;

/** Human-readable listing of a {@link SlbcModule}. */
public final class Disassembler {

    private final SlbcModule m;
    private final StringBuilder out = new StringBuilder();

    private Disassembler(SlbcModule module) {
        this.m = module;
    }

    public static String disassemble(SlbcModule module) {
        return new Disassembler(module).render();
    }

    private String render() {
        line("; StrikeLine bytecode v%d.%d (source: %s)", m.majorVersion(), m.minorVersion(), m.sourceName());
        line("; %s \"%s\"  warmup=%s bars (max %s across input ranges)", m.unitKind().name().toLowerCase(),
                m.unitName(), bars(m.warmupBars()), bars(m.maxWarmupBars()));

        section(".constants", m.constants().size());
        for (int i = 0; i < m.constants().size(); i++) {
            Constant c = m.constants().get(i);
            line("  #%-4d %-12s %s", i, c.tag(), constantText(c));
        }
        section(".imports", m.imports().size());
        m.imports().forEach(i -> line("  %s :: {%s}", i.path(), String.join(", ", i.names())));
        section(".structs", m.structs().size());
        m.structs().forEach(s -> line("  %s%s { %s }", s.exported() ? "export " : "", s.name(), fields(s.fields())));
        section(".externs", m.externs().size());
        m.externs().forEach(e -> line("  extern \"%s\"%s fn %s(%s)%s  #[%s]", e.abi(),
                e.module() == null ? "" : " from \"" + e.module() + "\"", e.name(), fields(e.params()),
                e.returnType() == null ? "" : " -> " + e.returnType(), String.join(", ", e.attributes())));
        section(".header", m.headerParams().size());
        m.headerParams().forEach(h -> line("  %-24s = chunk %d", h.name(), h.chunk()));
        section(".consts", m.consts().size());
        for (int i = 0; i < m.consts().size(); i++) {
            SlbcModule.Slot s = m.consts().get(i);
            line("  [%d] %s %s = chunk %d", i, s.type(), s.name(), s.chunk());
        }
        section(".inputs", m.inputs().size());
        for (int i = 0; i < m.inputs().size(); i++) {
            SlbcModule.Input in = m.inputs().get(i);
            String meta = in.metaChunks().entrySet().stream()
                    .map(e -> e.getKey() + ": chunk " + e.getValue()).collect(Collectors.joining(", "));
            line("  [%d] %s %s = chunk %d%s", i, in.type(), in.name(), in.defaultChunk(),
                    meta.isEmpty() ? "" : "  [" + meta + "]");
        }
        section(".series", m.series().size());
        for (int i = 0; i < m.series().size(); i++) {
            SlbcModule.Series s = m.series().get(i);
            line("  [%d] %s%s = chunk %d  ; lookback %s bars", i, s.type() == null ? "" : s.type() + " ", s.name(),
                    s.chunk(), bars(s.lookbackBars()));
        }
        section(".states", m.states().size());
        for (int i = 0; i < m.states().size(); i++) {
            SlbcModule.Slot s = m.states().get(i);
            line("  [%d] %s %s = chunk %d", i, s.type(), s.name(), s.chunk());
        }
        section(".risk", m.risk().size());
        m.risk().forEach(r -> line("  %-24s = chunk %d", r.name(), r.chunk()));
        section(".events", m.events().size());
        m.events().forEach(e -> line("  %-20s chunk %d%s", e.name(), e.chunk(),
                e.argChunk() < 0 ? "" : "  (schedule: chunk " + e.argChunk() + ")"));

        for (int i = 0; i < m.chunks().size(); i++) {
            chunk(i, m.chunks().get(i));
        }
        return out.toString();
    }

    private void chunk(int index, Chunk c) {
        out.append(System.lineSeparator());
        line(".chunk %d %s %s(%s) locals=%d", index, c.kind(), c.name(), fields(c.params()), c.maxLocals());
        for (int pc = 0; pc < c.code().size(); pc++) {
            Chunk.Instruction ins = c.code().get(pc);
            if (!ins.op().hasOperand()) {
                line("  %04d  %s", pc, ins.op());
            } else {
                String comment = comment(ins);
                if (comment.isEmpty()) {
                    line("  %04d  %-24s %d", pc, ins.op(), ins.operand());
                } else {
                    line("  %04d  %-24s %-6d ; %s", pc, ins.op(), ins.operand(), comment);
                }
            }
        }
    }

    private String comment(Chunk.Instruction ins) {
        int k = ins.operand();
        return switch (ins.op()) {
            case PUSH_CONST, LOAD_GLOBAL, GET_MEMBER, GET_MEMBER_SAFE, SET_MEMBER, CALL_KW, NEW_OBJECT, NEW_STRUCT ->
                    k >= 0 && k < m.constants().size() ? constantText(m.constants().get(k)) : "?";
            case LOAD_CONST -> name(m.consts(), k, SlbcModule.Slot::name);
            case LOAD_INPUT -> name(m.inputs(), k, SlbcModule.Input::name);
            case LOAD_SERIES -> name(m.series(), k, SlbcModule.Series::name);
            case LOAD_STATE, STORE_STATE -> name(m.states(), k, SlbcModule.Slot::name);
            case LOAD_FUNC -> name(m.chunks(), k, Chunk::name);
            default -> ins.op().isJump() ? "-> " + String.format("%04d", k) : "";
        };
    }

    private static <T> String name(List<T> list, int index, java.util.function.Function<T, String> fn) {
        return index >= 0 && index < list.size() ? fn.apply(list.get(index)) : "?";
    }

    public static String constantText(Constant c) {
        return switch (c.tag()) {
            case INT -> c.value().toString();
            case FLOAT -> c.value().toString();
            case DECIMAL -> c.value() + "d";
            case STRING -> "\"" + ((String) c.value()).replace("\"", "\\\"") + "\"";
            case SYMBOL -> "@" + c.value();
            case DURATION -> Literals.formatDuration((Long) c.value());
            case TIMESTAMP, NAME -> c.value().toString();
            case NAMES -> "(" + c.names().stream().map(n -> n.isEmpty() ? "_" : n).collect(Collectors.joining(", ")) + ")";
            case STRUCT_SHAPE -> c.names().getFirst() + "{" + String.join(", ", c.names().subList(1, c.names().size())) + "}";
        };
    }

    private static String fields(List<SlbcModule.Field> fields) {
        return fields.stream().map(f -> f.type() + " " + f.name()).collect(Collectors.joining(", "));
    }

    private static String bars(int bars) {
        return bars < 0 ? "unknown" : Integer.toString(bars);
    }

    private void section(String name, int count) {
        if (count > 0) {
            out.append(System.lineSeparator());
            line("%s", name);
        }
    }

    private void line(String format, Object... args) {
        out.append(String.format(format, args)).append(System.lineSeparator());
    }
}
