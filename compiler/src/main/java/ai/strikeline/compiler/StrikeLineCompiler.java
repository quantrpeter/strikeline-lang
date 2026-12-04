package ai.strikeline.compiler;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;

import ai.strikeline.compiler.codegen.JvmCodeGenerator;
import ai.strikeline.compiler.diag.DiagnosticCollector;
import ai.strikeline.compiler.parser.StrikeLineLexer;
import ai.strikeline.compiler.parser.StrikeLineParser;
import ai.strikeline.compiler.sema.AnalysisResult;
import ai.strikeline.compiler.sema.SemanticAnalyzer;
import ai.strikeline.compiler.sema.WarmupAnalyzer;

/** Compiler pipeline: parse → semantic analysis → warmup inference → JVM class generation. */
public final class StrikeLineCompiler {

    /** Compiles to a class named after the source file (see {@link JvmCodeGenerator#classNameFor}). */
    public CompilationResult compile(String source, String sourceName) {
        return compile(source, sourceName, JvmCodeGenerator.classNameFor(sourceName));
    }

    public CompilationResult compile(String source, String sourceName, String className) {
        DiagnosticCollector diags = new DiagnosticCollector(sourceName);

        StrikeLineLexer lexer = new StrikeLineLexer(CharStreams.fromString(source, sourceName));
        lexer.removeErrorListeners();
        lexer.addErrorListener(diags);
        StrikeLineParser parser = new StrikeLineParser(new CommonTokenStream(lexer));
        parser.removeErrorListeners();
        parser.addErrorListener(diags);
        StrikeLineParser.ProgramContext tree = parser.program();
        if (diags.hasErrors()) {
            return failed(sourceName, diags, className);
        }

        AnalysisResult analysis = new SemanticAnalyzer(diags).analyze(tree);
        if (diags.hasErrors()) {
            return failed(sourceName, diags, className);
        }

        WarmupAnalyzer.Result warmup = new WarmupAnalyzer(analysis, diags).analyze();
        // if (analysis.unit != null) {
        //     diags.info(analysis.unit, "I0001", warmupMessage(warmup));
        // }

        byte[] classFile = JvmCodeGenerator.generate(analysis, warmup, sourceName, className);
        return new CompilationResult(sourceName, diags.diagnostics(), className, classFile, analysis.unit == null,
                warmup);
    }

    private static CompilationResult failed(String sourceName, DiagnosticCollector diags, String className) {
        return new CompilationResult(sourceName, diags.diagnostics(), className, null, false, null);
    }

    private static String warmupMessage(WarmupAnalyzer.Result warmup) {
        if (warmup.warmupBars() == WarmupAnalyzer.UNKNOWN) {
            return "Warmup could not be inferred (dynamic indicator periods or series offsets)";
        }
        String message = "Inferred warmup: " + warmup.warmupBars() + " bars";
        if (warmup.maxWarmupBars() == WarmupAnalyzer.UNKNOWN) {
            return message + " (optimizer range bound unknown)";
        }
        if (warmup.maxWarmupBars() != warmup.warmupBars()) {
            return message + " (up to " + warmup.maxWarmupBars() + " bars across optimizer input ranges)";
        }
        return message;
    }
}
