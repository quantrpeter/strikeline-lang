package ai.strikeline.compiler;

import static ai.strikeline.compiler.TestSupport.codes;
import static ai.strikeline.compiler.TestSupport.compile;
import static ai.strikeline.compiler.TestSupport.compileOnBar;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class SemanticAnalyzerTest {

    @Test
    void rejectsNegativeSeriesOffsetIncludingFoldedConstants() {
        CompilationResult result = compileOnBar("input int k = 2; var ma = SMA(close, 10);",
                "if (close[-1] > ma[-k]) { buy(qty: 1); }");

        assertEquals(List.of("E0401", "E0401"), codes(result));
        assertTrue(result.errors().getFirst().message().contains("would read future bars"));
        assertNull(result.classFile());
    }

    @Test
    void warnsOnDynamicSeriesOffsetUnlessMaxBarsBackDeclared() {
        String body = "int n = openOrders(); if (close[n] > 0) { buy(qty: 1); }";

        assertEquals(List.of("W0402"), codes(compileOnBar("", body)));
        assertEquals(List.of(), codes(compile(
                "#[max_bars_back(500)] strategy \"T\" { onBar() { " + body + " } }")));
    }

    @Test
    void reportsUndefinedIdentifierWithSuggestion() {
        CompilationResult result = compileOnBar("", "double x = clsoe;");

        assertEquals(List.of("E0301"), codes(result));
        assertTrue(result.errors().getFirst().message().endsWith("did you mean 'close'?"));
    }

    @Test
    void localsMustBeDeclaredBeforeUseAndAreBlockScoped() {
        assertEquals(List.of("E0301"), codes(compileOnBar("", "double a = b; double b = 1.0;")));
        assertEquals(List.of("E0301"), codes(compileOnBar("", "if (true) { int x = 1; } int y = x;")));
    }

    @Test
    void rejectsAssignmentToInputsSeriesAndBuiltins() {
        CompilationResult result = compileOnBar("input int p = 5; var ma = SMA(close, p);", "p = 1; ma = 2; close = 3;");

        assertEquals(List.of("E0305", "E0305", "E0305"), codes(result));
    }

    @Test
    void allowsAssignmentToStateLocalsMembersAndIndexes() {
        CompilationResult result = compileOnBar("state int n = 0; state array<double> xs = [1.0];",
                "n += 1; double v = 0.0; v = 2.0; xs[0] = v; position(@AAPL).tag = \"x\";");

        assertEquals(List.of(), codes(result));
    }

    @Test
    void validatesInputMetadataRanges() {
        assertEquals(List.of("E0501"), codes(compileOnBar("input int p = 500 [min: 2, max: 100];", "")));
        assertEquals(List.of("E0501", "E0501"), codes(compileOnBar("input int p = 5 [min: 10, max: 1];", "")));
        assertEquals(List.of("E0501"), codes(compileOnBar("input double p = 1.0 [step: 0];", "")));
        assertEquals(List.of("W0502"), codes(compileOnBar("input int p = 5 [mn: 1];", "")));
    }

    @Test
    void validatesRiskBlock() {
        CompilationResult result = compileOnBar("risk { maxDailyLos = 1d; maxDrawdownPct = 0.1; maxDrawdownPct = 0.2; }", "");

        assertEquals(List.of("E0503", "E0504"), codes(result));
        assertTrue(result.errors().getFirst().message().contains("did you mean 'maxDailyLoss'?"));
        assertEquals(List.of("E0505"), codes(compileOnBar("risk { maxOpenOrders = 1; } risk { maxLeverage = 2.0; }", "")));
    }

    @Test
    void validatesEventHandlers() {
        assertEquals(List.of("E0201"), codes(compile("strategy \"T\" { helper() { } }")));
        assertEquals(List.of("E0202"), codes(compile("strategy \"T\" { onBar() { } onBar() { } }")));
        assertEquals(List.of("E0203"), codes(compile("strategy \"T\" { onOrderBook(book) { } }")));
        assertEquals(List.of("E0203"), codes(compile("strategy \"T\" { onSchedule() { } }")));
        assertEquals(List.of(), codes(compile(
                "strategy \"T\" { onBar() { } onBar(Symbol s, Timeframe tf) { } onContractRoll(Symbol from, Symbol to) { } }")));
    }

    @Test
    void requiresDeterminismAnnotationsOnExterns() {
        assertEquals(List.of("E0601"), codes(compile(
                "extern \"C\" { fn f(x: double) -> double; } strategy \"T\" { }")));
        assertEquals(List.of("E0602"), codes(compile(
                "extern \"python\" from \"m\" { fn f(x: double) -> double; } strategy \"T\" { }")));
        assertEquals(List.of("E0604"), codes(compile(
                "#[impure] extern \"C\" { #[deterministic] fn f(x: double) -> double; } strategy \"T\" { }")));
        assertEquals(List.of("E0603"), codes(compile("extern \"java\" { } strategy \"T\" { }")));
    }

    @Test
    void validatesFileStructure() {
        assertEquals(List.of("E0101"), codes(compile("fn f() { }")));
        assertEquals(List.of("E0102"), codes(compile("strategy \"A\" { } indicator \"B\" { }")));
        assertEquals(List.of("E0103"), codes(compile("library \"x\" strategy \"A\" { }")));
        assertEquals(List.of(), codes(compile("library \"x\" export fn f() -> int { return 1; }")));
    }

    @Test
    void validatesTypesImportsAndStructLiterals() {
        assertEquals(List.of("E0302"), codes(compileOnBar("", "Foo x = 1;")));
        assertEquals(List.of("E0302"), codes(compile("strategy \"T\" { const ml::Model m = 1; }")));
        assertEquals(List.of("E0309"), codes(compile("import std::statz; strategy \"T\" { }")));
        assertEquals(List.of("E0306"), codes(compileOnBar("", "var s = close { a: 1 };")));
        assertEquals(List.of(), codes(compile(
                "import std::ml; struct P { double x; } strategy \"T\" { const ml::Model m = ml::load(\"a\"); "
                        + "onBar() { P p = P { x: 1.0 }; } }")));
    }

    @Test
    void validatesArgumentsLoopsAndDuplicates() {
        assertEquals(List.of("E0308"), codes(compileOnBar("", "buy(qty: 1, 2);")));
        assertEquals(List.of("E0303"), codes(compileOnBar("", "buy(qty: 1, qty: 2);")));
        assertEquals(List.of("E0701"), codes(compileOnBar("", "continue;")));
        assertEquals(List.of("E0303"), codes(compileOnBar("input int a = 1; var a = close;", "")));
        assertEquals(List.of(), codes(compileOnBar("", "for (x in [1, 2]) { if (x > 1) { break; } }")));
    }

    @Test
    void reportsSyntaxErrorsWithPosition() {
        CompilationResult result = compile("strategy \"T\" {\n  onBar() { buy(; }\n}");

        assertEquals("E0001", result.errors().getFirst().code());
        assertEquals(2, result.errors().getFirst().line());
    }
}
