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
        assertEquals(2, run("compile", "--target", "wasm", "x.sl"));
    }

    @Test
    void jvmTargetWritesJarThatRunsWithJava(@TempDir Path dir) throws Exception {
        Path jar = dir.resolve("print.jar");

        assertEquals(0, run("compile", "-q", "--target", "jvm", "examples/PrintOneToTen.sl", "-o", jar.toString()));

        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        Process process = new ProcessBuilder(java.toString(), "-jar", jar.toString()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
        assertEquals("1\n2\n3\n4\n5\n6\n7\n8\n9\n10\n", output.replace("\r\n", "\n"));
    }

    @Test
    void jvmTargetRejectsLibraries(@TempDir Path dir) {
        assertEquals(1, run("compile", "-q", "--target", "jvm", "examples/kalman_filter.sl", "-o",
                dir.resolve("k.jar").toString()));
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("is a library"));
    }
}
