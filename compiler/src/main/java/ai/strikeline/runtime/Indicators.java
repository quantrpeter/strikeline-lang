package ai.strikeline.runtime;

import java.util.function.BiFunction;
import java.util.function.IntFunction;

/**
 * Technical indicators. Window indicators (SMA, Highest, ...) read history directly from a series argument, or
 * from the call site's own per-bar history when the argument is an expression. Recursive indicators (EMA, RSI,
 * ATR) update incrementally per call site; bars a site did not see are replayed from a series argument's history,
 * so they are correct inside handlers and conditions. Expression arguments only accumulate while the site runs.
 */
final class Indicators {

    private Indicators() {
    }

    // ------------------------------------------------------------------ window indicators

    static Object sma(StrategyContext ctx, SiteState site, Object[] a) {
        SeriesRef src = source(ctx, site, 0, a[0]);
        int n = period("SMA", a[1]);
        double sum = 0;
        for (int i = 0; i < n; i++) {
            Double x = num(src.at(i));
            if (x == null) {
                return null;
            }
            sum += x;
        }
        return sum / n;
    }

    static Object wma(StrategyContext ctx, SiteState site, Object[] a) {
        SeriesRef src = source(ctx, site, 0, a[0]);
        int n = period("WMA", a[1]);
        double sum = 0;
        for (int i = 0; i < n; i++) {
            Double x = num(src.at(i));
            if (x == null) {
                return null;
            }
            sum += x * (n - i);
        }
        return sum / (n * (n + 1) / 2.0);
    }

    static Object extreme(StrategyContext ctx, SiteState site, Object[] a, boolean highest) {
        SeriesRef src = source(ctx, site, 0, a[0]);
        int n = period(highest ? "Highest" : "Lowest", a[1]);
        double best = highest ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
        for (int i = 0; i < n; i++) {
            Double x = num(src.at(i));
            if (x == null) {
                return null;
            }
            best = highest ? Math.max(best, x) : Math.min(best, x);
        }
        return best;
    }

    /** Population variance of the last n values, or null. */
    private static Double variance(SeriesRef src, int n) {
        double sum = 0;
        double sumSq = 0;
        for (int i = 0; i < n; i++) {
            Double x = num(src.at(i));
            if (x == null) {
                return null;
            }
            sum += x;
            sumSq += x * x;
        }
        double mean = sum / n;
        return Math.max(0, sumSq / n - mean * mean);
    }

    static Object variance(StrategyContext ctx, SiteState site, Object[] a, String fn) {
        return variance(source(ctx, site, 0, a[0]), period(fn, a[1]));
    }

    static Object stddev(StrategyContext ctx, SiteState site, Object[] a, String fn) {
        Double v = variance(source(ctx, site, 0, a[0]), period(fn, a[1]));
        return v == null ? null : Math.sqrt(v);
    }

    static Object zscore(StrategyContext ctx, SiteState site, Object[] a) {
        SeriesRef src = source(ctx, site, 0, a[0]);
        int n = period("zscore", a[1]);
        Double v = variance(src, n);
        Double x = num(src.at(0));
        if (v == null || x == null || v == 0) {
            return null;
        }
        double mean = 0;
        for (int i = 0; i < n; i++) {
            mean += num(src.at(i));
        }
        return (x - mean / n) / Math.sqrt(v);
    }

    static Object cross(StrategyContext ctx, SiteState site, Object[] a, boolean over) {
        SeriesRef x = source(ctx, site, 0, a[0]);
        SeriesRef y = source(ctx, site, 1, a[1]);
        Double x0 = num(x.at(0));
        Double x1 = num(x.at(1));
        Double y0 = num(y.at(0));
        Double y1 = num(y.at(1));
        if (x0 == null || x1 == null || y0 == null || y1 == null) {
            return Boolean.FALSE;
        }
        return over ? x0 > y0 && x1 <= y1 : x0 < y0 && x1 >= y1;
    }

    // ------------------------------------------------------------------ incremental indicators

    private record EmaState(int count, double seedSum, double value) {
    }

    static Object ema(StrategyContext ctx, SiteState site, Object[] a) {
        SeriesRef src = source(ctx, site, 0, a[0]);
        int n = period("EMA", a[1]);
        double alpha = 2.0 / (n + 1);
        EmaState s = advance(ctx, site, "EMA:" + n, new EmaState(0, 0, Double.NaN), replayable(src),
                offset -> num(src.at(offset)), (prev, x) -> {
                    if (x == null) {
                        return prev;
                    }
                    int count = prev.count() + 1;
                    if (count < n) {
                        return new EmaState(count, prev.seedSum() + x, Double.NaN);
                    }
                    if (count == n) {
                        return new EmaState(count, prev.seedSum() + x, (prev.seedSum() + x) / n);
                    }
                    return new EmaState(count, 0, alpha * x + (1 - alpha) * prev.value());
                });
        return s.count() >= n ? s.value() : null;
    }

    private record RsiState(Double prev, int count, double gainSum, double lossSum, double avgGain, double avgLoss) {
    }

