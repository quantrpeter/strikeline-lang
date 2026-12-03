# StrikeLine Compiler (`slc`)

The reference compiler and JVM runtime for **StrikeLine Language™ (`.sl`)**. It checks `.sl` source for errors and lookahead bias, infers how many warmup bars a strategy needs, and compiles to either:

- **`.slbc`**: portable StrikeLine bytecode, or
- **an executable JVM jar**: runs with plain `java -jar`, including bar-replay backtests.

See the [language design](../README.md) for the full specification.

## Requirements

- Java 25+ (the JVM backend uses the JDK ClassFile API)
- Maven 3.9+

## Build

```bash
mvn package          # generates the ANTLR parser, runs the tests, builds target/slc.jar
./slc --version
```

`./slc` is a small launcher for `java -jar target/slc.jar`.

If the build or `slc` fails with `ClassFormatError`, an IDE was probably compiling into `target/` at the same time as Maven. Run `mvn clean package` again.

## Quick Start

```bash
# Check for errors
./slc check examples/*.sl

# Compile to an executable jar and run it
./slc compile --target jvm examples/PrintOneToTen.sl
java -jar examples/PrintOneToTen.jar                 # prints 1 to 10

# Backtest a strategy on bar data
./slc compile --target jvm examples/MA_Crossover.sl
java -jar examples/MA_Crossover.jar --bars examples/data/sample_bars.csv

# Compile to StrikeLine bytecode and inspect it
./slc compile examples/Breakout.sl -o out.slbc
./slc disasm out.slbc
```

## `slc` Commands

| Command | Description |
| --- | --- |
| `slc check <file.sl>...` | Parse and analyze; print diagnostics |
| `slc compile <file.sl> [-o out]` | Compile to `<file>.slbc` (default) or `<file>.jar` with `--target jvm` |
| `slc disasm <file.slbc \| file.sl>` | Print a human-readable bytecode listing |

| Option | Description |
| --- | --- |
| `-t, --target <slbc\|jvm>` | Output format for `compile` |
| `-o, --output <path>` | Output file |
| `--disasm` | Also print the bytecode listing after `compile` |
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

A jar built with `--target jvm` contains the strategy class plus the StrikeLine runtime:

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
| [`kalman_filter.sl`](examples/kalman_filter.sl) | library: compiles to `.slbc`; `--target jvm` is rejected because there is nothing to run |

## How It Works

```text
.sl ─► ANTLR parser ─► SemanticAnalyzer ─► WarmupAnalyzer ─► CodeGenerator ─► .slbc
                                                                 │
                                                                 ▼
                                    JvmCodeGenerator ─► Strategy.class + runtime ─► Strategy.jar
```

- Each `.slbc` chunk (expression initializer, function or event handler) becomes a static JVM method `chunk$N(StrategyContext, Object...)`.
- The StrikeLine operand stack maps 1:1 onto the JVM operand stack, and all values are `Object`s.
- Operators call `ai.strikeline.runtime.Rt`. Calls and array/object/struct literals use `invokedynamic`, which gives each call site its own indicator state.
- The `.slbc` module is embedded in the class, so the runtime can read the `input`/`series`/`state`/event tables.
- The class has a `main` method, plus `run(String[] args, PrintStream out, PrintStream err)` for embedding in other Java programs.

## Project Layout

| Path | Responsibility |
| --- | --- |
| `src/main/antlr4/ai/strikeline/compiler/parser/StrikeLine.g4` | Grammar (lexer + parser) |
| `src/main/java/ai/strikeline/compiler/sema/` | Name resolution, safety checks, warmup inference |
| `src/main/java/ai/strikeline/compiler/codegen/` | Lowers the analyzed tree to `.slbc` chunks |
| `src/main/java/ai/strikeline/compiler/bytecode/` | `.slbc` model, writer/reader, opcodes, disassembler |
| `src/main/java/ai/strikeline/compiler/jvm/` | `.slbc` → JVM class file, executable jar packaging |
| `src/main/java/ai/strikeline/runtime/` | JVM runtime: values, operators, built-ins, indicators, paper broker, bar replay |
| `src/main/java/ai/strikeline/compiler/Slc.java` | Command-line interface |
| `src/test/java/` | JUnit tests (analyzer, warmup, codegen, JVM runtime, CLI, every example) |
| `examples/` | Example strategies and sample bar data |

## Tests

```bash
mvn test
```

The suite compiles every file in `examples/`, round-trips its `.slbc`, and loads the generated JVM class so the JVM verifies the bytecode. It also runs compiled strategies in-process and runs a real `java -jar` on the packaged `PrintOneToTen.jar`.
