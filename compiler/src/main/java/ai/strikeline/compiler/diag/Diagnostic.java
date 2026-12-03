package ai.strikeline.compiler.diag;

/**
 * A single compiler message with a stable code (e.g. {@code E0401}) and a 1-based source position.
 */
public record Diagnostic(Severity severity, String code, String message, String sourceName, int line, int column) {

    public enum Severity {
        ERROR("error"),
        WARNING("warning"),
        INFO("info");

        private final String label;

        Severity(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** Formats as {@code file:line:col: error[E0401]: message}. */
    public String format() {
        return "%s:%d:%d: %s[%s]: %s".formatted(sourceName, line, column, severity.label(), code, message);
    }

    /** Formats with the offending source line and a caret underneath. */
    public String format(String[] sourceLines) {
        StringBuilder out = new StringBuilder(format());
        if (line >= 1 && line <= sourceLines.length) {
            String text = sourceLines[line - 1].stripTrailing();
            out.append(System.lineSeparator()).append("    ").append(text);
            out.append(System.lineSeparator()).append("    ").append(" ".repeat(Math.max(0, column - 1))).append('^');
        }
        return out.toString();
    }

    @Override
    public String toString() {
        return format();
    }
}
