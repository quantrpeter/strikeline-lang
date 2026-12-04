package ai.strikeline.compiler;

import java.io.IOException;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.DefaultParser;
import org.apache.commons.cli.HelpFormatter;
import org.apache.commons.cli.Option;
import org.apache.commons.cli.Options;
import org.apache.commons.cli.ParseException;

import ai.strikeline.compiler.codegen.JarPackager;
import ai.strikeline.compiler.diag.Diagnostic;

/** Command-line entry point: {@code slc check|compile}. */
public final class Slc {

    static final String VERSION = "slc 0.1.0 (JVM target, Java " + Runtime.version().feature() + " host)";

    private static final Options OPTIONS = new Options()
            .addOption(Option.builder("o").longOpt("output").hasArg().argName("path")
                    .desc("Output jar for 'compile'").build())
            .addOption(Option.builder("q").longOpt("quiet").desc("Hide info diagnostics").build())
            .addOption(Option.builder("h").longOpt("help").desc("Show this help").build())
            .addOption(Option.builder().longOpt("version").desc("Show version").build());

    private static final String USAGE = usage();

    private final PrintStream out;
    private final PrintStream err;
    private boolean quiet;

    Slc(PrintStream out, PrintStream err) {
        this.out = out;
        this.err = err;
    }

    public static void main(String[] args) {
        System.exit(new Slc(System.out, System.err).run(args));
    }

    int run(String[] args) {
        if (args.length == 0) {
            out.print(USAGE);
            return 2;
        }

        final CommandLine line;
        try {
            line = new DefaultParser().parse(OPTIONS, args);
        } catch (ParseException e) {
            return usageError(e.getMessage());
        }
        if (line.hasOption("help")) {
            out.print(USAGE);
            return 0;
        }
        if (line.hasOption("version")) {
            out.println(VERSION);
            return 0;
        }

        List<String> rest = line.getArgList();
        if (rest.isEmpty()) {
            return usageError("No command");
        }
        String command = rest.getFirst();
        List<Path> files = rest.stream().skip(1).map(Path::of).toList();
        if (files.isEmpty()) {
            return usageError("No input file");
        }
        quiet = line.hasOption("quiet");
        Path output = line.hasOption("output") ? Path.of(line.getOptionValue("output")) : null;

        try {
            return switch (command) {
                case "check" -> check(files);
                case "compile" -> files.size() == 1 ? compile(files.getFirst(), output)
                        : usageError("'compile' takes exactly one file");
                default -> usageError("Unknown command '" + command + "'");
            };
        } catch (IOException e) {
            err.println("slc: " + e.getMessage());
            return 2;
        }
    }

    private static String usage() {
        StringWriter writer = new StringWriter();
        HelpFormatter formatter = new HelpFormatter();
        formatter.printHelp(new PrintWriter(writer), HelpFormatter.DEFAULT_WIDTH,
                "slc <command> [options] <file>",
                """
                Commands:
                  check   <file.sl>...          Parse and analyze; print diagnostics
                  compile <file.sl> [-o out]    Compile to an executable JVM jar (default: <file>.jar)
                                                Run it with: java -jar <file>.jar [--bars data.csv]
                """,
                OPTIONS, HelpFormatter.DEFAULT_LEFT_PAD, HelpFormatter.DEFAULT_DESC_PAD, """
                Exit codes: 0 = success, 1 = compilation errors, 2 = usage or I/O error
                """);
        return writer.toString();
    }

    private int check(List<Path> files) throws IOException {
        int status = 0;
        for (Path file : files) {
            CompilationResult result = compileFile(file);
            report(file, result);
            if (result.hasErrors()) {
                status = 1;
            }
        }
        return status;
    }

    private int compile(Path file, Path output) throws IOException {
        CompilationResult result = compileFile(file);
        report(file, result);
        if (result.hasErrors()) {
            return 1;
        }
        if (result.library()) {
            err.println("slc: " + file + " is a library; only a strategy or indicator can be compiled to a runnable jar");
            return 1;
        }
        Path target = output != null ? output : defaultOutput(file);
        JarPackager.write(target, result.className(), result.classFile(), VERSION);
        out.printf("Wrote %s (main class %s). Run with: java -jar %s%n", target, result.className(), target);
        return 0;
    }

    private CompilationResult compileFile(Path file) throws IOException {
        String source = Files.readString(file, StandardCharsets.UTF_8);
        return new StrikeLineCompiler().compile(source, file.toString());
    }

    private void report(Path file, CompilationResult result) throws IOException {
        String[] lines = Files.readString(file, StandardCharsets.UTF_8).split("\\R", -1);
        for (Diagnostic d : result.diagnostics()) {
            if (quiet && d.severity() == Diagnostic.Severity.INFO) {
                continue;
            }
            err.println(d.format(lines));
        }
        int errors = result.errors().size();
        int warnings = result.warnings().size();
        if (errors > 0) {
            err.printf("%s: %d error(s), %d warning(s)%n", file, errors, warnings);
        } else if (!quiet) {
            out.printf("%s: OK (%d warning(s))%n", file, warnings);
        }
    }

    private static Path defaultOutput(Path file) {
        String name = file.getFileName().toString();
        String base = name.endsWith(".sl") ? name.substring(0, name.length() - 3) : name;
        return file.resolveSibling(base + ".jar");
    }

    private int usageError(String message) {
        err.println("slc: " + message);
        err.print(USAGE);
        return 2;
    }
}
