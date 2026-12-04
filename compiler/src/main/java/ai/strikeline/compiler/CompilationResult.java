package ai.strikeline.compiler;

import java.util.List;

import ai.strikeline.compiler.diag.Diagnostic;
import ai.strikeline.compiler.sema.WarmupAnalyzer;

/**
 * @param className JVM class name of the generated strategy
 * @param classFile generated JVM class file, or {@code null} when compilation failed
 * @param library   {@code true} when the source is a {@code library} (nothing to run)
 * @param warmup    inferred warmup, or {@code null} when analysis did not complete
 */
public record CompilationResult(String sourceName, List<Diagnostic> diagnostics, String className, byte[] classFile,
                                boolean library, WarmupAnalyzer.Result warmup) {

    public boolean hasErrors() {
        return diagnostics.stream().anyMatch(d -> d.severity() == Diagnostic.Severity.ERROR);
    }

    public List<Diagnostic> errors() {
        return diagnostics.stream().filter(d -> d.severity() == Diagnostic.Severity.ERROR).toList();
    }

    public List<Diagnostic> warnings() {
        return diagnostics.stream().filter(d -> d.severity() == Diagnostic.Severity.WARNING).toList();
    }
}
