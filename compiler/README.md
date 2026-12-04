# StrikeLine Compiler (`slc`)

The reference compiler and JVM runtime for **StrikeLine Language™ (`.sl`)**. It checks `.sl` source for errors and lookahead bias, infers how many warmup bars a strategy needs, and compiles the strategy to **JVM bytecode**, packaged as an executable jar that runs with plain `java -jar`, including bar-replay backtests.

See the [language design](../README.md) for the full specification.

## Requirements

- Java 25+ (the JVM backend uses the JDK ClassFile API)
- Maven 3.9+

## Build

```bash
mvn package          # generates the ANTLR parser, runs the tests, builds target/slc.jar
./slc.sh --version
```

`./slc.sh` is a small launcher for `java -jar target/slc.jar`.

If the build or `slc` fails with `ClassFormatError`, an IDE was probably compiling into `target/` at the same time as Maven. Run `mvn clean package` again.

## Quick Start

```bash
# Check for errors
./slc.sh check examples/*.sl

# Compile to an executable jar and run it
./slc.sh compile examples/PrintOneToTen.sl             # writes examples/PrintOneToTen.jar
java -jar examples/PrintOneToTen.jar                 # prints 1 to 10

# Backtest a strategy on bar data
./slc.sh compile examples/MA_Crossover.sl
java -jar examples/MA_Crossover.jar --bars examples/data/sample_bars.csv

# Inspect the generated JVM bytecode
javap -c -p -cp examples/MA_Crossover.jar MA_Crossover
```

## `slc` Commands

| Command | Description |
| --- | --- |
| `slc check <file.sl>...` | Parse and analyze; print diagnostics |
| `slc compile <file.sl> [-o out.jar]` | Compile to an executable jar (default: `<file>.jar`) |

| Option | Description |
| --- | --- |
| `-o, --output <path>` | Output jar |
| `-q, --quiet` | Hide info diagnostics (such as the inferred warmup) |

Exit codes: `0` success, `1` compilation errors, `2` usage or I/O error.

Diagnostics show the location, a stable code and a caret under the offending source:

```text
bad.sl:7:19: error[E0401]: Non-causal negative series offset -1: 'close[-1]' would read future bars (offsets must be >= 0)
        if (close[-1] > ma) { buy(qty: 1); }
                  ^
```

