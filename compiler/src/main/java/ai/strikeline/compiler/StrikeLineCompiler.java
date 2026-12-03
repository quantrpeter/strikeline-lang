package ai.strikeline.compiler;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;

import ai.strikeline.compiler.bytecode.SlbcModule;
import ai.strikeline.compiler.codegen.CodeGenerator;
import ai.strikeline.compiler.diag.DiagnosticCollector;
import ai.strikeline.compiler.parser.StrikeLineLexer;
import ai.strikeline.compiler.parser.StrikeLineParser;
import ai.strikeline.compiler.sema.AnalysisResult;
import ai.strikeline.compiler.sema.SemanticAnalyzer;
import ai.strikeline.compiler.sema.WarmupAnalyzer;

/** Compiler pipeline: parse → semantic analysis → warmup inference → bytecode generation. */
public final class StrikeLineCompiler {

    public CompilationResult compile(String source, String sourceName) {
        DiagnosticCollector diags = new DiagnosticCollector(sourceName);

        StrikeLineLexer lexer = new StrikeLineLexer(CharStreams.fromString(source, sourceName));
        lexer.removeErrorListeners();
        lexer.addErrorListener(diags);
        StrikeLineParser parser = new StrikeLineParser(new CommonTokenStream(lexer));
        parser.removeErrorListeners();
        parser.addErrorListener(diags);
        StrikeLineParser.ProgramContext tree = parser.program();
        if (diags.hasErrors()) {
            return new CompilationResult(sourceName, diags.diagnostics(), null, null);
        }

        AnalysisResult analysis = new SemanticAnalyzer(diags).analyze(tree);
        if (diags.hasErrors()) {
            return new CompilationResult(sourceName, diags.diagnostics(), null, null);
        }

        WarmupAnalyzer.Result warmup = new WarmupAnalyzer(analysis, diags).analyze();
        if (analysis.unit != null) {
            diags.info(analysis.unit, "I0001", warmupMessage(warmup));
        }

        SlbcModule module = new CodeGenerator(analysis, warmup, sourceName).generate();
        return new CompilationResult(sourceName, diags.diagnostics(), module, warmup);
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
