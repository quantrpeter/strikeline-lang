package ai.strikeline.runtime;

import java.io.PrintStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** Entry point used by the {@code main} method of every compiled StrikeLine class. */
public final class StrikeLineRuntime {

    static final String USAGE = """
            Usage: java -jar <Strategy>.jar [options]

            Options:
              --bars <file.csv>       Replay OHLCV bars (header: time,open,high,low,close[,volume][,vwap])
              --input <name>=<value>  Override an input, e.g. --input fastPeriod=5 (repeatable)
              --symbol <SYMBOL>       Symbol the bars belong to (default: the strategy's first symbol)
              -h, --help              Show this help

            Exit codes: 0 = success, 1 = runtime error, 2 = usage error
            """;

    private StrikeLineRuntime() {
    }

    public static void launch(MethodHandles.Lookup lookup, String[] args) {
        int status = run(lookup, args, System.out, System.err);
        System.out.flush();
        if (status != 0) {
            System.exit(status);
        }
    }

    /**
     * Runs a compiled strategy.
     *
     * @param lookup full-privilege lookup of the compiled class, used to call its generated methods
     */
    public static int run(MethodHandles.Lookup lookup, String[] args, PrintStream out, PrintStream err) {
        Path bars = null;
        String symbol = null;
        Map<String, String> inputs = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "-h", "--help" -> {
                    out.print(USAGE);
                    return 0;
                }
                case "--bars", "--input", "--symbol" -> {
                    if (i + 1 >= args.length) {
                        return usage(err, "Missing value after " + arg);
                    }
                    String value = args[++i];
                    if (arg.equals("--bars")) {
                        bars = Path.of(value);
                    } else if (arg.equals("--symbol")) {
                        symbol = value;
                    } else {
                        int eq = value.indexOf('=');
                        if (eq <= 0) {
                            return usage(err, "Expected --input <name>=<value>, got '" + value + "'");
                        }
                        inputs.put(value.substring(0, eq).strip(), value.substring(eq + 1));
                    }
                }
                default -> {
                    return usage(err, "Unknown argument '" + arg + "'");
                }
            }
        }

        StrategyDefinition definition = new StrategyDefinition();
        try {
            MethodHandle define = lookup.findStatic(lookup.lookupClass(), "$define",
                    MethodType.methodType(void.class, StrategyDefinition.class));
            define.invokeExact(definition);
        } catch (Throwable e) {
            err.println("strikeline: " + lookup.lookupClass().getName() + " is not a compiled StrikeLine class: " + e);
            return 3;
        }
        return new StrategyContext(definition, lookup, out, err).run(new StrategyContext.Options(bars, inputs, symbol));
    }

    private static int usage(PrintStream err, String message) {
        err.println("strikeline: " + message);
        err.print(USAGE);
        return 2;
    }
}
