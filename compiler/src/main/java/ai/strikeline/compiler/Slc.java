package ai.strikeline.compiler;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import ai.strikeline.compiler.bytecode.Disassembler;
import ai.strikeline.compiler.bytecode.SlbcModule;
import ai.strikeline.compiler.bytecode.SlbcReader;
import ai.strikeline.compiler.bytecode.SlbcWriter;
import ai.strikeline.compiler.diag.Diagnostic;
import ai.strikeline.compiler.jvm.JarPackager;
import ai.strikeline.compiler.jvm.JvmCodeGenerator;

/** Command-line entry point: {@code slc check|compile|disasm}. */
public final class Slc {

    static final String VERSION = "slc 0.1.0 (StrikeLine bytecode v" + SlbcModule.MAJOR_VERSION + "."
            + SlbcModule.MINOR_VERSION + ")";

    private static final String USAGE = """
            Usage: slc <command> [options] <file>

            Commands:
              check   <file.sl>...              Parse and analyze; print diagnostics
              compile <file.sl> [-o out]        Compile (default: <file>.slbc, or <file>.jar with --target jvm)
              disasm  <file.slbc | file.sl>     Print a bytecode listing

            Options:
              -t, --target <slbc|jvm>  Output format for 'compile': StrikeLine bytecode (default) or an
                                       executable JVM jar, run with: java -jar <file>.jar [--bars data.csv]
              -o, --output <path>      Output file for 'compile'
              --disasm                 Also print the StrikeLine bytecode listing after 'compile'
              -q, --quiet              Hide info diagnostics
              -h, --help               Show this help
              --version                Show version

            Exit codes: 0 = success, 1 = compilation errors, 2 = usage or I/O error
            """;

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
        if (args.length == 0 || args[0].equals("-h") || args[0].equals("--help")) {
            out.print(USAGE);
            return args.length == 0 ? 2 : 0;
        }
        if (args[0].equals("--version")) {
            out.println(VERSION);
            return 0;
        }

        String command = args[0];
        List<Path> files = new ArrayList<>();
        Path output = null;
        boolean disasm = false;
        boolean jvm = false;
        for (int i = 1; i < args.length; i++) {
            switch (args[i]) {
                case "-o", "--output" -> {
                    if (++i >= args.length) {
                        return usageError("Missing path after " + args[i - 1]);
                    }
                    output = Path.of(args[i]);
                }
                case "-t", "--target" -> {
                    if (++i >= args.length) {
                        return usageError("Missing target after " + args[i - 1]);
                    }
                    switch (args[i]) {
                        case "jvm" -> jvm = true;
                        case "slbc" -> jvm = false;
                        default -> {
                            return usageError("Unknown target '" + args[i] + "' (expected slbc or jvm)");
                        }
                    }
                }
                case "--disasm" -> disasm = true;
                case "-q", "--quiet" -> quiet = true;
                default -> {
                    if (args[i].startsWith("-")) {
                        return usageError("Unknown option " + args[i]);
                    }
                    files.add(Path.of(args[i]));
                }
            }
        }
        if (files.isEmpty()) {
            return usageError("No input file");
        }

        try {
            return switch (command) {
                case "check" -> check(files);
                case "compile" -> files.size() == 1 ? compile(files.getFirst(), output, disasm, jvm)
                        : usageError("'compile' takes exactly one file");
                case "disasm" -> files.size() == 1 ? disasm(files.getFirst()) : usageError("'disasm' takes exactly one file");
                default -> usageError("Unknown command '" + command + "'");
            };
        } catch (IOException e) {
            err.println("slc: " + e.getMessage());
            return 2;
        }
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

    private int compile(Path file, Path output, boolean disasm, boolean jvm) throws IOException {
        CompilationResult result = compileFile(file);
        report(file, result);
        if (result.hasErrors()) {
            return 1;
        }
        SlbcModule module = result.module();
        if (jvm) {
            if (module.unitKind() == SlbcModule.UnitKind.LIBRARY) {
                err.println("slc: " + file + " is a library; --target jvm needs a strategy or indicator to run");
                return 1;
            }
            Path target = output != null ? output : defaultOutput(file, ".jar");
            String className = JvmCodeGenerator.classNameFor(file);
            JarPackager.write(target, className, JvmCodeGenerator.generate(module, className), VERSION);
            out.printf("Wrote %s (main class %s). Run with: java -jar %s%n", target, className, target);
        } else {
            Path target = output != null ? output : defaultOutput(file, ".slbc");
            try (OutputStream stream = Files.newOutputStream(target)) {
                SlbcWriter.write(module, stream);
            }
            out.printf("Wrote %s (%d chunks, %d constants, %d bytes)%n", target, module.chunks().size(),
                    module.constants().size(), Files.size(target));
        }
        if (disasm) {
            out.print(Disassembler.disassemble(module));
        }
        return 0;
    }

    private int disasm(Path file) throws IOException {
        if (file.toString().endsWith(".slbc")) {
            try (InputStream stream = Files.newInputStream(file)) {
                out.print(Disassembler.disassemble(SlbcReader.read(stream)));
            }
            return 0;
        }
        CompilationResult result = compileFile(file);
        if (result.hasErrors()) {
            report(file, result);
            return 1;
        }
        out.print(Disassembler.disassemble(result.module()));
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

    private static Path defaultOutput(Path file, String extension) {
        String name = file.getFileName().toString();
        String base = name.endsWith(".sl") ? name.substring(0, name.length() - 3) : name;
        return file.resolveSibling(base + extension);
    }

    private int usageError(String message) {
        err.println("slc: " + message);
        err.print(USAGE);
        return 2;
    }
}
