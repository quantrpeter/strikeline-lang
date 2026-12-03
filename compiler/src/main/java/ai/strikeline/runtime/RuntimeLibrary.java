package ai.strikeline.runtime;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleUnaryOperator;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import ai.strikeline.runtime.Values.SlDuration;
import ai.strikeline.runtime.Values.SlEnum;
import ai.strikeline.runtime.Values.SlRecord;

/** Built-in names available to compiled strategies. Names not listed here resolve to {@link Unsupported}. */
final class RuntimeLibrary {

    private record Builtin(String name, SlCallable impl) implements SlCallable {
        @Override
        public Object call(SiteState site, Object[] args, String[] names) {
            return impl.call(site, args, names);
        }

        @Override
        public String toString() {
            return "<builtin " + name + ">";
        }
    }

    private record BarSeries(StrategyContext ctx, String name, Function<Bar, Object> field) implements SeriesRef {
        @Override
        public Object at(int offset) {
            Bar bar = ctx.barAt(offset);
            return bar == null ? null : field.apply(bar);
        }

        @Override
        public String toString() {
            return Values.format(at(0));
        }
    }

    private final StrategyContext ctx;
    private final Map<String, Object> names = new HashMap<>();

    private RuntimeLibrary(StrategyContext ctx) {
        this.ctx = ctx;
    }

    static Map<String, Object> create(StrategyContext ctx) {
        RuntimeLibrary lib = new RuntimeLibrary(ctx);
        lib.constants();
        lib.series();
        lib.core();
        lib.math();
        lib.indicators();
        lib.orders();
        return lib.names;
    }

    private void fn(String name, SlCallable impl) {
        names.put(name, new Builtin(name, impl));
    }

    // ------------------------------------------------------------------ constants & series

    private void constants() {
        Stream.of("BUY", "SELL", "LONG", "SHORT", "FLAT", "MARKET", "LIMIT", "STOP", "STOP_LIMIT", "TRAILING_STOP",
                "DAY", "GTC", "IOC", "FOK", "EXT", "CALL", "PUT", "RTH", "PRE", "POST", "OVERNIGHT")
                .forEach(n -> names.put(n, new SlEnum(n)));
        long minute = 60_000_000_000L;
        Map<String, Long> timeframes = Map.of("M1", minute, "M5", 5 * minute, "M15", 15 * minute, "M30", 30 * minute,
                "H1", 60 * minute, "H4", 240 * minute, "D1", 1_440 * minute, "W1", 10_080 * minute,
                "MN1", 43_200 * minute);
        timeframes.forEach((n, nanos) -> names.put(n, new SlDuration(nanos)));
        names.put("NaN", Double.NaN);
    }

    private void series() {
        bar("open", Bar::open);
        bar("high", Bar::high);
        bar("low", Bar::low);
        bar("close", Bar::close);
        bar("volume", Bar::volume);
        bar("vwap", Bar::vwap);
        bar("barTime", Bar::time);
        bar("barOpenTime", Bar::time);
        bar("hl2", b -> (b.high() + b.low()) / 2);
        bar("hlc3", b -> (b.high() + b.low() + b.close()) / 3);
        bar("ohlc4", b -> (b.open() + b.high() + b.low() + b.close()) / 4);
        // Bar replay has no quotes: bid/ask/last/mid are the close and the spread is zero.
        for (String quote : List.of("bid", "ask", "last", "mid")) {
            bar(quote, Bar::close);
        }
        bar("spread", b -> 0.0);
        for (String missing : List.of("bidSize", "askSize", "tradeCount")) {
            bar(missing, b -> null);
        }
    }

    private void bar(String name, Function<Bar, Object> field) {
        names.put(name, new BarSeries(ctx, name, field));
    }

    // ------------------------------------------------------------------ core

    private void core() {
        fn("print", (site, args, n) -> {
            Args.positionalOnly("print", n);
            ctx.out.println(Stream.of(args).map(Values::format).collect(Collectors.joining(" ")));
            return null;
        });
        fn("alert", (site, args, n) -> {
            Args.positionalOnly("alert", n);
            ctx.out.println("ALERT: " + Stream.of(args).map(Values::format).collect(Collectors.joining(" ")));
            return null;
        });
        fn("now", (site, args, n) -> {
            Args.bind("now", args, n, 0);
            Bar bar = ctx.currentBar();
            return bar != null ? bar.time() : Instant.now();
        });
        fn("int", (site, args, n) -> convert("int", args, n, v -> switch (v) {
            case Long l -> l;
            case Double d when !d.isNaN() && !d.isInfinite() -> (long) (double) d;
            case BigDecimal d -> d.setScale(0, RoundingMode.DOWN).longValueExact();
            case Boolean b -> b ? 1L : 0L;
            case String s -> Values.parseLiteral(s) instanceof Long l ? l : fail("int", v);
            default -> fail("int", v);
        }));
        fn("double", (site, args, n) -> convert("double", args, n, v -> switch (v) {
            case Number x when Values.isNumber(x) -> Values.toDouble(x);
            case String s -> parseNumber("double", s).doubleValue();
            default -> fail("double", v);
        }));
        fn("decimal", (site, args, n) -> convert("decimal", args, n, v -> switch (v) {
            case Number x when Values.isNumber(x) -> Values.toDecimal(x);
            case String s -> new BigDecimal(parseNumber("decimal", s).toString());
            default -> fail("decimal", v);
        }));
        fn("bool", (site, args, n) -> convert("bool", args, n, Rt::truthy));
        fn("string", (site, args, n) -> convert("string", args, n, Values::format));
    }

