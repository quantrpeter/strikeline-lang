package ai.strikeline.compiler.codegen;

import java.util.ArrayList;
import java.util.List;

import ai.strikeline.compiler.bytecode.Chunk;
import ai.strikeline.compiler.bytecode.OpCode;
import ai.strikeline.compiler.bytecode.SlbcModule;

/** Mutable chunk under construction, with jump patching. */
final class ChunkBuilder {

    private final Chunk.Kind kind;
    private final String name;
    private final List<SlbcModule.Field> params;
    private final List<Chunk.Instruction> code = new ArrayList<>();
    private int maxLocals;

    ChunkBuilder(Chunk.Kind kind, String name, List<SlbcModule.Field> params) {
        this.kind = kind;
        this.name = name;
        this.params = params;
    }

    int emit(OpCode op) {
        return emit(op, 0);
    }

    int emit(OpCode op, int operand) {
        code.add(new Chunk.Instruction(op, operand));
        return code.size() - 1;
    }

    /** Index of the next instruction to be emitted. */
    int here() {
        return code.size();
    }

    void patch(int instruction, int target) {
        code.set(instruction, new Chunk.Instruction(code.get(instruction).op(), target));
    }

    void maxLocals(int maxLocals) {
        this.maxLocals = maxLocals;
    }

    Chunk build() {
        return new Chunk(kind, name, params, maxLocals, List.copyOf(code));
    }
}
