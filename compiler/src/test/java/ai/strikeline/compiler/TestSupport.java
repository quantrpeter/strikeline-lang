package ai.strikeline.compiler;

import java.util.List;

import ai.strikeline.compiler.diag.Diagnostic;

final class TestSupport {

    private TestSupport() {
    }

    static CompilationResult compile(String source) {
        return new StrikeLineCompiler().compile(source, "test.sl");
    }

    /** Wraps statements in a minimal strategy with an onBar handler. */
    static CompilationResult compileOnBar(String members, String body) {
        return compile("strategy \"T\" {\n" + members + "\n onBar() {\n" + body + "\n }\n}\n");
    }

    static List<String> codes(CompilationResult result) {
        return result.diagnostics().stream()
                .filter(d -> d.severity() != Diagnostic.Severity.INFO)
                .map(Diagnostic::code)
                .toList();
    }
}