    private static Object convert(String fn, Object[] args, String[] names, Function<Object, Object> f) {
        Object v = Rt.value(Args.bind(fn, args, names, 1, "value")[0]);
        return v == null ? null : f.apply(v);
    }

    private static Number parseNumber(String fn, String s) {
        try {
            return new BigDecimal(s.trim());
        } catch (NumberFormatException e) {
            throw new SlRuntimeException(fn + "(): cannot convert \"" + s + "\"");
        }
    }

    private static Object fail(String fn, Object v) {
        throw new SlRuntimeException(fn + "(): cannot convert " + Values.typeName(v) + " " + Values.format(v));
    }

    // ------------------------------------------------------------------ math

    private void math() {
        fn("abs", (site, args, n) -> numeric("abs", args, n, l -> Math.abs(l), Math::abs, BigDecimal::abs));
        fn("floor", (site, args, n) -> numeric("floor", args, n, l -> l, Math::floor,
                d -> d.setScale(0, RoundingMode.FLOOR)));
        fn("ceil", (site, args, n) -> numeric("ceil", args, n, l -> l, Math::ceil,
                d -> d.setScale(0, RoundingMode.CEILING)));
        fn("round", (site, args, n) -> {
            Object[] a = Args.bind("round", args, n, 1, "value", "digits");
            Object v = Rt.value(a[0]);
            int digits = a[1] == null ? 0 : (int) (long) (Long) Values.coerce(Rt.value(a[1]), "int", "round() digits");
            return switch (v) {
                case null -> null;
                case Long l -> l;
                case Double d -> d.isNaN() || d.isInfinite() ? d
                        : (Object) BigDecimal.valueOf(d).setScale(digits, RoundingMode.HALF_UP).doubleValue();
                case BigDecimal d -> d.setScale(digits, RoundingMode.HALF_UP);
                default -> throw notNumber("round", v);
            };
        });
        fn("sqrt", (site, args, n) -> real("sqrt", args, n, Math::sqrt));
        fn("log", (site, args, n) -> real("log", args, n, Math::log));
        fn("exp", (site, args, n) -> real("exp", args, n, Math::exp));
        fn("pow", (site, args, n) -> {
            Object[] a = Args.bind("pow", args, n, 2, "base", "exponent");
            Double base = Indicators.num(a[0]);
            Double exponent = Indicators.num(a[1]);
            return base == null || exponent == null ? null : finite(Math.pow(base, exponent));
        });
        fn("sign", (site, args, n) -> {
            Double x = Indicators.num(Args.bind("sign", args, n, 1, "value")[0]);
            return x == null ? null : (long) Math.signum(x);
        });
        fn("min", (site, args, n) -> extreme("min", args, n, true));
        fn("max", (site, args, n) -> extreme("max", args, n, false));
        fn("clamp", (site, args, n) -> {
            Object[] a = Args.bind("clamp", args, n, 3, "value", "min", "max");
            Object v = Rt.value(a[0]);
            if (v == null) {
                return null;
            }
            if (Rt.truthy(Rt.lt(v, a[1]))) {
                return Rt.value(a[1]);
            }
            return Rt.truthy(Rt.gt(v, a[2])) ? Rt.value(a[2]) : v;
        });
        fn("nz", (site, args, n) -> {
            Object[] a = Args.bind("nz", args, n, 1, "value", "replacement");
            Object v = Rt.value(a[0]);
            boolean missing = v == null || v instanceof Double d && d.isNaN();
            return missing ? (a[1] == null ? (Object) 0L : Rt.value(a[1])) : v;
        });
        fn("isNaN", (site, args, n) -> {
            Object v = Rt.value(Args.bind("isNaN", args, n, 1, "value")[0]);
            return v == null || v instanceof Double d && d.isNaN();
        });
        fn("roundToStep", (site, args, n) -> {
            Object[] a = Args.bind("roundToStep", args, n, 2, "value", "step");
            Object v = Rt.value(a[0]);
            Object step = Rt.value(a[1]);
            if (v == null || step == null) {
                return null;
            }
            BigDecimal s = Values.toDecimal(step);
            if (s.signum() <= 0) {
                throw new SlRuntimeException("roundToStep() step must be positive");
            }
            // Rounds toward zero so a computed order size never exceeds the requested notional.
            BigDecimal result = Values.toDecimal(v).divide(s, 0, RoundingMode.DOWN).multiply(s);
            return v instanceof Double || step instanceof Double ? (Object) result.doubleValue() : result;
        });
    }

