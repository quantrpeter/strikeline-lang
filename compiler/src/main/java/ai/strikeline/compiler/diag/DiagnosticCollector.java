package ai.strikeline.compiler.diag;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.antlr.v4.runtime.BaseErrorListener;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.RecognitionException;
import org.antlr.v4.runtime.Recognizer;
import org.antlr.v4.runtime.Token;

import ai.strikeline.compiler.diag.Diagnostic.Severity;

/**
 * Collects diagnostics from every compiler phase; also acts as the ANTLR lexer/parser error listener.
 */
public final class DiagnosticCollector extends BaseErrorListener {

    private final String sourceName;
    private final List<Diagnostic> diagnostics = new ArrayList<>();

    public DiagnosticCollector(String sourceName) {
        this.sourceName = sourceName;
    }

    @Override
    public void syntaxError(Recognizer<?, ?> recognizer, Object offendingSymbol, int line, int charPositionInLine,
                            String msg, RecognitionException e) {
        add(Severity.ERROR, "E0001", "Syntax error: " + msg, line, charPositionInLine + 1);
    }

    public void error(ParserRuleContext at, String code, String message) {
        add(Severity.ERROR, code, message, at.getStart());
    }

    public void error(Token at, String code, String message) {
        add(Severity.ERROR, code, message, at);
    }

    public void warning(ParserRuleContext at, String code, String message) {
        add(Severity.WARNING, code, message, at.getStart());
    }

    public void info(ParserRuleContext at, String code, String message) {
        add(Severity.INFO, code, message, at.getStart());
    }

    public void add(Severity severity, String code, String message, int line, int column) {
        diagnostics.add(new Diagnostic(severity, code, message, sourceName, line, column));
    }

    private void add(Severity severity, String code, String message, Token at) {
        add(severity, code, message, at.getLine(), at.getCharPositionInLine() + 1);
    }

    public boolean hasErrors() {
        return diagnostics.stream().anyMatch(d -> d.severity() == Severity.ERROR);
    }

    public List<Diagnostic> diagnostics() {
        return Collections.unmodifiableList(diagnostics);
    }
}
