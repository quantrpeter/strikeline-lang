package ai.strikeline.compiler.bytecode;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Serializes {@link SlbcModule} to the {@code .slbc} binary format (big-endian):
 * <pre>
 * "SLBC" u16 major u16 minor
 * str sourceName, u8 unitKind, str unitName, i32 warmupBars, i32 maxWarmupBars
 * constants, imports, structs, externs, headerParams, consts, inputs, series, states, risk, events, chunks
 * </pre>
 * Strings are {@code i32 length + UTF-8 bytes} ({@code -1} = null); lists are {@code i32 count + items}.
 */
public final class SlbcWriter {

    public static final byte[] MAGIC = {'S', 'L', 'B', 'C'};

    private final DataOutputStream out;

    private SlbcWriter(OutputStream out) {
        this.out = new DataOutputStream(out);
    }

    public static void write(SlbcModule module, OutputStream out) throws IOException {
        new SlbcWriter(out).writeModule(module);
    }

    private void writeModule(SlbcModule m) throws IOException {
        out.write(MAGIC);
        out.writeShort(m.majorVersion());
        out.writeShort(m.minorVersion());
        str(m.sourceName());
        out.writeByte(m.unitKind().ordinal());
        str(m.unitName());
        out.writeInt(m.warmupBars());
        out.writeInt(m.maxWarmupBars());

        out.writeInt(m.constants().size());
        for (Constant c : m.constants()) {
            constant(c);
        }
        out.writeInt(m.imports().size());
        for (SlbcModule.Import i : m.imports()) {
            str(i.path());
            strings(i.names());
        }
        out.writeInt(m.structs().size());
        for (SlbcModule.Struct s : m.structs()) {
            str(s.name());
            out.writeBoolean(s.exported());
            fields(s.fields());
        }
        out.writeInt(m.externs().size());
        for (SlbcModule.Extern e : m.externs()) {
            str(e.abi());
            str(e.module());
            str(e.name());
            fields(e.params());
            str(e.returnType());
            strings(e.attributes());
        }
        namedChunks(m.headerParams());
        slots(m.consts());
        out.writeInt(m.inputs().size());
        for (SlbcModule.Input in : m.inputs()) {
            str(in.name());
            str(in.type());
            out.writeInt(in.defaultChunk());
            out.writeInt(in.metaChunks().size());
            for (Map.Entry<String, Integer> meta : in.metaChunks().entrySet()) {
                str(meta.getKey());
                out.writeInt(meta.getValue());
            }
        }
        out.writeInt(m.series().size());
        for (SlbcModule.Series s : m.series()) {
            str(s.name());
            str(s.type());
            out.writeInt(s.chunk());
            out.writeInt(s.lookbackBars());
        }
        slots(m.states());
        namedChunks(m.risk());
        out.writeInt(m.events().size());
        for (SlbcModule.Event e : m.events()) {
            str(e.name());
            out.writeInt(e.chunk());
            out.writeInt(e.argChunk());
        }
        out.writeInt(m.chunks().size());
        for (Chunk c : m.chunks()) {
            out.writeByte(c.kind().ordinal());
            str(c.name());
            fields(c.params());
            out.writeInt(c.maxLocals());
            out.writeInt(c.code().size());
            for (Chunk.Instruction ins : c.code()) {
                out.writeByte(ins.op().code());
                if (ins.op().hasOperand()) {
                    out.writeInt(ins.operand());
                }
            }
        }
        out.flush();
    }

    private void constant(Constant c) throws IOException {
        out.writeByte(c.tag().code());
        switch (c.tag()) {
            case INT, DURATION -> out.writeLong((Long) c.value());
            case FLOAT -> out.writeDouble((Double) c.value());
            case DECIMAL, STRING, SYMBOL, TIMESTAMP, NAME -> str((String) c.value());
            case NAMES, STRUCT_SHAPE -> strings(c.names());
        }
    }

    private void namedChunks(List<SlbcModule.NamedChunk> list) throws IOException {
        out.writeInt(list.size());
        for (SlbcModule.NamedChunk n : list) {
            str(n.name());
            out.writeInt(n.chunk());
        }
    }

    private void slots(List<SlbcModule.Slot> list) throws IOException {
        out.writeInt(list.size());
        for (SlbcModule.Slot s : list) {
            str(s.name());
            str(s.type());
            out.writeInt(s.chunk());
        }
    }

    private void fields(List<SlbcModule.Field> list) throws IOException {
        out.writeInt(list.size());
        for (SlbcModule.Field f : list) {
            str(f.name());
            str(f.type());
        }
    }

    private void strings(List<String> list) throws IOException {
        out.writeInt(list.size());
        for (String s : list) {
            str(s);
        }
    }

    private void str(String s) throws IOException {
        if (s == null) {
            out.writeInt(-1);
            return;
        }
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }
}
