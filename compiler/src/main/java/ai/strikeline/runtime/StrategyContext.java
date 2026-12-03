package ai.strikeline.runtime;

import java.io.IOException;
import java.io.PrintStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import ai.strikeline.compiler.bytecode.Chunk;
import ai.strikeline.compiler.bytecode.SlbcModule;
import ai.strikeline.runtime.Values.SlSymbol;

/**
 * Runs one compiled strategy: evaluates consts, inputs and state, calls {@code onInit}, replays bars
 * (series → {@code onBar} → {@code onTick} after warmup), then {@code onExit}. The public methods are called
 * by the generated JVM bytecode.
 */
public final class StrategyContext {

    /** Command-line options for a run. */
    public record Options(Path bars, Map<String, String> inputs, String symbol) {
    }

    private static final Object[] NO_ARGS = {};
    private static final double DEFAULT_CAPITAL = 100_000;
    private static final Set<String> RUNNABLE_EVENTS = Set.of("onInit/0", "onBar/0", "onTick/0", "onExit/0",
            "onOrderUpdate/1");

    private final SlbcModule module;
    final PrintStream out;
    final PrintStream err;
    private final MethodHandle[] chunks;
    private final Object[] consts;
    private final Object[] inputs;
    private final Object[] states;
    private final UserSeries[] series;
    private final Map<String, Object> globals;
    private final Map<Integer, SlFunction> functions = new HashMap<>();
    private final Set<String> externNames = new HashSet<>();
    private final Set<String> importNames = new HashSet<>();
    private List<Bar> bars = List.of();
    private int barIndex = -1;
    private PaperBroker broker = new PaperBroker(DEFAULT_CAPITAL, null);
    private SlSymbol primarySymbol;

    StrategyContext(SlbcModule module, MethodHandles.Lookup lookup, PrintStream out, PrintStream err) {
        this.module = module;
        this.out = out;
        this.err = err;
        this.chunks = new MethodHandle[module.chunks().size()];
        for (int i = 0; i < chunks.length; i++) {
            int params = module.chunks().get(i).params().size();
            MethodType type = MethodType.methodType(Object.class, StrategyContext.class)
                    .appendParameterTypes(Collections.nCopies(params, Object.class));
            try {
                chunks[i] = lookup.findStatic(lookup.lookupClass(), "chunk$" + i, type)
                        .asSpreader(Object[].class, params);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Compiled class does not match its embedded bytecode: " + e, e);
            }
        }
        this.consts = new Object[module.consts().size()];
        this.inputs = new Object[module.inputs().size()];
        this.states = new Object[module.states().size()];
        this.series = new UserSeries[module.series().size()];
        for (int i = 0; i < series.length; i++) {
            series[i] = new UserSeries(module.series().get(i));
        }
        module.externs().forEach(e -> externNames.add(e.name()));
        for (SlbcModule.Import imp : module.imports()) {
            if (imp.names().isEmpty()) {
                String path = imp.path();
                importNames.add(path.substring(path.lastIndexOf(':') + 1));
            } else {
                importNames.addAll(imp.names());
            }
        }
        this.globals = RuntimeLibrary.create(this);
    }

    // ------------------------------------------------------------------ called by generated code

    public Object constValue(int index) {
        return consts[index];
    }

    public Object inputValue(int index) {
        return inputs[index];
    }

    public Object series(int index) {
        return series[index];
    }

    public Object state(int index) {
        return states[index];
    }

    public void setState(Object value, int index) {
        SlbcModule.Slot slot = module.states().get(index);
        states[index] = Values.coerce(Rt.value(value), slot.type(), "state '" + slot.name() + "'");
    }

    public Object global(String name) {
        Object value = globals.get(name);
        if (value == null && !globals.containsKey(name)) {
            String kind = externNames.contains(name) ? "Extern (FFI) function"
                    : importNames.contains(name) ? "Imported name" : "Built-in";
            value = new Unsupported(name, kind);
            globals.put(name, value);
        }
        return value;
    }

