package ai.strikeline.compiler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SlcTest {

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int run(String... args) {
        return new Slc(new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8)).run(args);
    }

    @Test
    void compileWritesSlbcThatDisassemblesFromDisk(@TempDir Path dir) throws IOException {
        Path source = dir.resolve("MA.sl");
        Files.copy(Path.of("examples/MA_Crossover.sl"), source);

        assertEquals(0, run("compile", "-q", source.toString()));
        Path slbc = dir.resolve("MA.slbc");
        assertTrue(Files.exists(slbc));

        out.reset();
        assertEquals(0, run("disasm", slbc.toString()));
        assertTrue(out.toString(StandardCharsets.UTF_8).contains("strategy \"MA Crossover\"  warmup=31 bars"));
    }

    @Test
    void checkReturnsOneAndPrintsCaretOnErrors(@TempDir Path dir) throws IOException {
        Path source = dir.resolve("bad.sl");
        Files.writeString(source, "strategy \"T\" {\n    onBar() { double x = close[-1]; }\n}\n");

        assertEquals(1, run("check", source.toString()));
        String errors = err.toString(StandardCharsets.UTF_8);
        assertTrue(errors.contains(":2:32: error[E0401]"), errors);
        assertTrue(errors.contains("^"), errors);
    }

    @Test
    void usageErrorsReturnTwo() {
        assertEquals(2, run());
        assertEquals(2, run("frobnicate", "x.sl"));
        assertEquals(2, run("compile"));
        assertEquals(2, run("check", "does-not-exist.sl"));
    }
}
