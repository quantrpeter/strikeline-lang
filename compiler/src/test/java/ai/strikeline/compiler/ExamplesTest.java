package ai.strikeline.compiler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class ExamplesTest {

    static Stream<Path> examples() throws IOException {
        return Files.list(Path.of("examples")).filter(p -> p.toString().endsWith(".sl")).sorted();
    }

    @ParameterizedTest
    @MethodSource("examples")
    void exampleCompilesToVerifiedJvmClass(Path example) throws Exception {
        CompilationResult result = new StrikeLineCompiler().compile(Files.readString(example), example.toString());

        assertFalse(result.hasErrors(), () -> String.join("\n", result.errors().stream().map(Object::toString).toList()));
        assertEquals(0, result.warnings().size(), () -> result.warnings().toString());
        assertEquals(result.className(), JvmTestSupport.load(result).getName());
    }
}