The diagnostic codes are listed in [§14 of the design doc](../README.md#14-compiler-implementation-slc).

## Running Compiled Strategies

A jar built by `slc compile` contains the strategy class plus the StrikeLine runtime:

```bash
java -jar MA_Crossover.jar [--bars <file.csv>] [--input name=value]... [--symbol SYM]
```

| Option | Description |
| --- | --- |
| `--bars <file.csv>` | Replay OHLCV bars |
| `--input name=value` | Override an `input` (repeatable); checked against its `[min, max]` |
| `--symbol SYM` | Symbol the bars belong to (default: the strategy's first symbol) |
| `-h, --help` | Show help |

Exit codes: `0` success, `1` runtime error, `2` usage error (bad option, unknown input, unreadable bar file).

### Lifecycle

1. Evaluate `const` values, header parameters (`capital`, `symbols`, …), `input` values and `state` values.
2. Call `onInit()`.
3. For each bar:
   - check stop-loss and take-profit levels on open tickets;
   - recompute every `var` series;
   - once the inferred warmup is reached, call `onBar()` then `onTick()`.

   Each fill is delivered to `onOrderUpdate(OrderEvent ev)`.
4. Call `onExit()` and print a trade summary.

### Bar CSV Format

```csv
time,open,high,low,close,volume
2026-01-05T14:30:00Z,100.00,100.11,99.97,100.10,1000
2026-01-05T15:30:00Z,100.10,100.95,99.73,100.89,1037
```

- Required columns: `time` (or `timestamp`/`date`), `open`, `high`, `low`, `close`. Optional: `volume`, `vwap`.
- `time` can be an ISO date or date-time (UTC unless an offset is given) or epoch seconds/milliseconds. Rows must be in ascending order.
- Lines starting with `#` are comments.

[`examples/data/sample_bars.csv`](examples/data/sample_bars.csv) is **synthetic** demo data (a sine wave plus noise), not market prices.

### Runtime Semantics

- `null` is **na**. It propagates through arithmetic, compares as `false`, and division by zero also gives na.
- `int / int` stays `int` when the division is exact; otherwise it gives a `double`. Mixing a `decimal` with a `double` gives a `double`.
- `const`, `input` and `state` values are converted to their declared type. Assigning an incompatible value is a runtime error.
- Series indexing reads history (`close[1]` is the previous bar); arithmetic uses the current value.
- Paper broker:
  - every `buy`/`sell` opens its own ticket, filled at the bar close;
  - `stopLossPips`/`takeProfitPips` use 1 pip = 0.01;
  - if a bar touches both the stop and the target, the stop is assumed to fill first.

### Supported Built-ins

| Area | Names |
| --- | --- |
| Output | `print`, `alert` |
| Maths | `abs`, `min`, `max`, `floor`, `ceil`, `round`, `sqrt`, `log`, `exp`, `pow`, `sign`, `clamp`, `nz`, `isNaN`, `roundToStep`, `now` |
| Conversions | `int`, `double`, `decimal`, `bool`, `string` |
| Bar series | `open`, `high`, `low`, `close`, `volume`, `vwap`, `hl2`, `hlc3`, `ohlc4`, `barTime` (`bid`/`ask`/`last`/`mid` = close in bar replay) |
| Indicators | `SMA`, `EMA`, `WMA`, `RSI`, `ATR`, `Highest`, `Lowest`, `StdDev`, `stddev`, `variance`, `zscore`, `crossOver`, `crossUnder` |
| Orders | `buy`, `sell`, `closePosition`, `closeAll`, `flattenAll`, `openOrders`, `positionQty`, `positionSide`, `position`, `submitOrder` (`MARKET` only) |
| Constants | `BUY`, `SELL`, `LONG`, `SHORT`, `FLAT`, `MARKET`, `LIMIT`, …, timeframes `M1` … `MN1` |

`EMA`, `RSI` and `ATR` keep state per call site. Bars a call site did not see (for example, the first call after warmup) are replayed from the source series' history.

### Not Yet Supported

The compiler accepts these, but the JVM runtime stops with `… is not supported by the JVM runtime yet` or prints a warning:

- multi-symbol data (`barSeries`) and trading more than one symbol in a run
- options (`optionChain`, `submitCombo`), and `LIMIT`/`STOP`/bracket orders
- `session`, `perp`, `instrument`, `std::ml` (ONNX), and `extern "C"`/`extern "python"` FFI
- `onSchedule`, `onOrderBook`, `onContractRoll` and other handlers with parameters (except `onOrderUpdate`)
- `risk { … }` limits: they are evaluated but **not enforced** (a warning is printed)

## Examples

| File | Runs on the JVM runtime |
| --- | --- |
| [`PrintOneToTen.sl`](examples/PrintOneToTen.sl) | ✓ prints 1 to 10 |
| [`MA_Crossover.sl`](examples/MA_Crossover.sl), [`Breakout.sl`](examples/Breakout.sl), [`MeanReversion.sl`](examples/MeanReversion.sl), [`GridTrader.sl`](examples/GridTrader.sl) | ✓ StrikeLine Studio strategies (need `--bars`) |
| [`IronCondor_SPY.sl`](examples/IronCondor_SPY.sl) | runs, but its `onSchedule` handler is skipped |
| [`Multi_TF_Trend.sl`](examples/Multi_TF_Trend.sl), [`Pairs_StatArb.sl`](examples/Pairs_StatArb.sl), [`Rust_FFI_StatArb.sl`](examples/Rust_FFI_StatArb.sl), [`Crypto_Perp_Microstructure.sl`](examples/Crypto_Perp_Microstructure.sl) | compile only (need multi-symbol data, FFI or ONNX) |
| [`kalman_filter.sl`](examples/kalman_filter.sl) | library: passes `slc check`; `slc compile` rejects it because there is nothing to run |

## How It Works

This section follows `./slc.sh compile examples/PrintOneToTen.sl` from the command line to the finished jar. Every box and arrow names the actual class and method that runs.

### Architecture

The compiler is a pipeline of five stages. Each stage reads the previous stage's output, and every stage reports problems to one shared `DiagnosticCollector`.

```mermaid
flowchart TD
    CLI["<b>Slc</b> (CLI)<br/>main → run → compile → compileFile"]
    SRC[/"PrintOneToTen.sl<br/>(source text)"/]

    subgraph SLC["StrikeLineCompiler.compile(source, sourceName, className)"]
        direction TB
        P["<b>1. Parse</b><br/>StrikeLineLexer → CommonTokenStream<br/>→ StrikeLineParser.program()"]
        A["<b>2. Analyze</b><br/>SemanticAnalyzer.analyze(tree)"]
        W["<b>3. Infer warmup</b><br/>WarmupAnalyzer.analyze()"]
        G["<b>4. Generate JVM class</b><br/>JvmCodeGenerator.generate(...)"]
        P -- "ProgramContext<br/>(parse tree)" --> A
        A -- "AnalysisResult<br/>(symbols, slots, frame sizes)" --> W
        W -- "WarmupAnalyzer.Result<br/>(bars of history)" --> G
    end

    D[("DiagnosticCollector<br/>errors · warnings · info")]
    R["CompilationResult<br/>className · classFile bytes · diagnostics"]
    REP["Slc.report()<br/>prints diagnostics with a caret"]
    J["<b>5. Package</b><br/>JarPackager.write()"]
    RT[("ai/strikeline/runtime/*.class<br/>(copied from slc.jar)")]
    OUT[/"PrintOneToTen.jar<br/>Main-Class: PrintOneToTen"/]

    CLI --> SRC --> P
    P -. "E0001 syntax errors" .-> D
    A -. "E01xx–E07xx" .-> D
    W -. "W0403, I0001" .-> D
    G --> R
    D --> R
    R --> REP
    REP -- "no errors and not a library" --> J
    RT --> J
    J --> OUT
```

### Call Sequence

The order of the method calls, including where compilation stops early:

```mermaid
sequenceDiagram
    autonumber
    actor U as User
    participant S as Slc
    participant C as StrikeLineCompiler
    participant D as DiagnosticCollector
    participant P as StrikeLineLexer/Parser
    participant A as SemanticAnalyzer
    participant W as WarmupAnalyzer
    participant G as JvmCodeGenerator
    participant J as JarPackager

    U->>S: ./slc.sh compile PrintOneToTen.sl
    S->>S: main(args) → run(args) → compile(file, output)
    S->>S: compileFile(file): Files.readString
    S->>C: compile(source, "examples/PrintOneToTen.sl")
    C->>G: classNameFor(sourceName) → "PrintOneToTen"
    C->>D: new DiagnosticCollector(sourceName)
    C->>P: lexer + parser with D as error listener
    P-->>C: program() → ProgramContext
    alt syntax errors
        C-->>S: failed(): CompilationResult without classFile
    end
    C->>A: analyze(tree)
    A->>A: declare pass, then check pass (scopes, slots, safety rules)
    A-->>C: AnalysisResult
    alt semantic errors
        C-->>S: failed(): CompilationResult without classFile
    end
    C->>W: analyze()
    W-->>C: Result(warmupBars, maxWarmupBars, seriesBars)
    C->>D: info(I0001, "Inferred warmup: 0 bars")
    C->>G: generate(analysis, warmup, sourceName, "PrintOneToTen")
    G->>G: describeModule() → ClassFile.of().build(...)
    G-->>C: byte[] class file
    C-->>S: CompilationResult
    S->>S: report(file, result): print diagnostics
    alt errors, or source is a library
        S-->>U: exit 1
    else
        S->>J: write(PrintOneToTen.jar, className, classFile, VERSION)
        J->>J: runtimeClasses(): copy ai/strikeline/runtime/*.class
        S-->>U: "Wrote PrintOneToTen.jar", exit 0
    end
```

### Compile States and Exit Codes

```mermaid
stateDiagram-v2
    [*] --> ParsingArgs: Slc.run(args)
    ParsingArgs --> UsageError: unknown option / no input file
    ParsingArgs --> Reading: compile file.sl
    Reading --> IoError: file missing or unreadable
    Reading --> Parsing
    Parsing --> Failed: syntax error (E0001)
    Parsing --> Analyzing
    Analyzing --> Failed: semantic error (E01xx–E07xx)
    Analyzing --> InferringWarmup
    InferringWarmup --> Generating: warnings/info never stop compilation
    Generating --> Reporting
    Reporting --> Failed: source is a library
    Reporting --> Packaging
    Packaging --> IoError: cannot write jar
    Packaging --> Done
    Failed --> [*]: exit 1
    UsageError --> [*]: exit 2
    IoError --> [*]: exit 2
    Done --> [*]: exit 0
```

`slc check` takes the same path through `compileFile` and `report`, then stops: it builds the class in memory but never writes a jar.

### Stage by Stage

#### 1. Parse: text → parse tree

| | |
| --- | --- |
| **Code** | `StrikeLineCompiler.compile` creates `StrikeLineLexer` and `StrikeLineParser`, both generated by ANTLR from [`StrikeLine.g4`](src/main/antlr4/ai/strikeline/compiler/parser/StrikeLine.g4) during `mvn generate-sources`, and calls `parser.program()` |
| **Input** | Source text |
| **Output** | `ProgramContext`: the root of the parse tree |
| **Errors** | Both the lexer and the parser report to `DiagnosticCollector.syntaxError`, which records `E0001` with the line and column. Any error stops compilation here. |

The lexer turns characters into tokens: `strategy` → `STRATEGY`, `"Print 1 to 10"` → `STRING_LIT`, `1` → `INT_LIT`. It also recognises domain literals such as `@AAPL`, `100.25d`, `5m` and `2026-12-03T14:30:00Z`. The parser then builds the tree:

```text
program
└─ unitDecl  strategy "Print 1 to 10"
   └─ eventHandler  onInit()
      └─ block
         └─ forStmt
            ├─ forInit    localVarDeclNoSemi   int i = 1
            ├─ condition  relationalExpr       i <= 10
            ├─ forUpdate  assignment           i += 1
            └─ body       exprStmt → callExpr  print(i)
```

#### 2. Analyze: resolve names and enforce safety rules

| | |
| --- | --- |
| **Code** | `SemanticAnalyzer.analyze(ProgramContext)` |
| **Input** | Parse tree |
| **Output** | `AnalysisResult`: identifier → `Symbol`, each local's slot number, each method's frame size, the `const`/`input`/`var`/`state` slot tables, and lists of imports, structs, externs and functions |
| **Errors** | `E0101`–`E0701` (the [full list](../README.md#14-compiler-implementation-slc)). Any error stops compilation here. |

It makes two passes, so declarations can appear in any order:

1. **Declare.** Walks the top-level declarations: `declareImport` (and checks `std::` module names), `declareExterns`, `declareStruct`, `declareFunction` and `declareConst`. Then `checkUnitPresence` makes sure there is exactly one `strategy`/`indicator`, or a `library`.
2. **Check.** Runs `checkStruct`, `checkExterns` (the `#[deterministic]`/`#[impure]` rules) and `checkFunction`, then `checkUnit`:
   - It registers `const`, `input`, `var` and `state` members in slot tables (`declareSlot`). The slot number is what the generated code later uses to load the value.
   - It validates inputs with `checkInputMeta`, using `ConstEvaluator` to check `[min, max]` ranges, and risk limits with `checkRisk`.
   - It checks every event handler with `checkEvent`, then walks the body: `checkBlockBody` → `checkStatement` → `declareLocal` / `checkAssignment` / `checkExpr`.
   - `checkPrimary` resolves each identifier through nested `Scope`s. The outermost scope is `Builtins.prelude()`, which holds `close`, `SMA`, `buy`, `BUY` and the other built-ins. If a name is not found, it reports `E0301` with a "did you mean" suggestion.
   - `checkIndex` rejects negative series offsets (`close[-1]`, `E0401`), which would read future bars.

For the example: `onInit` is a known event handler. `int i` becomes a local in slot 0, so `onInit`'s frame size is 1. `print` resolves to a built-in function.

#### 3. Infer warmup: how many bars of history are needed

| | |
| --- | --- |
| **Code** | `WarmupAnalyzer.analyze()` → `compute(DEFAULT)` and `compute(MAX)` |
| **Input** | `AnalysisResult` |
| **Output** | `WarmupAnalyzer.Result(warmupBars, maxWarmupBars, seriesBars)` |
| **Diagnostics** | `W0403` when an indicator period is not a compile-time constant; `I0001` reports the result. These never stop compilation. |

`bars(expr)` walks each `var` initializer and every expression inside handlers and functions:

- `callBars` handles indicators: `SMA(close, 20)` needs 20 bars, and `RSI(x, 14)` needs 15.
- `indexBars` adds history offsets: `upper[1]` needs one bar more than `upper`.
- `seriesBars` follows references from one `var` to another.

Periods are folded with `ConstEvaluator`. `compute(DEFAULT)` uses the inputs' default values. `compute(MAX)` uses each input's declared `max`, which gives the most history an optimizer run could need. `PrintOneToTen` uses no indicators, so it needs **0 bars**. At run time the runtime does not call `onBar`/`onTick` until this many bars have been seen.

#### 4. Generate: parse tree → JVM class file

| | |
| --- | --- |
| **Code** | `JvmCodeGenerator.generate(...)` → `describeModule()` → `ClassFile.of().build(...)` (JDK ClassFile API) |
| **Input** | Parse tree, `AnalysisResult`, warmup |
| **Output** | `byte[]`: a verified Java 25 class file |

1. **`describeModule()` plans the class.** It does not emit code yet; it records two lists:
   - **Methods to generate (`MethodSpec`).** `expressionMethod` adds one for every header parameter, `const`, `input` (including `min`/`max` metadata), `var` and `state` initializer and risk limit. `describeEvent` adds one per event handler, and every `fn` gets one too. `unique()` keeps the names distinct and readable: `input$fastPeriod`, `series$upper`, `fn$annualize`, `onBar`, `onBar$2`.
   - **`$define` registrations (`define(...)`).** One `StrategyDefinition` call per entry, so the runtime knows which method evaluates what.
2. **`ClassFile.of().build(...)` writes the class:**
   - `main(String[])` and `run(String[], PrintStream, PrintStream)`, both calling `StrikeLineRuntime` with the class's own `MethodHandles.lookup()`;
   - `$define(StrategyDefinition)`, which replays the recorded registrations;
   - one `private static Object name(StrategyContext, Object...)` per `MethodSpec`. Its body is produced by `MethodEmitter`:
     - `block` → `statement` turns `if`/`while`/`for`/`for … in`/`break`/`continue` into JVM labels and jumps;
     - `expr` → `primary`/`call`/`binary`/`shortCircuit`/`load`/`literal` produce stack code. Locals map to JVM slot `n + 1`, because slot 0 holds `StrategyContext`.
     - Operators call `Rt.add`, `Rt.lt` and so on. `const`/`input`/`var`/`state` values are loaded through `StrategyContext`. Calls and array/object/struct literals use `invokedynamic` (`indy`).
   - The ClassFile API computes the stack maps and stack sizes the JVM verifier requires.

The resulting `$define` for the example:

```text
aload_0; ldc "strategy"; ldc "Print 1 to 10"; iconst_0; iconst_0
invokevirtual StrategyDefinition.unit(String, String, int, int)
aload_0; ldc "onInit"; ldc "onInit"; iconst_0; aconst_null
invokevirtual StrategyDefinition.event(String, String, int, String)
return
```

And the generated `onInit`, with the `for` loop compiled to JVM jumps:

```text
 0: aconst_null; astore_1                         // locals start as na
 2: lconst_1; Long.valueOf; astore_1              // int i = 1
 7: aload_1; ldc2_w 10; Long.valueOf; Rt.le       // i <= 10
17: Rt.truthy; ifeq 48                            //   false → leave loop
23: aload_0; ldc "print"; StrategyContext.global  // look up print
29: aload_1; invokedynamic call(Object, Object)   // print(i)
35: pop
36: aload_1; lconst_1; Long.valueOf; Rt.add; astore_1  // i += 1
45: goto 7
48: aconst_null; areturn
```

View the full listing with `javap -c -p -cp examples/PrintOneToTen.jar PrintOneToTen`.

#### 5. Package: class file → executable jar

| | |
| --- | --- |
| **Code** | `Slc.report()` prints diagnostics, then `JarPackager.write(target, className, classBytes, VERSION)` |
| **Input** | `CompilationResult` |
| **Output** | `PrintOneToTen.jar`: the manifest, `PrintOneToTen.class` and the 38 runtime classes (40 entries in total) |
| **Errors** | A `library` exits with 1 because there is nothing to run. A jar that cannot be written exits with 2. |

`runtimeClasses()` finds the runtime through `StrikeLineRuntime`'s code source (`slc.jar`, or `target/classes` when running from the IDE) and copies every `ai/strikeline/runtime/*.class`. The manifest's `Main-Class` is the strategy class, so `java -jar PrintOneToTen.jar` calls the generated `main`, which hands control to `StrikeLineRuntime` (see [Lifecycle](#lifecycle)).

## Project Layout

| Path | Responsibility |
| --- | --- |
| `src/main/antlr4/ai/strikeline/compiler/parser/StrikeLine.g4` | Grammar (lexer + parser) |
| `src/main/java/ai/strikeline/compiler/sema/` | Name resolution, safety checks, warmup inference |
| `src/main/java/ai/strikeline/compiler/codegen/` | JVM class generation and executable jar packaging |
| `src/main/java/ai/strikeline/runtime/` | JVM runtime: values, operators, built-ins, indicators, paper broker, bar replay |
| `src/main/java/ai/strikeline/compiler/Slc.java` | Command-line interface |
| `src/test/java/` | JUnit tests (analyzer, warmup, JVM runtime, CLI, every example) |
| `examples/` | Example strategies and sample bar data |

## Tests

```bash
mvn test
```

The suite compiles every file in `examples/` and loads the generated class so the JVM verifies its bytecode. It also runs compiled strategies in-process and runs a real `java -jar` on the packaged `PrintOneToTen.jar`.
