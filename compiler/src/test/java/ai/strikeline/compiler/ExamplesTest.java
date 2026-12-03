package ai.strikeline.compiler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import ai.strikeline.compiler.bytecode.Disassembler;
import ai.strikeline.compiler.bytecode.SlbcModule;
import ai.strikeline.compiler.bytecode.SlbcReader;
import ai.strikeline.compiler.bytecode.SlbcWriter;
import ai.strikeline.compiler.jvm.JvmCodeGenerator;

class ExamplesTest {

    static Stream<Path> examples() throws IOException {
        return Files.list(Path.of("examples")).filter(p -> p.toString().endsWith(".sl")).sorted();
    }

    @ParameterizedTest
    @MethodSource("examples")
    void exampleCompilesRoundTripsAndPassesJvmVerification(Path example) throws Exception {
        CompilationResult result = new StrikeLineCompiler().compile(Files.readString(example), example.toString());

        assertFalse(result.hasErrors(), () -> String.join("\n", result.errors().stream().map(Object::toString).toList()));
        assertEquals(0, result.warnings().size(), () -> result.warnings().toString());
        assertNotNull(result.module());

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        SlbcWriter.write(result.module(), bytes);
        SlbcModule reread = SlbcReader.read(new ByteArrayInputStream(bytes.toByteArray()));

        assertEquals(result.module(), reread);
        assertEquals(Disassembler.disassemble(result.module()), Disassembler.disassemble(reread));

        String className = JvmCodeGenerator.classNameFor(example);
        assertEquals(className, JvmTestSupport.load(result, className).getName());
    }
}
