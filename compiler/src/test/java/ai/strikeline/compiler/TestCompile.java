package ai.strikeline.compiler;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.TerminalNode;
import org.junit.jupiter.api.Test;

import ai.strikeline.compiler.diag.DiagnosticCollector;
import ai.strikeline.compiler.parser.StrikeLineLexer;
import ai.strikeline.compiler.parser.StrikeLineParser;
import ai.strikeline.compiler.sema.AnalysisResult;
import ai.strikeline.compiler.sema.SemanticAnalyzer;
import ai.strikeline.compiler.sema.Symbol;
import ai.strikeline.compiler.sema.WarmupAnalyzer;

class TestCompile {

    @Test
    void compile() throws IOException {
        DiagnosticCollector diags = new DiagnosticCollector("xx");
        File file = new File("examples/GridTrader.sl");
        String source = Files.readString(Path.of(file.getPath()), StandardCharsets.UTF_8);
        StrikeLineLexer lexer = new StrikeLineLexer(CharStreams.fromString(source, file.getName()));
        lexer.removeErrorListeners();
        lexer.addErrorListener(diags);
        StrikeLineParser parser = new StrikeLineParser(new CommonTokenStream(lexer));
        parser.removeErrorListeners();
        parser.addErrorListener(diags);
        StrikeLineParser.ProgramContext tree = parser.program();
        AnalysisResult analysis = new SemanticAnalyzer(diags).analyze(tree);
        System.out.println(dumpAnalysis(analysis, tree));

        System.out.println("-".repeat(100));
        WarmupAnalyzer.Result warmup = new WarmupAnalyzer(analysis, diags).analyze();
        System.out.println(dumpWarmup(warmup));
    }

    private static String dumpWarmup(WarmupAnalyzer.Result warmup) {
        StringBuilder sb = new StringBuilder();
        sb.append("WarmupAnalyzer.Result\n");
        appendLeaf(sb, "├── ", "warmupBars: " + formatWarmupBars(warmup.warmupBars()));
        appendLeaf(sb, "├── ", "maxWarmupBars: " + formatWarmupBars(warmup.maxWarmupBars()));
        Map<String, Integer> seriesBars = warmup.seriesBars();
        sb.append("└── seriesBars (").append(seriesBars.size()).append(")\n");
        int i = 0;
        for (Map.Entry<String, Integer> entry : seriesBars.entrySet()) {
            boolean isLast = ++i == seriesBars.size();
            sb.append("    ").append(isLast ? "└── " : "├── ")
                    .append(entry.getKey()).append(": ")
                    .append(formatWarmupBars(entry.getValue())).append('\n');
        }
        return sb.toString();
    }

    private static String formatWarmupBars(int bars) {
        return bars == WarmupAnalyzer.UNKNOWN ? "UNKNOWN (-1)" : bars + " bars";
    }

    private static String dumpAnalysis(AnalysisResult analysis, ParseTree tree) {
        StringBuilder sb = new StringBuilder();
        sb.append("AnalysisResult\n");

        List<Runnable> sections = new ArrayList<>();
        sections.add(() -> appendLeaf(sb, "├── ", "unit: " + (analysis.unit != null ? analysis.unit.name.getText() : "null")));
        sections.add(() -> appendLeaf(sb, "├── ", "library: " + (analysis.library != null ? analysis.library.STRING_LIT().getText() : "null")));
        sections.add(() -> appendLeaf(sb, "├── ", "maxBarsBackDeclared: " + analysis.maxBarsBackDeclared));
        sections.add(() -> appendSymbolList(sb, "", false, "consts", analysis.consts));
        sections.add(() -> appendSymbolList(sb, "", false, "inputs", analysis.inputs));
        sections.add(() -> appendSymbolList(sb, "", false, "series", analysis.series));
        sections.add(() -> appendSymbolList(sb, "", false, "states", analysis.states));
        sections.add(() -> appendContextList(sb, "", false, "imports", analysis.imports));
        sections.add(() -> appendContextList(sb, "", false, "structs", analysis.structs));
        sections.add(() -> appendContextList(sb, "", false, "externBlocks", analysis.externBlocks));
        sections.add(() -> appendContextList(sb, "", false, "functions", analysis.functions));
        sections.add(() -> {
            sb.append("└── parseTree\n");
            appendParseTree(sb, "    ", true, tree, analysis);
        });

        for (Runnable section : sections) {
            section.run();
        }
        return sb.toString();
    }

    private static void appendLeaf(StringBuilder sb, String branch, String text) {
        sb.append(branch).append(text).append('\n');
    }

    private static void appendSymbolList(StringBuilder sb, String indent, boolean last, String label, List<Symbol> symbols) {
        sb.append(indent).append(last ? "└── " : "├── ").append(label)
                .append(" (").append(symbols.size()).append(")\n");
        String childIndent = indent + (last ? "    " : "│   ");
        for (int i = 0; i < symbols.size(); i++) {
            boolean isLast = i == symbols.size() - 1;
            sb.append(childIndent).append(isLast ? "└── " : "├── ")
                    .append(formatSymbol(symbols.get(i))).append('\n');
        }
    }

    private static void appendContextList(StringBuilder sb, String indent, boolean last, String label,
            List<? extends ParserRuleContext> contexts) {
        sb.append(indent).append(last ? "└── " : "├── ").append(label)
                .append(" (").append(contexts.size()).append(")\n");
        String childIndent = indent + (last ? "    " : "│   ");
        for (int i = 0; i < contexts.size(); i++) {
            boolean isLast = i == contexts.size() - 1;
            ParserRuleContext ctx = contexts.get(i);
            sb.append(childIndent).append(isLast ? "└── " : "├── ")
                    .append(StrikeLineParser.ruleNames[ctx.getRuleIndex()])
                    .append(" @ line ").append(ctx.getStart().getLine()).append('\n');
        }
    }

    private static void appendParseTree(StringBuilder sb, String indent, boolean last, ParseTree node,
            AnalysisResult analysis) {
        sb.append(indent).append(last ? "└── " : "├── ");
        if (node instanceof TerminalNode term) {
            String text = term.getText().replace("\n", "\\n").replace("\r", "\\r");
            sb.append("'").append(text).append("'");
        } else if (node instanceof ParserRuleContext ctx) {
            sb.append(StrikeLineParser.ruleNames[ctx.getRuleIndex()]);
        } else {
            sb.append(node.getClass().getSimpleName());
        }

        Symbol decl = analysis.declarations.get(node);
        if (decl != null) {
            sb.append("  [decl: ").append(formatSymbol(decl)).append(']');
        }
        Symbol ref = analysis.references.get(node);
        if (ref != null) {
            sb.append("  [ref: ").append(formatSymbol(ref)).append(']');
        }
        Integer frameSize = analysis.frameSizes.get(node);
        if (frameSize != null) {
            sb.append("  [frameSize: ").append(frameSize).append(']');
        }
        sb.append('\n');

        String childIndent = indent + (last ? "    " : "│   ");
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            appendParseTree(sb, childIndent, i == count - 1, node.getChild(i), analysis);
        }
    }

    private static String formatSymbol(Symbol sym) {
        StringBuilder sb = new StringBuilder();
        sb.append(sym.kind()).append(' ').append(sym.name());
        if (sym.type() != null) {
            sb.append(": ").append(sym.type());
        }
        if (sym.index() >= 0) {
            sb.append(" (slot ").append(sym.index()).append(')');
        }
        if (sym.category() != null) {
            sb.append(" [").append(sym.category()).append(']');
        }
        return sb.toString();
    }

}