    static Object rsi(StrategyContext ctx, SiteState site, Object[] a) {
        SeriesRef src = source(ctx, site, 0, a[0]);
        int n = period("RSI", a[1] == null ? 14L : a[1]);
        RsiState s = advance(ctx, site, "RSI:" + n, new RsiState(null, 0, 0, 0, 0, 0), replayable(src),
                offset -> num(src.at(offset)), (prev, x) -> {
                    if (x == null) {
                        return prev;
                    }
                    if (prev.prev() == null) {
                        return new RsiState(x, 0, 0, 0, 0, 0);
                    }
                    double change = x - prev.prev();
                    double gain = Math.max(change, 0);
                    double loss = Math.max(-change, 0);
                    int count = prev.count() + 1;
                    if (count < n) {
                        return new RsiState(x, count, prev.gainSum() + gain, prev.lossSum() + loss, 0, 0);
                    }
                    if (count == n) {
                        return new RsiState(x, count, 0, 0, (prev.gainSum() + gain) / n, (prev.lossSum() + loss) / n);
                    }
                    return new RsiState(x, count, 0, 0, (prev.avgGain() * (n - 1) + gain) / n,
                            (prev.avgLoss() * (n - 1) + loss) / n);
                });
        if (s.count() < n) {
            return null;
        }
        if (s.avgLoss() == 0) {
            return s.avgGain() == 0 ? 50.0 : 100.0;
        }
        return 100 - 100 / (1 + s.avgGain() / s.avgLoss());
    }

    private record AtrState(Double prevClose, int count, double trSum, double atr) {
    }

    static Object atr(StrategyContext ctx, SiteState site, Object[] a) {
        int n = period("ATR", a[0] == null ? 14L : a[0]);
        if (ctx.currentBar() == null) {
            return null;
        }
        AtrState s = advance(ctx, site, "ATR:" + n, new AtrState(null, 0, 0, 0), true, ctx::barAt, (prev, bar) -> {
            if (bar == null) {
                return prev;
            }
            double tr = prev.prevClose() == null ? bar.high() - bar.low()
                    : Math.max(bar.high() - bar.low(), Math.max(Math.abs(bar.high() - prev.prevClose()),
                            Math.abs(bar.low() - prev.prevClose())));
            int count = prev.count() + 1;
            if (count < n) {
                return new AtrState(bar.close(), count, prev.trSum() + tr, 0);
            }
            if (count == n) {
                return new AtrState(bar.close(), count, 0, (prev.trSum() + tr) / n);
            }
            return new AtrState(bar.close(), count, 0, (prev.atr() * (n - 1) + tr) / n);
        });
        return s.count() >= n ? s.atr() : null;
    }

    /** Per-site state: committed through the previous bar, tentative for the current bar (re-evaluation safe). */
    private static final class Incremental<S> {
        long bar = Long.MIN_VALUE;
        S committed;
        S tentative;
    }

    /** A site's own expression history only holds the bars it was called on, so it cannot be replayed. */
    private static boolean replayable(SeriesRef src) {
        return !(src instanceof SiteState.History);
    }

    /**
     * Advances an incremental indicator to the current bar. Bars the call site did not see (first call after
     * warmup, or a call inside a condition) are replayed from the source's history when it is replayable.
     */
    private static <S, T> S advance(StrategyContext ctx, SiteState site, String key, S initial, boolean replay,
                                    IntFunction<T> inputAt, BiFunction<S, T, S> step) {
        Incremental<S> inc = site.data(key, Incremental::new);
        if (inc.committed == null) {
            inc.committed = initial;
        }
        long bar = ctx.barIndex();
        if (bar != inc.bar) {
            if (inc.tentative != null) {
                inc.committed = inc.tentative;
            }
            if (replay && bar >= 0) {
                long from = inc.bar == Long.MIN_VALUE ? 0 : inc.bar + 1;
                for (long missed = from; missed < bar; missed++) {
                    inc.committed = step.apply(inc.committed, inputAt.apply((int) (bar - missed)));
                }
            }
            inc.bar = bar;
        }
        inc.tentative = step.apply(inc.committed, inputAt.apply(0));
        return inc.tentative;
    }

    // ------------------------------------------------------------------ helpers

    private static SeriesRef source(StrategyContext ctx, SiteState site, int slot, Object arg) {
        if (arg instanceof SeriesRef s) {
            return s;
        }
        SiteState.History history = site.history(slot);
        history.record(ctx.barIndex(), arg);
        return history;
    }

    static Double num(Object v) {
        Object value = Rt.value(v);
        if (value == null) {
            return null;
        }
        if (!Values.isNumber(value)) {
            throw new SlRuntimeException("Expected a number but got " + Values.typeName(value));
        }
        double d = Values.toDouble(value);
        return Double.isNaN(d) ? null : d;
    }

    static int period(String fn, Object v) {
        Object value = Rt.value(v);
        if (Values.isNumber(value)) {
            double d = Values.toDouble(value);
            if (d >= 1 && d == Math.rint(d) && d <= 1_000_000) {
                return (int) d;
            }
        }
        throw new SlRuntimeException(fn + "() period must be a positive integer, got " + Values.format(value));
    }
}
