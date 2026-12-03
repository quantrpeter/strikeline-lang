package ai.strikeline.compiler;

import java.util.List;

import ai.strikeline.compiler.bytecode.SlbcModule;
import ai.strikeline.compiler.diag.Diagnostic;
import ai.strikeline.compiler.sema.WarmupAnalyzer;

/**
 * @param module  compiled bytecode, or {@code null} when compilation failed
 * @param warmup  inferred warmup, or {@code null} when analysis did not complete
 */
public record CompilationResult(String sourceName, List<Diagnostic> diagnostics, SlbcModule module,
                                WarmupAnalyzer.Result warmup) {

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
