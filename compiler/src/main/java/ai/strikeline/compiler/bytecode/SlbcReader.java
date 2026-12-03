package ai.strikeline.compiler.bytecode;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Reads the {@code .slbc} format produced by {@link SlbcWriter}. */
public final class SlbcReader {

    @FunctionalInterface
    private interface Item<T> {
        T read() throws IOException;
    }

    private final DataInputStream in;

    private SlbcReader(InputStream in) {
        this.in = new DataInputStream(in);
    }

    public static SlbcModule read(InputStream in) throws IOException {
        return new SlbcReader(in).readModule();
    }

    private SlbcModule readModule() throws IOException {
        byte[] magic = in.readNBytes(4);
        if (!Arrays.equals(magic, SlbcWriter.MAGIC)) {
            throw new IOException("Not a StrikeLine bytecode file (bad magic)");
        }
        int major = in.readUnsignedShort();
        int minor = in.readUnsignedShort();
        if (major != SlbcModule.MAJOR_VERSION) {
            throw new IOException("Unsupported .slbc version %d.%d".formatted(major, minor));
        }
        String sourceName = str();
        SlbcModule.UnitKind unitKind = SlbcModule.UnitKind.values()[in.readUnsignedByte()];
        String unitName = str();
        int warmup = in.readInt();
        int maxWarmup = in.readInt();

        List<Constant> constants = list(this::constant);
        List<SlbcModule.Import> imports = list(() -> new SlbcModule.Import(str(), strings()));
        List<SlbcModule.Struct> structs = list(() -> new SlbcModule.Struct(str(), in.readBoolean(), fields()));
        List<SlbcModule.Extern> externs = list(() -> new SlbcModule.Extern(str(), str(), str(), fields(), str(), strings()));
        List<SlbcModule.NamedChunk> headerParams = namedChunks();
        List<SlbcModule.Slot> consts = slots();
        List<SlbcModule.Input> inputs = list(() -> {
            String name = str();
            String type = str();
            int defaultChunk = in.readInt();
            int metaCount = in.readInt();
            Map<String, Integer> meta = new LinkedHashMap<>();
            for (int i = 0; i < metaCount; i++) {
                meta.put(str(), in.readInt());
            }
            return new SlbcModule.Input(name, type, defaultChunk, meta);
        });
        List<SlbcModule.Series> series = list(() -> new SlbcModule.Series(str(), str(), in.readInt(), in.readInt()));
        List<SlbcModule.Slot> states = slots();
        List<SlbcModule.NamedChunk> risk = namedChunks();
        List<SlbcModule.Event> events = list(() -> new SlbcModule.Event(str(), in.readInt(), in.readInt()));
        List<Chunk> chunks = list(this::chunk);

        return new SlbcModule(major, minor, sourceName, unitKind, unitName, warmup, maxWarmup, constants, imports,
                structs, externs, headerParams, consts, inputs, series, states, risk, events, chunks);
    }

    private Chunk chunk() throws IOException {
        Chunk.Kind kind = Chunk.Kind.values()[in.readUnsignedByte()];
        String name = str();
        List<SlbcModule.Field> params = fields();
        int maxLocals = in.readInt();
        int count = in.readInt();
        List<Chunk.Instruction> code = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            OpCode op = OpCode.fromCode(in.readUnsignedByte());
            code.add(new Chunk.Instruction(op, op.hasOperand() ? in.readInt() : 0));
        }
        return new Chunk(kind, name, params, maxLocals, code);
    }

    private Constant constant() throws IOException {
        Constant.Tag tag = Constant.Tag.fromCode(in.readUnsignedByte());
        Object value = switch (tag) {
            case INT, DURATION -> in.readLong();
            case FLOAT -> in.readDouble();
            case DECIMAL, STRING, SYMBOL, TIMESTAMP, NAME -> str();
            case NAMES, STRUCT_SHAPE -> strings();
        };
        return new Constant(tag, value);
    }

    private List<SlbcModule.NamedChunk> namedChunks() throws IOException {
        return list(() -> new SlbcModule.NamedChunk(str(), in.readInt()));
    }

    private List<SlbcModule.Slot> slots() throws IOException {
        return list(() -> new SlbcModule.Slot(str(), str(), in.readInt()));
    }

    private List<SlbcModule.Field> fields() throws IOException {
        return list(() -> new SlbcModule.Field(str(), str()));
    }

    private List<String> strings() throws IOException {
        return list(this::str);
    }

    private <T> List<T> list(Item<T> item) throws IOException {
        int count = in.readInt();
        List<T> items = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            items.add(item.read());
        }
        return items;
    }

    private String str() throws IOException {
        int length = in.readInt();
        if (length < 0) {
            return null;
        }
        return new String(in.readNBytes(length), StandardCharsets.UTF_8);
    }
}