    public Object function(int chunk) {
        return functions.computeIfAbsent(chunk, c -> {
            Chunk fn = module.chunks().get(c);
            return new SlFunction(this, c, fn.name(), fn.params().stream().map(SlbcModule.Field::name)
                    .toArray(String[]::new));
        });
    }

    // ------------------------------------------------------------------ used by the runtime library

    Object invokeChunk(int chunk, Object[] args) {
        try {
            return (Object) chunks[chunk].invokeExact(this, args);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    int barIndex() {
        return barIndex;
    }

    Bar barAt(int offset) {
        int i = barIndex - offset;
        return offset >= 0 && i >= 0 && i < bars.size() ? bars.get(i) : null;
    }

    Bar currentBar() {
        return barAt(0);
    }

    Bar requireBar(String fn) {
        Bar bar = currentBar();
        if (bar == null) {
            throw new SlRuntimeException(fn + "() needs market data; run with --bars <file.csv>");
        }
        return bar;
    }

    PaperBroker broker() {
        return broker;
    }

    /** Orders may name a symbol; only one symbol per run is supported, adopted from the first order if unset. */
    void checkSymbol(Object symbol, String fn) {
        Object v = Rt.value(symbol);
        if (v == null) {
            return;
        }
        if (!(v instanceof SlSymbol s)) {
            throw new SlRuntimeException(fn + "() symbol must be a Symbol such as @AAPL, got " + Values.typeName(v));
        }
        if (primarySymbol == null) {
            primarySymbol = s;
            broker.symbol(s);
        } else if (!primarySymbol.equals(s)) {
            throw new SlRuntimeException(fn + "() for " + s + ": multi-symbol trading is not supported by the JVM "
                    + "runtime yet (this run trades " + primarySymbol + ")");
        }
    }

    // ------------------------------------------------------------------ lifecycle

    int run(Options options) {
        if (module.unitKind() == SlbcModule.UnitKind.LIBRARY) {
            err.println("strikeline: '" + module.unitName() + "' is a library and has no strategy to run");
            return 2;
        }
        try {
            if (options.bars() != null) {
                bars = Bar.loadCsv(options.bars());
            }
        } catch (IOException e) {
            err.println("strikeline: cannot read bars: " + e);
            return 2;
        } catch (SlRuntimeException e) {
            err.println("strikeline: " + e.getMessage());
            return 2;
        }

        try {
            phase("const initialization", () -> {
                for (int i = 0; i < consts.length; i++) {
                    SlbcModule.Slot c = module.consts().get(i);
                    consts[i] = Values.coerce(Rt.value(invokeChunk(c.chunk(), NO_ARGS)), c.type(),
                            "const '" + c.name() + "'");
                }
            });
            phase("strategy parameters", () -> configureAccount(options.symbol()));
            try {
                initializeInputs(options.inputs());
            } catch (IllegalArgumentException e) {
                err.println("strikeline: " + e.getMessage());
                return 2;
            }
            phase("state initialization", () -> {
                for (int i = 0; i < states.length; i++) {
                    SlbcModule.Slot s = module.states().get(i);
                    states[i] = Values.coerce(Rt.value(invokeChunk(s.chunk(), NO_ARGS)), s.type(),
                            "state '" + s.name() + "'");
                }
            });
            phase("risk block", this::checkRisk);
            warnUnrunnableEvents();

            callEvent("onInit");
            int warmup = Math.max(0, module.warmupBars());
            for (int i = 0; i < bars.size(); i++) {
                barIndex = i;
                broker.onBar(bars.get(i));
                dispatchOrderEvents();
                for (UserSeries s : series) {
                    phase("series '" + s.name + "'", () -> ensure(s));
                }
                if (i + 1 >= warmup) {
                    callEvent("onBar");
                    callEvent("onTick");
                    dispatchOrderEvents();
                }
            }
            callEvent("onExit");
            if (!bars.isEmpty()) {
                printSummary(warmup);
            }
            return 0;
        } catch (SlRuntimeException e) {
            err.println("runtime error: " + e.getMessage() + (e.where() == null ? "" : " (in " + e.where() + ")"));
            return 1;
        } catch (StackOverflowError e) {
            err.println("runtime error: stack overflow (unbounded recursion?)" + barSuffix());
            return 1;
        }
    }

    private void phase(String what, Runnable action) {
        try {
            action.run();
        } catch (SlRuntimeException e) {
            throw e.at(what + barSuffix());
        }
    }

    private String barSuffix() {
        Bar bar = currentBar();
        return bar == null ? "" : " at bar " + barIndex + ", " + bar.time();
    }

    private void configureAccount(String symbolOverride) {
        Map<String, Object> header = new LinkedHashMap<>();
        for (SlbcModule.NamedChunk h : module.headerParams()) {
            header.put(h.name(), Rt.value(invokeChunk(h.chunk(), NO_ARGS)));
        }
        Object capital = header.get("capital");
        double startingCapital = Values.isNumber(capital) ? Values.toDouble(capital) : DEFAULT_CAPITAL;
        if (symbolOverride != null) {
            primarySymbol = new SlSymbol(symbolOverride.startsWith("@") ? symbolOverride.substring(1) : symbolOverride);
        } else if (header.get("symbols") instanceof List<?> symbols && !symbols.isEmpty()
                && symbols.getFirst() instanceof SlSymbol s) {
            primarySymbol = s;
        } else if (header.get("symbol") instanceof SlSymbol s) {
            primarySymbol = s;
        }
        broker = new PaperBroker(startingCapital, primarySymbol);
    }

    private void initializeInputs(Map<String, String> overrides) {
        List<String> names = module.inputs().stream().map(SlbcModule.Input::name).toList();
        for (String name : overrides.keySet()) {
            if (!names.contains(name)) {
                throw new IllegalArgumentException("Unknown input '" + name + "'"
                        + (names.isEmpty() ? " (this strategy has no inputs)" : " (inputs: " + String.join(", ", names) + ")"));
            }
        }
        for (int i = 0; i < inputs.length; i++) {
            SlbcModule.Input in = module.inputs().get(i);
            String what = "input '" + in.name() + "'";
            if (!overrides.containsKey(in.name())) {
                int index = i;
                phase(what, () -> inputs[index] = Values.coerce(Rt.value(invokeChunk(in.defaultChunk(), NO_ARGS)),
                        in.type(), what));
                continue;
            }
            try {
                Object value = Values.coerce(Values.parseLiteral(overrides.get(in.name())), in.type(), what);
                checkRange(in, value);
                inputs[i] = value;
            } catch (SlRuntimeException e) {
                throw new IllegalArgumentException(e.getMessage());
            }
        }
    }

    private void checkRange(SlbcModule.Input in, Object value) {
        for (String bound : List.of("min", "max")) {
            Integer chunk = in.metaChunks().get(bound);
            if (chunk == null || !Values.isNumber(value)) {
                continue;
            }
            Object limit = Rt.value(invokeChunk(chunk, NO_ARGS));
            boolean outside = bound.equals("min") ? Rt.truthy(Rt.lt(value, limit)) : Rt.truthy(Rt.gt(value, limit));
            if (outside) {
                throw new SlRuntimeException("Input '" + in.name() + "' = " + Values.format(value) + " is outside its "
                        + bound + " of " + Values.format(limit));
            }
        }
    }

    private void checkRisk() {
        if (module.risk().isEmpty()) {
            return;
        }
        for (SlbcModule.NamedChunk r : module.risk()) {
            invokeChunk(r.chunk(), NO_ARGS);
        }
        err.println("warning: risk limits (" + String.join(", ", module.risk().stream().map(SlbcModule.NamedChunk::name)
                .toList()) + ") are evaluated but not enforced by the JVM runtime yet");
    }

    private void warnUnrunnableEvents() {
        Set<String> reported = new HashSet<>();
        for (SlbcModule.Event e : module.events()) {
            String key = e.name() + "/" + module.chunks().get(e.chunk()).params().size();
            if (!RUNNABLE_EVENTS.contains(key) && reported.add(key)) {
                err.println("warning: " + e.name() + " handler"
                        + (module.chunks().get(e.chunk()).params().isEmpty() ? "" : " with parameters")
                        + " is not run by the JVM runtime yet");
            }
        }
    }

    private SlbcModule.Event event(String name, int arity) {
        for (SlbcModule.Event e : module.events()) {
            if (e.name().equals(name) && module.chunks().get(e.chunk()).params().size() == arity) {
                return e;
            }
        }
        return null;
    }

    private void callEvent(String name) {
        SlbcModule.Event e = event(name, 0);
        if (e != null) {
            phase(name, () -> invokeChunk(e.chunk(), NO_ARGS));
        }
    }

    private void dispatchOrderEvents() {
        SlbcModule.Event handler = event("onOrderUpdate", 1);
        for (int round = 0; round < 1_000; round++) {
            List<Values.SlRecord> pending = broker.drainEvents();
            if (pending.isEmpty() || handler == null) {
                return;
            }
            for (Values.SlRecord ev : pending) {
                phase("onOrderUpdate", () -> invokeChunk(handler.chunk(), new Object[] {ev}));
            }
        }
        throw new SlRuntimeException("onOrderUpdate keeps placing orders (stopped after 1000 rounds)" + barSuffix());
    }

    private void printSummary(int warmup) {
        List<PaperBroker.Trade> trades = broker.trades();
        long wins = trades.stream().filter(t -> t.pnl() > 0).count();
        double close = bars.getLast().close();
        double unrealized = broker.unrealized(close);
        double net = broker.realized() + unrealized;
        out.println();
        out.printf(Locale.ROOT, "== %s: %d bars (%s .. %s), warmup %d ==%n", module.unitName(), bars.size(),
                bars.getFirst().time(), bars.getLast().time(), warmup);
        out.printf(Locale.ROOT, "Closed trades: %d  wins: %d  losses: %d  win rate: %s%n", trades.size(), wins,
                trades.size() - wins, trades.isEmpty() ? "n/a" : String.format(Locale.ROOT, "%.1f%%", 100.0 * wins / trades.size()));
        out.printf(Locale.ROOT, "Open tickets: %d  net qty: %s%n", broker.openCount(), Values.format(broker.netQty()));
        out.printf(Locale.ROOT, "Net P&L: %s (realized %s, unrealized %s)  equity: %s%n", money(net),
                money(broker.realized()), money(unrealized), money(broker.capital() + net));
    }

    private static String money(double v) {
        return BigDecimal.valueOf(v).setScale(2, java.math.RoundingMode.HALF_EVEN).toPlainString();
    }

    // ------------------------------------------------------------------ user series

    private void ensure(UserSeries s) {
        if (barIndex < 0 || s.computedBar == barIndex) {
            return;
        }
        if (s.computing) {
            throw new SlRuntimeException("Series '" + s.name + "' depends on its own current value");
        }
        s.computing = true;
        try {
            Object v = Values.coerce(Rt.value(invokeChunk(s.chunk, NO_ARGS)), s.type, "series '" + s.name + "'");
            s.history.add(v);
            s.computedBar = barIndex;
        } finally {
            s.computing = false;
        }
    }

    private final class UserSeries implements SeriesRef {

        final String name;
        final String type;
        final int chunk;
        final List<Object> history = new ArrayList<>();
        int computedBar = -1;
        boolean computing;

        UserSeries(SlbcModule.Series declaration) {
            this.name = declaration.name();
            this.type = declaration.type();
            this.chunk = declaration.chunk();
        }

        @Override
        public Object at(int offset) {
            ensure(this);
            int i = history.size() - 1 - offset;
            return offset >= 0 && i >= 0 ? history.get(i) : null;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public String toString() {
            return Values.format(at(0));
        }
    }
}