    private interface LongOp {
        long apply(long value);
    }

    private static Object numeric(String fn, Object[] args, String[] names, LongOp onLong, DoubleUnaryOperator onDouble,
                                  Function<BigDecimal, BigDecimal> onDecimal) {
        Object v = Rt.value(Args.bind(fn, args, names, 1, "value")[0]);
        return switch (v) {
            case null -> null;
            case Long l -> onLong.apply(l);
            case Double d -> onDouble.applyAsDouble(d);
            case BigDecimal d -> onDecimal.apply(d);
            default -> throw notNumber(fn, v);
        };
    }

    private static Object real(String fn, Object[] args, String[] names, DoubleUnaryOperator op) {
        Double x = Indicators.num(Args.bind(fn, args, names, 1, "value")[0]);
        return x == null ? null : finite(op.applyAsDouble(x));
    }

    private static Object finite(double d) {
        return Double.isNaN(d) ? null : d;
    }

    private static Object extreme(String fn, Object[] args, String[] names, boolean min) {
        Args.positionalOnly(fn, names);
        if (args.length == 0) {
            throw new SlRuntimeException(fn + "() needs at least one argument");
        }
        Object best = null;
        for (Object arg : args) {
            Object v = Rt.value(arg);
            if (v == null) {
                return null;
            }
            if (best == null || Rt.truthy(min ? Rt.lt(v, best) : Rt.gt(v, best))) {
                best = v;
            }
        }
        return best;
    }

    private static SlRuntimeException notNumber(String fn, Object v) {
        return new SlRuntimeException(fn + "() expects a number, got " + Values.typeName(v));
    }

    // ------------------------------------------------------------------ indicators

    private void indicators() {
        fn("SMA", (s, a, n) -> Indicators.sma(ctx, s, Args.bind("SMA", a, n, 2, "source", "length")));
        fn("EMA", (s, a, n) -> Indicators.ema(ctx, s, Args.bind("EMA", a, n, 2, "source", "length")));
        fn("WMA", (s, a, n) -> Indicators.wma(ctx, s, Args.bind("WMA", a, n, 2, "source", "length")));
        fn("RSI", (s, a, n) -> Indicators.rsi(ctx, s, Args.bind("RSI", a, n, 1, "source", "length")));
        fn("ATR", (s, a, n) -> Indicators.atr(ctx, s, Args.bind("ATR", a, n, 0, "length")));
        fn("Highest", (s, a, n) -> Indicators.extreme(ctx, s, Args.bind("Highest", a, n, 2, "source", "length"), true));
        fn("Lowest", (s, a, n) -> Indicators.extreme(ctx, s, Args.bind("Lowest", a, n, 2, "source", "length"), false));
        for (String name : List.of("StdDev", "stddev")) {
            fn(name, (s, a, n) -> Indicators.stddev(ctx, s, Args.bind(name, a, n, 2, "source", "length"), name));
        }
        fn("variance", (s, a, n) -> Indicators.variance(ctx, s, Args.bind("variance", a, n, 2, "source", "length"),
                "variance"));
        fn("zscore", (s, a, n) -> Indicators.zscore(ctx, s, Args.bind("zscore", a, n, 2, "source", "length")));
        fn("crossOver", (s, a, n) -> Indicators.cross(ctx, s, Args.bind("crossOver", a, n, 2, "a", "b"), true));
        fn("crossUnder", (s, a, n) -> Indicators.cross(ctx, s, Args.bind("crossUnder", a, n, 2, "a", "b"), false));
    }

    // ------------------------------------------------------------------ orders & positions

