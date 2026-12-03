![](/image/logo.png)

# StrikeLine Language

**StrikeLine Language™ (`.sl`)** is a statically typed, domain-specific programming language (DSL) engineered for quantitative research, backtesting, parameter optimization, and low-latency live execution across **Equities, Options, Futures, FX, and Crypto**.

StrikeLine compiles `.sl` source files to portable **StrikeLine Bytecode (`.slbc`)** executed by a deterministic virtual machine, with an optional **Rust/LLVM JIT backend** for high-throughput walk-forward optimization and tick-level execution. A single `.sl` file runs unmodified across historical tick/bar replay, paper trading, and live broker routing.

---

## Table of Contents

1. [Motivation & Design Goals](#1-motivation--design-goals)
2. [Pros & Cons (Trade-Off Analysis)](#2-pros--cons-trade-off-analysis)
3. [Comparison with Existing Languages](#3-comparison-with-existing-languages)
4. [Language Fundamentals & Type System](#4-language-fundamentals--type-system)
5. [Time-Series Semantics & Lookahead Safety](#5-time-series-semantics--lookahead-safety)
6. [Multi-Asset Domain Model (Equities, Options, Futures, FX, Crypto)](#6-multi-asset-domain-model-equities-options-futures-fx-crypto)
7. [Syntax Specification](#7-syntax-specification)
8. [Execution, Orders & Risk Guardrails](#8-execution-orders--risk-guardrails)
9. [Modules, Standard Library & External Library Calling (FFI)](#9-modules-standard-library--external-library-calling-ffi)
10. [Compiler, Bytecode VM & JIT Architecture](#10-compiler-bytecode-vm--jit-architecture)
11. [Complete Multi-Asset Strategy Examples](#11-complete-multi-asset-strategy-examples)
12. [Formal Grammar Summary (EBNF)](#12-formal-grammar-summary-ebnf)
13. [Tooling & Implementation Roadmap](#13-tooling--implementation-roadmap)
14. [Compiler Implementation (`slc`)](#14-compiler-implementation-slc)

---

## 1. Motivation & Design Goals

Algorithmic traders currently face a painful split-brain problem:

- **Charting DSLs (e.g., Pine Script)** make indicator math concise, but lack direct broker order-book execution, multi-leg options modeling, portfolio-level state, and native library extensibility.
- **Legacy retail trading languages (e.g., MQL4/5, EasyLanguage)** couple execution to dated imperative APIs, weak type systems, and single-asset assumptions (FX lots/pips or single-chart bars).
- **General-purpose stacks (Python, C++, Rust)** offer unlimited libraries, but suffer from **backtest-to-live divergence** (vectorized Pandas research rewritten into event-driven production code), accidental **lookahead bias**, floating-point rounding bugs in monetary math, and runtime latency/GIL bottlenecks in Python.

### Core Design Principles

1. **Zero Backtest-to-Live Divergence**: One `.sl` artifact compiles once and runs identically against historical ticks/bars, simulated exchange matching, paper accounts, and live brokers.
2. **Compile-Time Lookahead Prevention**: Time-series indexing (`close[1]`) only permits causal access (`offset >= 0`). Future indexing (`close[-1]`) is rejected at compile time.
3. **First-Class Multi-Asset Primitives**: Native types and execution semantics for **Equities/ETFs**, **Options** (chains, Greeks, multi-leg combos, assignment/expiry), **Futures** (multipliers, tick sizes, roll schedules), **FX** (pips, base/quote conversion), and **Crypto** (24/7 sessions, fractional sizing, funding rates, order-book depth).
4. **Monetary Precision + Fast Math**: 128-bit fixed-point `decimal` for prices, quantities, fees, and cash balances alongside SIMD-friendly `double` (`f64`) ring buffers for rolling indicators.
5. **Declarative Optimizer Metadata**: Strategy `input` parameters carry static type, range, and step constraints directly in code so grid, Bayesian, and genetic optimizers require zero glue scripts.
6. **Practical Interoperability**: Clean module system plus deterministic C/Rust ABI FFI, native ONNX ML inference, and a research-mode Python bridge.

---

## 2. Pros & Cons (Trade-Off Analysis)

### Pros

| Advantage | Why It Matters in Trading |
| --- | --- |
| **Deterministic Event-Driven Semantics** | Identical inputs + market feed log = bit-for-bit identical signals and orders across backtest, paper, and live environments. |
| **No Lookahead Bias by Construction** | `series<T>` causal indexing prevents subtle future-data leaks common in DataFrame/array research scripts. |
| **Zero-GC Hot Path** | Time-series data is stored in pre-allocated circular ring buffers (`Struct-of-Arrays`). `onTick()` and `onBar()` run with zero heap allocations. |
| **Multi-Asset Native** | Built-in awareness of trading sessions, contract multipliers, option chains/Greeks, FX pip math, and fractional crypto quantities without third-party wrappers. |
| **Built-In Pre-Trade Risk Engine** | `risk { ... }` blocks compile into runtime kill-switches (max daily loss, max drawdown, fat-finger notional limits) enforced *before* orders leave the VM. |
| **Sub-Microsecond Optimization via JIT** | Bytecode compiles rapidly (~ms) for interactive studio iteration, while the LLVM/Cranelift JIT compiles hot parameter sweeps to native machine code across CPU cores. |
| **Ergonomic Domain Conciseness** | A complete, risk-guarded crossover or option-spread strategy takes 25–50 lines instead of 400+ lines of boilerplate broker/event plumbing. |

### Cons & Mitigations

| Limitation / Risk | Impact | Architectural Mitigation |
| --- | --- | --- |
| **Smaller Ecosystem vs. Python/C++** | Users cannot `pip install` arbitrary data-science packages directly inside pure `.sl` code. | Ship a rich `std::*` quant library, native **ONNX runtime** (`std::ml`) for trained PyTorch/XGBoost models, **C/Rust FFI**, and an IPC **Python bridge** for research/slow-path signals. |
| **New Language & Toolchain Burden** | Maintaining a custom compiler, VM, formatter, debugger, and LSP requires sustained engineering investment. | Keep core grammar small and C/TypeScript-familiar; build compiler in Rust using modular passes (`slc`, `slvm`, `sl-lsp`). |
| **FFI Can Break Determinism / Sandbox** | Calling an external C/Python function that reads wall-clock time, network, or global state can make backtests non-reproducible. | Require explicit `#[impure]` annotations on non-deterministic FFI imports; sandbox pure cloud/marketplace builds with capability flags (`--deny-impure-ffi`). |
| **Not a General-Purpose Application Language** | Poor fit for building web servers, UIs, or arbitrary file/database ETL pipelines. | Keep scope strictly focused on market data ingestion, signal computation, portfolio construction, and execution; embed VM inside host platforms (e.g., StrikeLine Studio). |
| **Ring-Buffer Window Sizing** | Unbounded historical lookbacks (`close[n]` where `n` is dynamic and huge) conflict with fixed-memory circular buffers. | Static lookback inference computes buffer sizes at compile time, with explicit `#[max_bars_back(5000)]` overrides when dynamic indices are used. |

---

## 3. Comparison with Existing Languages

| Capability | StrikeLine (`.sl`) | Pine Script | MQL5 | Python (`backtrader` / `nautilus`) | C++ / Rust Custom |
| --- | --- | --- | --- | --- | --- |
| **Causal `series<T>` syntax** | Native (`close[1]`) | Native | Manual arrays | Error-prone (`iloc[-2]`) | Manual |
| **Direct live broker execution** | Native | Webhook only | Native (MT5 brokers) | Via adapter code | Manual |
| **Equities + Options + Futures + FX + Crypto** | First-class v1 | Limited (no multi-leg execution) | FX/CFDcentric | Library-dependent | Manual |
| **Fixed-point `decimal` money math** | Built-in (`100.25d`) | Float only | Float (`double`) | Slow (`Decimal`) | External crate/lib |
| **External library calling (FFI / ML)** | C/Rust ABI + ONNX + Python RPC | None | DLL imports (Windows) | Native ecosystem | Native ecosystem |
| **Compile-time lookahead checks** | Yes | Partial | No | No | No |
| **Execution latency (`onTick`)** | ~1–10 µs (VM) / <1 µs (JIT) | Cloud-throttled | ~5–20 µs | ~50–500 µs | <0.5 µs |

---

## 4. Language Fundamentals & Type System

StrikeLine uses **static typing with local type inference**. Declarations inside `strategy`, `indicator`, and `library` blocks are checked at compile time.

### 4.1 Scalar Primitive Types

| Type | Representation | Example Literal | Intended Use |
| --- | --- | --- | --- |
| `int` | 64-bit signed integer (`i64`) | `14`, `1_000` | Periods, bar counts, share counts, contract counts |
| `double` | 64-bit IEEE-754 float (`f64`) | `2.5`, `1e-4` | Statistical math, indicators, volatility, Greeks |
| `decimal` | 128-bit fixed-point (scale 12) | `185.42d`, `0.0001d` | Exact prices, cash, PnL, crypto fractional qty, fees |
| `bool` | Boolean | `true`, `false` | Signal conditions, flags |
| `string` | UTF-8 immutable string | `"AAPL"`, `"MA Crossover"` | Tags, logs, symbol identifiers |
| `timestamp` | UTC nanoseconds since epoch | `2026-12-03T14:30:00Z` | Event timestamps, option expiries |
| `duration` | Signed nanosecond span | `500ms`, `1m`, `4h`, `1d`, `30d` | Timeframes, order timeouts, holding periods |

> **`d` suffix rule:** an integral literal with a `d` suffix (`1d`, `30d`, `50_000d`) is lexed as a `decimal` literal that implicitly converts to a day-based `duration`/timeframe wherever one is expected (e.g. `barSeries(@AAPL, 1d)`). Use `24h` when an unambiguous duration is required.

### 4.2 Domain & Collection Types

- **Market Identifiers**: `Symbol` (`@AAPL`, `@BTC/USDT`, `@ESZ26`, `@EUR/USD`), `Timeframe` (`1s`, `1m`, `5m`, `15m`, `1h` / `H1`, `4h` / `H4`, `1d` / `D1`, `1w` / `W1`).
- **Trading Enums**:
  - `Side`: `BUY`, `SELL`
  - `PositionSide`: `LONG`, `SHORT`, `FLAT`
  - `OrderType`: `MARKET`, `LIMIT`, `STOP`, `STOP_LIMIT`, `TRAILING_STOP`
  - `TimeInForce`: `DAY`, `GTC`, `IOC`, `FOK`, `EXT` (extended hours)
  - `OptionRight`: `CALL`, `PUT`
- **Collections**:
  - `series<T>`: Time-indexed circular stream updated every bar/tick (`series<double>`, `series<decimal>`, `series<bool>`).
  - `array<T>`: Fixed/growable contiguous vector for cross-sectional ranking or basket weights.
  - `map<K, V>`: Deterministic insertion-ordered hash map (`map<Symbol, decimal>`).
  - `optional<T>` (`T?`): Explicit nullability (`decimal?`) with null-coalescing (`??`) and safe navigation (`?.`)—no `NullPointerException` during live trading.

### 4.3 Storage Qualifiers (`const`, `input`, `var`, `state`)

StrikeLine separates **compile-time constants**, **user/optimizer inputs**, **reactive series**, and **mutable execution state**:

```sl
const double TRADING_DAYS = 252.0;

// Exposed to StrikeLine Studio UI and parameter optimizer
input int     fastPeriod = 10   [min: 2, max: 100, step: 1, label: "Fast MA"];
input int     slowPeriod = 30   [min: 10, max: 300, step: 5, label: "Slow MA"];
input decimal riskPct    = 0.01d [min: 0.002d, max: 0.05d, step: 0.002d];

// Reactive series binding: automatically recomputed once per bar/update
var maFast = SMA(close, fastPeriod);
var maSlow = SMA(close, slowPeriod);

// Persistent mutable state across events (snapshotted for crash recovery)
state int     consecutiveLosses = 0;
state timestamp? lastEntryTime  = null;
```

---

## 5. Time-Series Semantics & Lookahead Safety

### 5.1 Built-In Bar & Tick Streams

Within any `strategy` or `indicator`, the primary instrument's streams are implicitly in scope:

- Bar series (`series<decimal>` / `series<double>`): `open`, `high`, `low`, `close`, `volume`, `vwap`, `tradeCount`
- Bar time (`series<timestamp>`): `barTime`, `barOpenTime`
- Quote/Tick scalars (updated on every tick): `bid`, `ask`, `bidSize`, `askSize`, `last`, `spread`, `mid`

### 5.2 Causal Historical Indexing

Series values use reverse-chronological bracket indexing:

```sl
var currentClose  = close;      // Equivalent to close[0]
var previousClose = close[1];   // Close 1 completed bar ago
var return5Bar    = (close[0] - close[5]) / close[5];
```

- **Compile-time lookahead check**: Any negative index (`close[-1]`) fails compilation with `E0401: Non-causal negative series offset`.
- **Warmup safety**: If an expression references `SMA(close, 200)` and `upper[1]`, the compiler statically computes the strategy's **minimum warmup period** (`201` bars) and suppresses `onBar()` order submission until all series contain valid non-NaN values.

---

## 6. Multi-Asset Domain Model (Equities, Options, Futures, FX, Crypto)

StrikeLine treats multi-asset mechanics as first-class language constructs rather than ad-hoc string conventions.

### 6.1 Instrument Metadata (`instrument`)

Every `Symbol` exposes strongly typed contract specifications:

```sl
decimal tickSz     = instrument(@ESZ26).tickSize;      // 0.25d
decimal multiplier = instrument(@ESZ26).multiplier;    // 50.0d ($50 per point)
string  quoteCcy   = instrument(@EUR/USD).quoteCurrency; // "USD"
bool    isOpen     = session.isMarketOpen(@AAPL);      // Respects NYSE regular/extended hours & holidays
```

### 6.2 Asset-Class Specific Primitives

1. **Equities & ETFs**:
   - Regular (`RTH`) vs. Extended Hours (`PRE`, `POST`, `OVERNIGHT`) session filters.
   - Split/dividend adjustment modes (`DataAdjustment.SPLIT_AND_DIVIDEND`, `RAW`), short-locate availability (`broker.shortableShares(@TSLA)`), and Reg-T / portfolio margin checks.
2. **Options (Single-Leg & Multi-Leg)**:
   - Native `optionChain(underlying)` queries with fluent filtering by DTE, delta, moneyness, liquidity, and open interest.
   - Built-in Greeks (`delta`, `gamma`, `theta`, `vega`, `rho`, `iv`) on every `OptionContract`.
   - Atomic multi-leg `ComboOrder` (`vertical`, `ironCondor`, `straddle`, `calendar`, custom legs) routed as a single spread limit price.
   - `onOptionAssignment()` and `onOptionExpiration()` lifecycle hooks.
3. **Futures**:
   - Continuous contract mapping (`futures.continuous(@ES, RollRule.VOLUME_CROSSOVER, BackAdjust.PANAMA)`) for clean multi-year indicator continuity while routing live orders to the active front-month contract (`@ESZ26`).
   - Initial/maintenance margin queries and `onContractRoll(oldSym, newSym)` event hook.
4. **Foreign Exchange (FX)**:
   - Native `pips` helper (`50.pips` resolves to `0.0050d` on `EUR/USD` and `0.50d` on `USD/JPY`).
   - Automatic PnL conversion from quote currency back to account base currency.
5. **Crypto (Spot & Perpetuals)**:
   - 24/7 bar alignment, fractional base/quote sizing (`qty = 0.025d` BTC or `notional = 5000d` USDT).
   - Perpetual swap primitives: `perp.fundingRate(@BTC-PERP)`, `perp.nextFundingTime(@BTC-PERP)`, `perp.markPrice(@BTC-PERP)`, maker/taker fee tiers, and `postOnly` limit flags.

---

## 7. Syntax Specification

StrikeLine keeps simple strategies concise (backward-compatible with StrikeLine Studio's `.sl` templates) while scaling cleanly to institutional multi-symbol systems.

### 7.1 Minimal Strategy (Studio Quick-Start Form)

```sl
// MA_Crossover.sl - StrikeLine Strategy
strategy "MA Crossover" {
    input int    fastPeriod     = 10;
    input int    slowPeriod     = 30;
    input double lotSize        = 10;
    input int    stopLossPips   = 50;
    input int    takeProfitPips = 100;

    var maFast = SMA(close, fastPeriod);
    var maSlow = SMA(close, slowPeriod);

    onTick() {
        if (crossOver(maFast, maSlow)) {
            closePosition(SELL);
            buy(lotSize, stopLossPips, takeProfitPips);
        } else if (crossUnder(maFast, maSlow)) {
            closePosition(BUY);
            sell(lotSize, stopLossPips, takeProfitPips);
        }
    }
}
```

### 7.2 Multi-Timeframe & Multi-Symbol Subscriptions

```sl
strategy "Multi-TF Trend" (timeframe = 5m, capital = 100_000d, currency = "USD") {
    // Subscribe to higher-timeframe bars without repainting (uses confirmed HTF bars by default)
    var dailyClose = barSeries(@AAPL, 1d).close;
    var dailySma   = SMA(dailyClose, 200);
    var vixClose   = barSeries(@VIX, 1h).close;

    onBar() {
        bool bullRegime = close > dailySma and vixClose < 25.0;
        if (bullRegime and RSI(close, 14) < 30.0) {
            buy(qty: 50);
        }
    }
}
```

### 7.3 Functions, Structs & Pattern Matching

```sl
struct Signal {
    Side    side;
    double  conviction;
    decimal stopPrice;
}

fn computeSignal(double fast, double slow, decimal atrVal) -> Signal? {
    if (fast > slow) {
        return Signal {
            side: BUY,
            conviction: (fast - slow) / slow,
            stopPrice: close - (atrVal * 2.0d),
        };
    }
    return null;
}
```

### 7.4 Event Lifecycle Hooks

| Event Handler | Trigger Condition | Typical Use |
| --- | --- | --- |
| `onInit()` | Once before market stream/replay begins | Load ML models, precompute universe, validate inputs |
| `onBar()` | Confirmed close of primary timeframe bar | Bar-driven signal evaluation & rebalancing |
| `onBar(Symbol s, Timeframe tf)` | Confirmed close of a subscribed secondary bar | Cross-asset / multi-timeframe triggers |
| `onTick()` | Every trade or top-of-book quote tick | Low-latency execution, trailing stops, market making |
| `onOrderBook(OrderBook l2)` | L2/L3 depth snapshot or delta update | Order-book imbalance, microstructure strategies |
| `onOrderUpdate(OrderEvent ev)` | Order accepted, partial fill, fill, cancel, reject | Execution state machines, hedge leg placement |
| `onSchedule(cronOrRule)` | Market-calendar-aware timer (`everyDay("15:55", tz: "America/New_York")`) | End-of-day flattening, periodic portfolio rebalance |
| `onContractRoll(Symbol from, Symbol to)` | Active futures contract roll threshold crossed | Migrate open futures exposure cleanly |
| `onOptionExpiration(OptionEvent ev)` | Option expiry or early exercise/assignment | Post-expiry delta adjustment |
| `onExit()` | Strategy stop or backtest completion | Custom summary metrics, clean resource release |

---

## 8. Execution, Orders & Risk Guardrails

### 8.1 Ergonomic Shorthands vs. Structured Order Builder

For rapid prototyping, StrikeLine provides concise order functions (`buy`, `sell`, `closePosition`, `closeAll`, `openOrders`). For advanced execution, `submitOrder` and `submitBracket` provide full broker control:

```sl
// Concise shorthand
buy(100, stopLossPips: 50, takeProfitPips: 100);

// Full structured bracket order
OrderTicket entry = submitBracket({
    symbol: @NVDA,
    side: BUY,
    qty: 100d,
    type: LIMIT,
    limitPrice: bid + 0.01d,
    tif: DAY,
    stopLoss: { type: STOP, stopPrice: bid - 2.50d },
    takeProfit: { type: LIMIT, limitPrice: bid + 6.00d },
    tag: "momentum-breakout",
});
```

### 8.2 Declarative Risk Block (`risk { ... }`)

Every strategy can declare a `risk` block compiled into an immutable **Runtime Risk Supervisor** that intercepts every order *before* submission:

```sl
risk {
    maxPositionNotional = 50_000d;      // Per-symbol exposure cap
    maxGrossExposure    = 2.0;          // Max 2x portfolio leverage
    maxOpenOrders       = 12;           // Prevent runaway order loops
    maxOrdersPerMinute  = 30;           // Broker rate-limit & loop guard
    maxDailyLoss        = 2_500d;       // Halts new entries & optionally flattens for the day
    maxDrawdownPct      = 0.12;         // 12% hard circuit breaker -> flattenAll() & halt
    allowExtendedHours  = false;
}
```

If a bug in `onTick()` attempts to submit 1,000 orders per second, `maxOrdersPerMinute` trips automatically, rejects excess orders, and emits a structured `RiskViolation` alert to the terminal.

---

## 9. Modules, Standard Library & External Library Calling (FFI)

A core design goal of StrikeLine is rich extensibility without sacrificing deterministic backtesting. StrikeLine supports **five tiers of library calling**:

### Tier 1: Built-In Standard Library (`std::*`)

Zero-overhead intrinsics implemented directly in Rust inside the StrikeLine runtime:

- `std::ta` — Technical Analysis (`SMA`, `EMA`, `WMA`, `VWAP`, `RSI`, `MACD`, `ATR`, `BollingerBands`, `Supertrend`, `Donchian`, `Ichimoku`, `Highest`, `Lowest`, `crossOver`, `crossUnder`). *(Core indicators like `SMA`, `EMA`, `RSI`, `Highest`, `Lowest`, `crossOver`, `crossUnder` are preluded into global scope for convenience.)*
- `std::stats` — Rolling `zscore`, `stddev`, `variance`, `correlation`, `covariance`, `olsBeta`, `halfLife`, `hurstExponent`, `adfStat`.
- `std::options` — `blackScholes`, `bjerksundStensland`, `impliedVol`, `delta`, `gamma`, `theta`, `vega`, `payoffAtExpiry`.
- `std::portfolio` — `equalWeight`, `inverseVolatility`, `hrpWeights` (Hierarchical Risk Parity), `kellyFraction`.
- `std::exec` — Child-order execution algorithms (`twap`, `vwapSlice`, `iceberg`, `pegToMid`).

```sl
import std::stats::{zscore, olsBeta};
import std::options::{impliedVol, blackScholes};
```

### Tier 2: Native StrikeLine Packages (`.sl` Libraries & `slpkg`)

Reusable indicators, risk modules, and execution filters written in `.sl` can be shared across files or installed via `slpkg` (`strikeline.toml`):

```sl
// libraries/kalman_filter.sl
library "quant/kalman"

export struct KalmanState {
    double estimate;
    double errorCov;
}

export fn updateKalman(KalmanState prev, double measurement, double q, double r) -> KalmanState {
    double predCov = prev.errorCov + q;
    double gain    = predCov / (predCov + r);
    return KalmanState {
        estimate: prev.estimate + gain * (measurement - prev.estimate),
        errorCov: (1.0 - gain) * predCov,
    };
}
```

Calling a `.sl` library from a strategy:

```sl
import "quant/kalman"::{KalmanState, updateKalman};
```

### Tier 3: Native C ABI / Rust / C++ FFI (`extern "C"`)

For proprietary C++, Rust, or Fortran numerical routines (e.g., custom convex optimizers, PDE solvers, SIMD order-book features), StrikeLine provides a zero-copy `extern "C"` Foreign Function Interface.

- `slice<double>` passes a read-only `{ const double* ptr, size_t len }` view directly into the ring buffer without copying.
- Functions must be annotated `#[deterministic]` (safe for parallel backtest/optimization) or `#[impure]` (restricted to research/live modes with explicit host capability `--allow-ffi=libalpha`).

```sl
// Bind to compiled Rust/C++ shared library (libeigen_alpha.dylib / .so / .dll)
#[link(library = "eigen_alpha")]
extern "C" {
    #[deterministic]
    fn fast_ou_halflife(spread: slice<double>, dt: double) -> double;

    #[deterministic]
    fn optimize_basket_qp(
        expected_returns: slice<double>,
        cov_matrix: slice<double>,
        n_assets: int,
        risk_aversion: double,
        out_weights: mut_slice<double>
    ) -> int;
}

strategy "Rust FFI StatArb" {
    var spread = log(close) - log(barSeries(@MSFT, 1m).close);

    onBar() {
        // Zero-copy view of the last 240 spread values passed directly to Rust/C
        double hl = fast_ou_halflife(spread.window(240), 1.0 / 390.0);
        if (hl > 1.0 and hl < 30.0) {
            // Trade mean-reverting regime
        }
    }
}
```

### Tier 4: Native ONNX Machine Learning Runtime (`std::ml`)

Instead of embedding a slow Python interpreter in the live trading loop, quantitative researchers train models in Python (`PyTorch`, `LightGBM`, `XGBoost`, `scikit-learn`), export them to `.onnx`, and execute deterministic, sub-millisecond inference natively inside the StrikeLine VM:

```sl
import std::ml;

strategy "ML Microstructure Alpha" {
    const ml::Model alphaNet = ml::load("models/lob_transformer_v2.onnx");

    onTick() {
        array<double> features = [
            (bidSize - askSize) / (bidSize + askSize),
            double(spread / mid),
            RSI(close, 14),
        ];
        double probUp = alphaNet.predictScalar(features);
        if (probUp > 0.68 and positionQty() == 0d) {
            buy(qty: 100d);
        }
    }
}
```

### Tier 5: Python & External Service Bridge (`extern "python"`)

During exploratory research or low-frequency rebalancing (e.g., daily NLP sentiment or `scipy`/`cvxpy` routines not yet ported to ONNX/Rust), StrikeLine can call Python modules over a persistent shared-memory Arrow/IPC worker pool:

```sl
#[impure, cache_replay = true]
extern "python" from "research.regime_hmm" {
    fn detect_regime(returns: slice<double>, n_states: int) -> int;
}
```

- When `cache_replay = true` is set, inputs and outputs can be content-addressed and cached so subsequent backtest optimization passes replay deterministically without re-invoking Python.
- Cloud/multi-tenant sandboxes disable `extern "C"` and `extern "python"` by default while keeping `std::*`, `.sl` packages, and verified `std::ml` ONNX models enabled.

---

## 10. Compiler, Bytecode VM & JIT Architecture

```text
  Source (.sl)  +  Imported Packages (strikeline.toml)
       │
       ▼
┌──────────────────────────────────────────────────────────┐
│  1. Frontend (slc-parser)                                │
│     Lexer  ──►  Recursive-Descent Parser  ──►  Typed AST │
└───────────────────────────┬──────────────────────────────┘
                            ▼
┌──────────────────────────────────────────────────────────┐
│  2. Static Semantic & Quant Safety Passes (slc-sema)     │
│     • Type checking & decimal/double coercion rules      │
│     • Causal series check (reject negative offsets)      │
│     • Static warmup & ring-buffer window size inference  │
│     • Indicator common-subexpression deduplication (CSE) │
└───────────────────────────┬──────────────────────────────┘
                            ▼
┌──────────────────────────────────────────────────────────┐
│  3. Portable Bytecode Artifact (.slbc)                   │
│     • Constant pool + Input schema (for UI / Optimizer)  │
│     • Series DAG table + Event handler bytecode blocks   │
└─────────────┬───────────────────────────────┬────────────┘
              │ (Interactive / Live)          │ (Grid / Genetic Sweeps)
              ▼                               ▼
┌──────────────────────────────┐ ┌─────────────────────────────────┐
│  4a. StrikeLine Register VM  │ │  4b. Rust / LLVM JIT Backend    │
│  • Fast startup (<2 ms)      │ │  • Compiles .slbc -> native     │
│  • Deterministic gas metering│ │    AVX2 / NEON machine code     │
│  • Time-travel debug hooks   │ │  • 10,000+ backtests/sec        │
└─────────────┬────────────────┘ └────────────────┬────────────────┘
              └─────────────────┬─────────────────┘
                                ▼
┌──────────────────────────────────────────────────────────────────┐
│  5. Unified Execution Host & Risk Supervisor                     │
│     • Pre-trade `risk {}` guardrails                             │
│     • Pluggable Venue Adapters:                                  │
│       [Historical Sim] [Paper Engine] [Alpaca] [IBKR] [Crypto]   │
└──────────────────────────────────────────────────────────────────┘
```

### Key Runtime Optimizations

1. **Automatic Indicator Deduplication (CSE)**: If a strategy calls `SMA(close, 20)` in three helper functions, the Series DAG pass hoists and computes it once per bar in $O(1)$ incremental time.
2. **Vectorized + Event-Driven Hybrid Optimizer**: Pure indicator DAG nodes shared across 5,000 parameter combinations are evaluated once in SIMD batches before running the lightweight per-parameter state machine.
3. **Deterministic State Snapshotting**: All `state` variables and open order trackers serialize to compact binary checkpoints, allowing live strategies to hot-restart after container deploys without losing position state.

---

## 11. Complete Multi-Asset Strategy Examples

### Example A: Equities & ETFs — Pairs Cointegration Mean Reversion

```sl
// Pairs_StatArb.sl — Market-neutral SPY / QQQ intraday stat-arb
import std::stats::{olsBeta, zscore};

strategy "Tech Index StatArb" (
    symbols   = [@QQQ, @SPY],
    timeframe = 5m,
    capital   = 250_000d
) {
    input int    lookback  = 120  [min: 40, max: 360, step: 20];
    input double entryZ    = 2.2  [min: 1.5, max: 3.5, step: 0.1];
    input double exitZ     = 0.3  [min: 0.0, max: 1.0, step: 0.1];
    input decimal legNotional = 50_000d;

    var qqq = double(barSeries(@QQQ, 5m).close);
    var spy = double(barSeries(@SPY, 5m).close);

    var hedgeRatio = olsBeta(qqq, spy, lookback);
    var spread     = qqq - hedgeRatio * spy;
    var z          = zscore(spread, lookback);

    risk {
        maxDailyLoss       = 3_000d;
        maxGrossExposure   = 1.5;
        allowExtendedHours = false;
    }

    onBar() {
        if (!session.isRegularHours(@QQQ)) {
            return;
        }

        decimal qqqQty = floor(legNotional / barSeries(@QQQ, 5m).close);
        decimal spyQty = floor((legNotional * decimal(hedgeRatio)) / barSeries(@SPY, 5m).close);

        if (positionSide(@QQQ) == FLAT) {
            if (z > entryZ) {
                // QQQ rich vs SPY: short QQQ, long SPY
                submitOrder({ symbol: @QQQ, side: SELL, qty: qqqQty, type: MARKET });
                submitOrder({ symbol: @SPY, side: BUY,  qty: spyQty, type: MARKET });
            } else if (z < -entryZ) {
                // QQQ cheap vs SPY: long QQQ, short SPY
                submitOrder({ symbol: @QQQ, side: BUY,  qty: qqqQty, type: MARKET });
                submitOrder({ symbol: @SPY, side: SELL, qty: spyQty, type: MARKET });
            }
        } else if (abs(z) <= exitZ) {
            closeAll();
        }
    }

    onSchedule(everyDay("15:58", tz: "America/New_York")) {
        closeAll(reason: "EOD flat");
    }
}
```

### Example B: Options — Delta-Targeted Short Iron Condor with Volatility Filter

```sl
// IronCondor_SPY.sl — Multi-leg options strategy using native chain & Greeks
import std::stats::percentileRank;

strategy "SPY IV Rank Iron Condor" (
    symbols   = [@SPY],
    timeframe = 1h,
    capital   = 100_000d
) {
    input int     targetDte     = 35   [min: 21, max: 60, step: 7];
    input double  shortDelta    = 0.16 [min: 0.10, max: 0.25, step: 0.02];
    input decimal wingWidth     = 5.0d;
    input double  minIvRank     = 55.0;
    input double  profitTakePct = 0.50;

    state ComboPosition? activeCondor = null;

    risk {
        maxDailyLoss     = 2_000d;
        maxDrawdownPct   = 0.10;
        maxOpenOrders    = 4;
    }

    onSchedule(everyDay("10:15", tz: "America/New_York")) {
        if (activeCondor != null) {
            if (activeCondor.unrealizedPct() >= profitTakePct or activeCondor.minDte() <= 7) {
                closeCombo(activeCondor);
                activeCondor = null;
            }
            return;
        }

        double ivRank = optionMetrics(@SPY).ivRank252;
        if (ivRank < minIvRank) {
            return;
        }

        var chain = optionChain(@SPY)
            .nearestExpiration(days: targetDte)
            .minOpenInterest(500);

        OptionContract? shortPut  = chain.puts().nearestAbsDelta(shortDelta);
        OptionContract? shortCall = chain.calls().nearestAbsDelta(shortDelta);

        if (shortPut == null or shortCall == null) {
            return;
        }

        OptionContract? longPut  = chain.puts().atStrike(shortPut.strike - wingWidth);
        OptionContract? longCall = chain.calls().atStrike(shortCall.strike + wingWidth);

        if (longPut != null and longCall != null) {
            decimal midCredit = (shortPut.mid + shortCall.mid) - (longPut.mid + longCall.mid);
            activeCondor = submitCombo({
                legs: [
                    { contract: longPut,   side: BUY,  ratio: 1 },
                    { contract: shortPut,  side: SELL, ratio: 1 },
                    { contract: shortCall, side: SELL, ratio: 1 },
                    { contract: longCall,  side: BUY,  ratio: 1 },
                ],
                qty: 2,
                type: LIMIT,
                netCredit: midCredit - 0.03d,
                tif: DAY,
            });
        }
    }
}
```

### Example C: Crypto & Futures — Order-Book Imbalance + Funding Carry

```sl
// Crypto_Perp_Microstructure.sl — 24/7 perpetual futures with L2 book & ONNX signal
import std::ml;

strategy "BTC Perp Book + Funding" (
    symbols   = [@BTC-PERP],
    timeframe = 1m,
    capital   = 50_000d,
    currency  = "USDT"
) {
    input double  imbalanceThreshold = 0.62 [min: 0.52, max: 0.80, step: 0.02];
    input decimal orderNotional      = 2_500d;

    const ml::Model microModel = ml::load("models/btc_l2_edge.onnx");
    var atr = ATR(14);

    risk {
        maxPositionNotional = 10_000d;
        maxDailyLoss        = 1_200d;
        maxOrdersPerMinute  = 20;
    }

    onOrderBook(OrderBook book) {
        decimal bidVol5 = book.sumBidSize(levels: 5);
        decimal askVol5 = book.sumAskSize(levels: 5);
        double  imb     = double(bidVol5 / (bidVol5 + askVol5));
        double  funding = perp.fundingRate(@BTC-PERP);

        double edgeScore = microModel.predictScalar([imb, funding, double(book.spreadBps())]);

        if (positionSide(@BTC-PERP) == FLAT and imb > imbalanceThreshold and funding <= 0.0001 and edgeScore > 0.65) {
            decimal qty = roundToStep(orderNotional / book.bestBid(), instrument(@BTC-PERP).qtyStep);
            submitBracket({
                symbol: @BTC-PERP,
                side: BUY,
                qty: qty,
                type: LIMIT,
                postOnly: true,
                limitPrice: book.bestBid(),
                stopLoss:   { type: STOP,  stopPrice: book.bestBid() - decimal(atr * 1.5) },
                takeProfit: { type: LIMIT, limitPrice: book.bestBid() + decimal(atr * 2.5) },
            });
        }
    }
}
```

---

## 12. Formal Grammar Summary (EBNF)

```ebnf
program         = { import_decl | library_decl | extern_block | type_decl | fn_decl | unit_decl } ;

import_decl     = "import" module_path [ "::" ( IDENT | "{" ident_list "}" ) ] ";" ;
library_decl    = "library" STRING_LIT ;

unit_decl       = ( "strategy" | "indicator" ) STRING_LIT [ "(" param_kv_list ")" ] "{"
                    { const_decl | input_decl | var_decl | state_decl | risk_block | fn_decl | event_decl }
                  "}" ;

input_decl      = "input" type_ref IDENT "=" expr [ "[" meta_kv_list "]" ] ";" ;
var_decl        = "var" [ type_ref ] IDENT "=" expr ";" ;
state_decl      = "state" type_ref IDENT "=" expr ";" ;
const_decl      = "const" type_ref IDENT "=" expr ";" ;

risk_block      = "risk" "{" { IDENT "=" expr ";" } "}" ;
event_decl      = IDENT "(" [ param_list ] ")" block ;
fn_decl         = [ "export" ] "fn" IDENT "(" [ param_list ] ")" [ "->" type_ref ] block ;

extern_block    = { attribute } "extern" STRING_LIT [ "from" STRING_LIT ] "{" { extern_fn_sig } "}" ;
extern_fn_sig   = { attribute } "fn" IDENT "(" [ param_list ] ")" [ "->" type_ref ] ";" ;

type_ref        = base_type [ "<" type_arg_list ">" ] [ "?" ] ;
series_index    = expr "[" non_negative_int_expr "]" ;
symbol_lit      = "@" SYMBOL_CHARS ;
decimal_lit     = NUMBER "d" ;
```

---

## 13. Tooling & Implementation Roadmap

### Planned Toolchain

| Binary / Crate | Responsibility |
| --- | --- |
| `slc` | Compiler frontend, static causal/type analyzer, and `.slbc` bytecode emitter |
| `slvm` | Deterministic embeddable bytecode VM + Risk Supervisor + Ring-buffer runtime |
| `sljit` | Optional Cranelift / LLVM JIT backend for multi-core parameter sweeps & HFT execution |
| `slrun` | CLI runner for backtesting (`slrun backtest`), walk-forward optimization (`slrun optimize`), paper, and live execution |
| `slpkg` | Package manager & lockfile resolver (`strikeline.toml` / `strikeline.lock`) |
| `sl-lsp` | Language Server Protocol (hover docs, diagnostics, autocomplete, inline warmup hints) for StrikeLine Studio & VS Code |
| `sltest` | Unit & golden-replay test runner for `.sl` libraries and strategies |

### Phased Delivery Roadmap

- **Phase 1 — Core Compiler & Studio Parity (`v0.1`)** — compiler frontend + `.slbc` emitter implemented in [`compiler/`](compiler/) (see [§14](#14-compiler-implementation-slc))
  - Lexer, parser, AST, type checker, causal `series<T>` verifier, `.slbc` bytecode compiler.
  - Full compatibility with StrikeLine Studio `.sl` strategies (`strategy`, `input`, `var`, `onTick`, `onBar`, `SMA`/`EMA`/`RSI`/`Highest`/`Lowest`/`crossOver`/`crossUnder`, `buy`/`sell`/`closePosition`).
- **Phase 2 — Multi-Asset Runtime & Risk Supervisor (`v0.3`)**
  - `decimal` fixed-point engine, `risk { ... }` supervisor, Equities/FX/Crypto/Futures symbology, `submitOrder` / `submitBracket`, Alpaca + IBKR + Crypto WebSocket/REST venue adapters.
- **Phase 3 — Options Engine & Package Ecosystem (`v0.6`)**
  - `optionChain`, Black-Scholes/American pricing & Greeks (`std::options`), multi-leg `submitCombo`, `.sl` `import`/`export` module resolver (`slpkg`), and `sl-lsp`.
- **Phase 4 — Native FFI, ONNX ML & JIT Optimizer (`v1.0`)**
  - `extern "C"` zero-copy slice FFI, `std::ml` ONNX runtime, `extern "python"` cached research bridge, and Cranelift/LLVM JIT multi-core optimizer.

---

## 14. Compiler Implementation (`slc`)

The reference compiler lives in [`compiler/`](compiler/) (Java 25+, Maven, ANTLR 4.13). It parses `.sl` source, runs semantic and lookahead-safety analysis, infers warmup bars, and emits either portable `.slbc` bytecode or an executable **JVM jar** that runs with plain `java`.

```text
.sl ──► ANTLR lexer/parser ──► SemanticAnalyzer ──► WarmupAnalyzer ──► CodeGenerator ──► .slbc
        (StrikeLine.g4)        scopes, causal       bars of history    stack bytecode
                               checks, FFI rules    per series              │
                                                                            ▼
                                                    JvmCodeGenerator ──► Strategy.class + runtime ──► Strategy.jar
```

### Build & Run

```bash
cd compiler
mvn package                                   # builds target/slc.jar and runs the test suite

./slc check examples/*.sl                     # diagnostics only
./slc compile examples/MA_Crossover.sl        # writes examples/MA_Crossover.slbc
./slc compile examples/Breakout.sl -o out.slbc --disasm
./slc disasm out.slbc                         # human-readable bytecode listing

# JVM target: compile to an executable jar and run it with java
./slc compile --target jvm examples/PrintOneToTen.sl          # writes examples/PrintOneToTen.jar
java -jar examples/PrintOneToTen.jar                          # prints 1 to 10

./slc compile --target jvm examples/MA_Crossover.sl
java -jar examples/MA_Crossover.jar --bars examples/data/sample_bars.csv --input fastPeriod=5
```

Exit codes: `0` success, `1` compilation errors, `2` usage or I/O error. Diagnostics use `file:line:col: severity[CODE]: message` with a source excerpt and caret.

### JVM Target & Runtime

`--target jvm` translates every `.slbc` chunk into a static JVM method (`chunk$N`) using the JDK ClassFile API. The StrikeLine operand stack maps 1:1 onto the JVM operand stack, operators call `ai.strikeline.runtime.Rt`, and calls/literals use `invokedynamic` so each call site owns its indicator state. The jar bundles the small runtime, so `java -jar` is all that is needed. The generated class also exposes `run(String[] args, PrintStream out, PrintStream err)` for embedding.

Running a strategy evaluates `const` → header parameters → `input` → `state`, calls `onInit()`, then replays bars: for each bar it checks stop-loss/take-profit, recomputes every `var` series, and — once the inferred warmup is reached — calls `onBar()` and `onTick()`. `onOrderUpdate(OrderEvent ev)` receives fills, `onExit()` runs last, and a trade summary is printed.

| Option | Meaning |
| --- | --- |
| `--bars <file.csv>` | OHLCV bars with header `time,open,high,low,close[,volume][,vwap]` (ISO time or epoch, ascending) |
| `--input name=value` | Override an input; validated against its `[min, max]` (repeatable) |
| `--symbol SYM` | Symbol the bars belong to (default: first symbol in the strategy header) |

Runtime semantics: values are dynamically checked; `null` is **na** and propagates through arithmetic (division by zero → na); `int / int` stays `int` when exact, otherwise `double`; `const`/`input`/`state` values are converted to their declared type. Built-ins: `print`, `alert`, maths, conversions (`int`, `double`, `decimal`, `string`, `bool`), bar series, `SMA`, `EMA`, `WMA`, `RSI`, `ATR`, `Highest`, `Lowest`, `StdDev`, `variance`, `zscore`, `crossOver`, `crossUnder`, and a paper broker (`buy`, `sell`, `closePosition`, `closeAll`, `openOrders`, `positionQty`, `positionSide`, `position`, `submitOrder` with `MARKET` orders). Orders fill at the bar close; `stopLossPips`/`takeProfitPips` use 1 pip = 0.01.

Not yet supported by the JVM runtime (fails with a clear `... is not supported by the JVM runtime yet` error or warning): multi-symbol data (`barSeries`), options, `LIMIT`/`STOP`/bracket orders, `session`/`perp`/`instrument`, `std::ml`, `extern` FFI, `onSchedule`/`onOrderBook` handlers, and `risk` enforcement (limits are evaluated, not enforced). [`examples/data/sample_bars.csv`](compiler/examples/data/sample_bars.csv) is synthetic demo data, not market prices.

### Source Layout

| Path | Responsibility |
| --- | --- |
| `src/main/antlr4/.../StrikeLine.g4` | Complete grammar (lexer + parser), including `@SYMBOL`, `100.25d`, `5m`, ISO timestamps, attributes, `extern`, `risk`, events |
| `sema/SemanticAnalyzer` | Name/type resolution, slot assignment, StrikeLine safety rules |
| `sema/WarmupAnalyzer` | Bars-of-history inference for input defaults and optimizer `max` ranges |
| `codegen/CodeGenerator` | Lowers the analyzed tree to chunks of stack bytecode |
| `bytecode/*` | `.slbc` model, binary writer/reader, opcode set, disassembler |
| `jvm/JvmCodeGenerator`, `jvm/JarPackager` | `.slbc` → JVM class file; executable jar with the bundled runtime |
| `ai/strikeline/runtime/*` | JVM runtime: values & operators, built-ins, indicators, paper broker, bar replay |
| `Slc` | Command-line interface |
| `examples/` | Studio strategies, every multi-asset/FFI example from this document, and sample bar data |

### Diagnostics

| Code | Meaning |
| --- | --- |
| `E0001` | Syntax error |
| `E0101`–`E0104` | Missing/duplicate `strategy`, `indicator` or `library` declaration |
| `E0201`–`E0203` | Unknown, duplicate or mis-declared event handler |
| `E0301`–`E0309` | Undefined name/type (with "did you mean"), duplicate declaration, invalid or read-only assignment target, not a struct, bad argument order, unknown `std` module |
| `E0401` / `E0402` | Non-causal negative series offset (lookahead) / non-integer offset |
| `W0402` / `W0403` | Dynamic series offset / indicator period prevents warmup inference (`#[max_bars_back(n)]` silences W0402) |
| `E0501` / `W0502` | Input default outside `[min, max]`, `min > max`, non-positive `step` / unknown metadata key |
| `E0503`–`E0505` | Unknown or duplicate risk limit, multiple `risk` blocks |
| `E0601`–`E0604` | `extern "C"` missing `#[deterministic]`/`#[impure]`, `extern "python"` not `#[impure]`, unsupported ABI, conflicting annotations |
| `E0701` | `break`/`continue` outside a loop |
| `I0001` | Inferred warmup, e.g. `Inferred warmup: 239 bars (up to 719 bars across optimizer input ranges)` |

### Bytecode (`.slbc` v0.1)

A big-endian binary file (`SLBC` magic) holding a deduplicated constant pool (int, float, decimal, string, symbol, duration, timestamp, names), the import/struct/extern tables, and the `const` / `input` / `var` (series, with inferred lookback) / `state` / `risk` / event tables. Every executable expression is a **chunk** of stack-machine instructions referenced by index:

| Group | Opcodes |
| --- | --- |
| Constants | `PUSH_CONST`, `PUSH_NULL`, `PUSH_TRUE`, `PUSH_FALSE` |
| Variables | `LOAD_LOCAL`/`STORE_LOCAL`, `LOAD_CONST`, `LOAD_INPUT`, `LOAD_SERIES`, `LOAD_STATE`/`STORE_STATE`, `LOAD_GLOBAL`, `LOAD_FUNC` |
| Objects | `GET_MEMBER`, `GET_MEMBER_SAFE` (`?.`), `SET_MEMBER`, `INDEX`, `SET_INDEX`, `NEW_ARRAY`, `NEW_OBJECT`, `NEW_STRUCT` |
| Calls | `CALL argc`, `CALL_KW names` (named arguments) |
| Arithmetic / logic | `ADD`, `SUB`, `MUL`, `DIV`, `MOD`, `NEG`, `NOT`, `EQ`, `NE`, `LT`, `LE`, `GT`, `GE` |
| Control flow | `JUMP`, `JUMP_IF_FALSE`, short-circuit `JUMP_IF_FALSE_OR_POP` / `JUMP_IF_TRUE_OR_POP` / `JUMP_IF_NOT_NULL_OR_POP` (`??`), `ITER_INIT`/`ITER_NEXT`, `RETURN`, `RETURN_VALUE` |
| Stack | `POP`, `DUP`, `DUP2` |

Example listing (`./slc disasm` of [`Breakout.sl`](compiler/examples/Breakout.sl)):

```text
.chunk 5 EVENT onBar() locals=0
  0000  LOAD_GLOBAL              7      ; close
  0001  LOAD_SERIES              0      ; upper
  0002  PUSH_CONST               8      ; 1
  0003  INDEX
  0004  GT
  0005  JUMP_IF_FALSE            17     ; -> 0017
  ...
```
