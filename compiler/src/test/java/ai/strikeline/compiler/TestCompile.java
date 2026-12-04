package ai.strikeline.compiler;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.junit.jupiter.api.Test;

import ai.strikeline.compiler.diag.DiagnosticCollector;
import ai.strikeline.compiler.parser.StrikeLineLexer;
import ai.strikeline.compiler.parser.StrikeLineParser;
import ai.strikeline.compiler.parser.StrikeLineParser.TopLevelDeclContext;

class TestCompile {

    @Test
    void compile() throws IOException {
        DiagnosticCollector diags = new DiagnosticCollector("xx");
        String source = Files.readString(Path.of("examples/PrintOneToTen.sl"), StandardCharsets.UTF_8);
        StrikeLineLexer lexer = new StrikeLineLexer(CharStreams.fromString(source, "PrintOneToTen"));
        lexer.removeErrorListeners();
        lexer.addErrorListener(diags);
        StrikeLineParser parser = new StrikeLineParser(new CommonTokenStream(lexer));
        parser.removeErrorListeners();
        parser.addErrorListener(diags);
        StrikeLineParser.ProgramContext tree = parser.program();
        for (TopLevelDeclContext decl : tree.topLevelDecl()) {
            System.out.println(decl.unitDecl().name.getText());
        }
        // AnalysisResult analysis = new SemanticAnalyzer(diags).analyze(tree);

    }

}
