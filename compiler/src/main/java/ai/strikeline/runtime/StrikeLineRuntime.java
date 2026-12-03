package ai.strikeline.runtime;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.invoke.MethodHandles;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import ai.strikeline.compiler.bytecode.SlbcModule;
import ai.strikeline.compiler.bytecode.SlbcReader;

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

    public static void launch(MethodHandles.Lookup lookup, String bytecode, String[] args) {
        int status = run(lookup, bytecode, args, System.out, System.err);
        System.out.flush();
        if (status != 0) {
            System.exit(status);
        }
    }

    /**
     * Runs a compiled strategy.
     *
     * @param bytecode the strategy's {@code .slbc} module, one char per byte (ISO-8859-1)
     */
    public static int run(MethodHandles.Lookup lookup, String bytecode, String[] args, PrintStream out,
                          PrintStream err) {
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

        SlbcModule module;
        try {
            module = SlbcReader.read(new ByteArrayInputStream(bytecode.getBytes(StandardCharsets.ISO_8859_1)));
        } catch (IOException e) {
            err.println("strikeline: corrupt embedded bytecode: " + e.getMessage());
            return 3;
        }
        return new StrategyContext(module, lookup, out, err).run(new StrategyContext.Options(bars, inputs, symbol));
    }

    private static int usage(PrintStream err, String message) {
        err.println("strikeline: " + message);
        err.print(USAGE);
        return 2;
    }
}