    private void orders() {
        fn("buy", (s, a, n) -> marketOrder("buy", true, a, n));
        fn("sell", (s, a, n) -> marketOrder("sell", false, a, n));
        fn("closePosition", (s, a, n) -> {
            Object[] b = Args.bind("closePosition", a, n, 0, "side", "symbol");
            ctx.checkSymbol(b[1], "closePosition");
            Boolean longs = switch (Rt.value(b[0])) {
                case null -> null;
                case SlEnum e when e.name().equals("BUY") || e.name().equals("LONG") -> true;
                case SlEnum e when e.name().equals("SELL") || e.name().equals("SHORT") -> false;
                default -> throw new SlRuntimeException("closePosition() side must be BUY or SELL, got "
                        + Values.format(Rt.value(b[0])));
            };
            Bar bar = ctx.currentBar();
            return bar == null ? 0L : (long) ctx.broker().close(longs, bar, "closePosition");
        });
        for (String name : List.of("closeAll", "flattenAll")) {
            fn(name, (s, a, n) -> {
                Object[] b = Args.bind(name, a, n, 0, "reason", "symbol");
                ctx.checkSymbol(b[1], name);
                Bar bar = ctx.currentBar();
                String reason = b[0] == null ? name : Values.format(Rt.value(b[0]));
                return bar == null ? 0L : (long) ctx.broker().close(null, bar, reason);
            });
        }
        fn("openOrders", (s, a, n) -> {
            ctx.checkSymbol(Args.bind("openOrders", a, n, 0, "symbol")[0], "openOrders");
            return (long) ctx.broker().openCount();
        });
        fn("positionQty", (s, a, n) -> {
            ctx.checkSymbol(Args.bind("positionQty", a, n, 0, "symbol")[0], "positionQty");
            return ctx.broker().netQty();
        });
        fn("positionSide", (s, a, n) -> {
            ctx.checkSymbol(Args.bind("positionSide", a, n, 0, "symbol")[0], "positionSide");
            double net = ctx.broker().netQty();
            return new SlEnum(net > 0 ? "LONG" : net < 0 ? "SHORT" : "FLAT");
        });
        fn("position", (s, a, n) -> {
            ctx.checkSymbol(Args.bind("position", a, n, 0, "symbol")[0], "position");
            return ctx.broker().position(ctx.currentBar());
        });
        fn("submitOrder", (s, a, n) -> submitOrder(Rt.value(Args.bind("submitOrder", a, n, 1, "order")[0])));
        for (String name : List.of("cancelOrder", "cancelAll")) {
            // Market orders fill immediately in bar replay, so there is never anything pending to cancel.
            fn(name, (s, a, n) -> 0L);
        }
    }

    private Object marketOrder(String fn, boolean isLong, Object[] args, String[] names) {
        Object[] a = Args.bind(fn, args, names, 1, "qty", "stopLossPips", "takeProfitPips", "symbol", "tag");
        ctx.checkSymbol(a[3], fn);
        Double qty = Indicators.num(a[0]);
        if (qty == null) {
            throw new SlRuntimeException(fn + "() quantity is na");
        }
        PaperBroker.Ticket ticket = ctx.broker().open(isLong, qty, Indicators.num(a[1]), Indicators.num(a[2]),
                ctx.requireBar(fn));
        return orderTicket(ticket);
    }

    private Object submitOrder(Object order) {
        if (!(order instanceof SlRecord r)) {
            throw new SlRuntimeException("submitOrder() expects an order object, e.g. { symbol: @AAPL, side: BUY, "
                    + "qty: 10, type: MARKET }");
        }
        Map<String, Object> f = r.fields();
        Object type = f.getOrDefault("type", new SlEnum("MARKET"));
        if (!(type instanceof SlEnum e && e.name().equals("MARKET"))) {
            throw new SlRuntimeException("submitOrder() type " + Values.format(type)
                    + " is not supported by the JVM runtime yet (only MARKET orders)");
        }
        for (String key : List.of("limitPrice", "stopPrice", "stopLoss", "takeProfit")) {
            if (f.containsKey(key)) {
                throw new SlRuntimeException("submitOrder() field '" + key
                        + "' is not supported by the JVM runtime yet (only MARKET orders)");
            }
        }
        ctx.checkSymbol(f.get("symbol"), "submitOrder");
        boolean isLong = switch (f.get("side")) {
            case SlEnum s when s.name().equals("BUY") -> true;
            case SlEnum s when s.name().equals("SELL") -> false;
            case null, default -> throw new SlRuntimeException("submitOrder() side must be BUY or SELL");
        };
        Double qty = Indicators.num(f.get("qty"));
        if (qty == null) {
            throw new SlRuntimeException("submitOrder() requires a numeric 'qty'");
        }
        return orderTicket(ctx.broker().open(isLong, qty, null, null, ctx.requireBar("submitOrder")));
    }

    private static SlRecord orderTicket(PaperBroker.Ticket t) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("id", t.id);
        fields.put("side", new SlEnum(t.isLong ? "BUY" : "SELL"));
        fields.put("qty", t.qty);
        fields.put("price", t.entry);
        fields.put("status", new SlEnum("FILLED"));
        return new SlRecord("OrderTicket", fields);
    }
}
