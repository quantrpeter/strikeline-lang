package ai.strikeline.compiler;

import static ai.strikeline.compiler.TestSupport.compile;
import static ai.strikeline.compiler.bytecode.OpCode.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import ai.strikeline.compiler.bytecode.Chunk;
import ai.strikeline.compiler.bytecode.Constant;
import ai.strikeline.compiler.bytecode.OpCode;
import ai.strikeline.compiler.bytecode.SlbcModule;

class CodeGeneratorTest {

    @Test
    void shortCircuitsAndUpdatesStateWithCompoundAssignment() {
        Chunk onBar = event(compile("""
                strategy "T" {
                    state int n = 0;
                    onBar() { if (close > 1 and n < 3) { n += 1; } }
                }"""), "onBar");

        assertEquals(List.of(LOAD_GLOBAL, PUSH_CONST, GT, JUMP_IF_FALSE_OR_POP, LOAD_STATE, PUSH_CONST, LT,
                JUMP_IF_FALSE, LOAD_STATE, PUSH_CONST, ADD, STORE_STATE, RETURN), ops(onBar));
        assertEquals(7, onBar.code().get(3).operand());
        assertEquals(12, onBar.code().get(7).operand());
    }

    @Test
    void forInLoopBreakJumpsToIteratorCleanup() {
        Chunk onBar = event(compile("""
                strategy "T" {
                    onBar() { for (x in [1, 2]) { if (x > 1) { break; } } }
                }"""), "onBar");

        assertEquals(List.of(PUSH_CONST, PUSH_CONST, NEW_ARRAY, ITER_INIT, ITER_NEXT, STORE_LOCAL, LOAD_LOCAL,
                PUSH_CONST, GT, JUMP_IF_FALSE, JUMP, JUMP, POP, RETURN), ops(onBar));
        assertEquals(12, onBar.code().get(4).operand());
        assertEquals(12, onBar.code().get(10).operand());
        assertEquals(4, onBar.code().get(11).operand());
        assertEquals(1, onBar.maxLocals());
    }

    @Test
    void encodesNamedArgumentsObjectAndStructLiterals() {
        SlbcModule module = compile("""
                struct Sig { double v; }
                strategy "T" {
                    onBar() {
                        submitOrder({ symbol: @QQQ, qty: 5 }, tag: "x");
                        Sig s = Sig { v: 1.0 };
                    }
                }""").module();
        Chunk onBar = event(module, "onBar");

        assertEquals(List.of(LOAD_GLOBAL, PUSH_CONST, PUSH_CONST, NEW_OBJECT, PUSH_CONST, CALL_KW, POP,
                PUSH_CONST, NEW_STRUCT, STORE_LOCAL, RETURN), ops(onBar));
        assertEquals(new Constant(Constant.Tag.NAMES, List.of("symbol", "qty")), constant(module, onBar, 3));
        assertEquals(new Constant(Constant.Tag.NAMES, List.of("", "tag")), constant(module, onBar, 5));
        assertEquals(new Constant(Constant.Tag.STRUCT_SHAPE, List.of("Sig", "v")), constant(module, onBar, 8));
        assertEquals(new Constant(Constant.Tag.SYMBOL, "QQQ"), constant(module, onBar, 1));
    }

    @Test
    void encodesDomainLiterals() {
        SlbcModule module = compile("""
                strategy "T" (timeframe = 5m, capital = 50_000d, start = 2026-12-03T14:30:00Z) { }""").module();

        assertEquals(List.of("timeframe", "capital", "start"),
                module.headerParams().stream().map(SlbcModule.NamedChunk::name).toList());
        assertEquals(List.of(new Constant(Constant.Tag.DURATION, 300_000_000_000L),
                new Constant(Constant.Tag.DECIMAL, "50000"),
                new Constant(Constant.Tag.TIMESTAMP, "2026-12-03T14:30:00Z")), module.constants());
    }

    private static Chunk event(CompilationResult result, String name) {
        return event(result.module(), name);
    }

    private static Chunk event(SlbcModule module, String name) {
        SlbcModule.Event event = module.events().stream().filter(e -> e.name().equals(name)).findFirst().orElseThrow();
        return module.chunks().get(event.chunk());
    }

    private static Constant constant(SlbcModule module, Chunk chunk, int pc) {
        return module.constants().get(chunk.code().get(pc).operand());
    }

    private static List<OpCode> ops(Chunk chunk) {
        return chunk.code().stream().map(Chunk.Instruction::op).toList();
    }
}
