package ai.strikeline.compiler;

import static ai.strikeline.compiler.TestSupport.codes;
import static ai.strikeline.compiler.TestSupport.compile;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import ai.strikeline.compiler.sema.WarmupAnalyzer;

class WarmupAnalyzerTest {

    @Test
    void addsIndicatorPeriodAndCausalOffset() {
        CompilationResult result = compile("""
                strategy "T" {
                    var upper = Highest(high, 20);
                    onBar() { if (close > upper[1]) { buy(qty: 1); } }
                }""");

        assertEquals(21, result.warmup().warmupBars());
        assertEquals(Map.of("upper", 20), result.warmup().seriesBars());
    }

    @Test
    void chainsNestedSeriesAndUsesInputMaxForOptimizerBound() {
        CompilationResult result = compile("""
                import std::stats::zscore;
                strategy "T" {
                    input int n = 10 [min: 5, max: 50];
                    var ma = SMA(close, n);
                    var z  = zscore(ma, 20);
                    onBar() { if (crossOver(ma, close) and RSI(close, 14) < 30) { buy(qty: 1); } }
                }""");

        assertEquals(29, result.warmup().warmupBars());
        assertEquals(69, result.warmup().maxWarmupBars());
    }

    @Test
    void reportsUnknownWarmupForDynamicPeriods() {
        CompilationResult result = compile("""
                strategy "T" {
                    onBar() { int n = openOrders(); double v = SMA(close, n); }
                }""");

        assertEquals(List.of("W0403"), codes(result));
        assertEquals(WarmupAnalyzer.UNKNOWN, result.warmup().warmupBars());
    }
}
