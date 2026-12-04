package ai.strikeline.compiler;

import static ai.strikeline.compiler.JvmTestSupport.run;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import ai.strikeline.compiler.JvmTestSupport.Run;

class JvmRuntimeTest {

    @TempDir
    Path dir;

    @Test
    void executesControlFlowFunctionsStructsAndNaSemantics() throws Exception {
        Run run = run("""
                struct P { double x; }
                fn fib(int n) -> int { if (n < 2) { return n; } return fib(n - 1) + fib(n - 2); }
                fn label(P p, string name) -> string { return name + "=" + p.x; }
                strategy "T" {
                    state int total = 0;
                    onInit() {
                        for (int i = 1; i <= 10; i += 1) { if (i == 3) { continue; } if (i > 5) { break; } total += i; }
                        P p = P { x: 1.5 };
                        double? missing = null;
                        print(fib(10), total, label(name: "p", p: p));
                        print(7 / 2, 8 / 2, 0.1d + 0.2d, 10 / 0, missing ?? 42, missing?.x, close > 1);
                    }
                }""");

        assertEquals(0, run.status(), run.err());
        assertEquals("55 12 p=1.5\n3.5 4 0.3 na 42 na false\n", run.out());
    }

    @Test
    void shortCircuitsLoopsAndDomainLiterals() throws Exception {
        Run run = run("""
                strategy "T" (capital = 50_000d) {
                    state int calls = 0;
                    fn bump() -> bool { calls += 1; return true; }
                    onInit() {
                        bool a = false and bump();
                        bool b = true or bump();
                        bool c = true and bump();
                        string seen = "";
                        for (x in [1, 2, 3, 4]) { if (x == 2) { continue; } if (x == 4) { break; } seen = seen + x; }
                        print(a, b, c, calls, seen);
                        print(5m, 50_000d, @BRK.B, 2026-12-03T14:30:00Z, true ? "y" : "n");
                    }
                }""", "--bars", bars("1", "2").toString());

        assertEquals(0, run.status(), run.err());
        assertTrue(run.out().startsWith("false true true 1 13\n5m 50000 @BRK.B 2026-12-03T14:30:00Z y\n"), run.out());
        assertTrue(run.out().contains("equity: 50000.00"), run.out());
    }

    @Test
    void computesSeriesHistoryIndicatorsAndWarmup() throws Exception {
        Path bars = bars("1", "2", "3", "4", "5", "6");

        Run run = run("""
                strategy "T" {
                    var s = SMA(close, 3);
                    var e = EMA(close, 3);
                    onBar() { print(close, s, s[1], e, RSI(close, 2), crossOver(close, s), EMA(close, 3)); }
                }""", "--bars", bars.toString());

        assertEquals(0, run.status(), run.err());
        assertTrue(run.out().startsWith("""
                4.0 3.0 2.0 3.0 100.0 false 3.0
                5.0 4.0 3.0 4.0 100.0 false 4.0
                6.0 5.0 4.0 5.0 100.0 false 5.0
                """), run.out());
    }

    @Test
    void paperBrokerFillsStopsAndReportsOrderEvents() throws Exception {
        Path bars = dir.resolve("bars.csv");
        Files.writeString(bars, """
                time,open,high,low,close
                2026-01-01,10,10.5,9.5,10
                2026-01-02,9.5,9.8,8.5,9.0
                2026-01-03,9,9.2,8.8,9.1
                """);

        Run run = run("""
                strategy "T" {
                    state int seen = 0;
                    onBar() { if (seen == 0) { buy(2, stopLossPips: 100); } seen += 1; }
                    onOrderUpdate(OrderEvent ev) { print(ev.side, ev.reason, ev.price, ev.realizedPnl, positionSide()); }
                }""", "--bars", bars.toString());

        assertEquals(0, run.status(), run.err());
        assertTrue(run.out().startsWith("BUY entry 10.0 0.0 LONG\nSELL stop loss 9.0 -2.0 FLAT\n"), run.out());
        assertTrue(run.out().contains("Closed trades: 1  wins: 0  losses: 1"), run.out());
        assertTrue(run.out().contains("Net P&L: -2.00"), run.out());
    }

    @Test
    void appliesValidatedInputOverrides() throws Exception {
        String source = "strategy \"T\" { input int n = 5 [min: 1, max: 10]; onInit() { print(n * 2); } }";

        assertEquals("14\n", run(source, "--input", "n=7").out());
        Run outOfRange = run(source, "--input", "n=50");
        assertEquals(2, outOfRange.status());
        assertTrue(outOfRange.err().contains("Input 'n' = 50 is outside its max of 10"), outOfRange.err());
        assertEquals(2, run(source, "--input", "typo=1").status());
    }

    @Test
    void reportsRuntimeErrorsWithLocation() throws Exception {
        Run unsupported = run("strategy \"T\" { var x = barSeries(@SPY, 1d).close; onBar() { } }",
                "--bars", bars("1", "2").toString());
        assertEquals(1, unsupported.status());
        assertTrue(unsupported.err().contains("Built-in 'barSeries' is not supported by the JVM runtime yet "
                + "(in series 'x' at bar 0"), unsupported.err());

        Run noData = run("strategy \"T\" { onInit() { buy(1); } }");
        assertEquals(1, noData.status());
        assertTrue(noData.err().contains("buy() needs market data; run with --bars <file.csv> (in onInit)"),
                noData.err());

        Run badMember = run("strategy \"T\" { onInit() { int x = 1; print(x.foo); } }");
        assertTrue(badMember.err().contains("int has no member 'foo'"), badMember.err());
    }

    private Path bars(String... closes) throws IOException {
        StringBuilder csv = new StringBuilder("time,open,high,low,close\n");
        for (int i = 0; i < closes.length; i++) {
            csv.append("2026-01-0").append(i + 1).append(',').append(closes[i]).append(',').append(closes[i])
                    .append(',').append(closes[i]).append(',').append(closes[i]).append('\n');
        }
        Path file = dir.resolve("closes.csv");
        Files.writeString(file, csv);
        return file;
    }
}
