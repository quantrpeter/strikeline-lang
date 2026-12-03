package ai.strikeline.compiler.sema;

import java.util.Set;

/** The implicit prelude: built-in series, functions, constants, namespaces and types. */
public final class Builtins {

    public enum Category { SERIES, FUNCTION, CONSTANT, NAMESPACE, TYPE }

    public static final Set<String> SERIES = Set.of(
            "open", "high", "low", "close", "volume", "vwap", "tradeCount", "barTime", "barOpenTime",
            "bid", "ask", "bidSize", "askSize", "last", "spread", "mid", "hl2", "hlc3", "ohlc4");

    public static final Set<String> FUNCTIONS = Set.of(
            // std::ta prelude
            "SMA", "EMA", "WMA", "VWAP", "RSI", "MACD", "ATR", "BollingerBands", "Supertrend", "Donchian",
            "Ichimoku", "Highest", "Lowest", "StdDev", "crossOver", "crossUnder",
            // orders & positions
            "buy", "sell", "closePosition", "closeAll", "flattenAll", "openOrders", "submitOrder", "submitBracket",
            "submitCombo", "closeCombo", "cancelOrder", "cancelAll", "positionQty", "positionSide", "position",
            // market data
            "barSeries", "instrument", "optionChain", "optionMetrics",
            // scheduling
            "everyDay", "everyWeek", "everyMinutes", "atMarketOpen", "atMarketClose",
            // math
            "abs", "min", "max", "floor", "ceil", "round", "roundToStep", "sqrt", "log", "exp", "pow", "sign",
            "clamp", "nz", "isNaN",
            // utilities
            "now", "print", "alert");

    public static final Set<String> CONSTANTS = Set.of(
            "BUY", "SELL", "LONG", "SHORT", "FLAT",
            "MARKET", "LIMIT", "STOP", "STOP_LIMIT", "TRAILING_STOP",
            "DAY", "GTC", "IOC", "FOK", "EXT",
            "CALL", "PUT",
            "RTH", "PRE", "POST", "OVERNIGHT",
            "M1", "M5", "M15", "M30", "H1", "H4", "D1", "W1", "MN1",
            "NaN");

    public static final Set<String> NAMESPACES = Set.of(
            "std", "session", "broker", "account", "portfolio", "futures", "perp", "math",
            "RollRule", "BackAdjust", "DataAdjustment");

    public static final Set<String> TYPES = Set.of(
            "int", "double", "decimal", "bool", "string", "timestamp", "duration", "void",
            "series", "array", "map", "slice", "mut_slice", "optional",
            "Symbol", "Timeframe", "Side", "PositionSide", "OrderType", "TimeInForce", "OptionRight",
            "OrderBook", "OrderEvent", "OrderTicket", "OptionEvent", "OptionContract", "OptionChain",
            "ComboPosition", "Position", "Instrument", "Bar", "Quote", "Trade", "RiskViolation");

    public static final Set<String> STD_MODULES = Set.of("ta", "stats", "options", "portfolio", "exec", "ml", "math", "time");

    public static final Set<String> EVENTS = Set.of(
            "onInit", "onBar", "onTick", "onOrderBook", "onOrderUpdate", "onSchedule", "onContractRoll",
            "onOptionExpiration", "onOptionAssignment", "onExit");

    public static final Set<String> RISK_KEYS = Set.of(
            "maxPositionNotional", "maxGrossExposure", "maxNetExposure", "maxOpenOrders", "maxOrdersPerMinute",
            "maxDailyLoss", "maxDrawdownPct", "maxOrderQty", "maxOrderNotional", "maxLeverage", "allowExtendedHours");

    public static final Set<String> INPUT_META_KEYS = Set.of("min", "max", "step", "label", "group", "tooltip", "options");

    private Builtins() {
    }

    public static Scope prelude() {
        Scope scope = new Scope(null);
        SERIES.forEach(n -> scope.define(Symbol.builtin(n, Category.SERIES)));
        FUNCTIONS.forEach(n -> scope.define(Symbol.builtin(n, Category.FUNCTION)));
        CONSTANTS.forEach(n -> scope.define(Symbol.builtin(n, Category.CONSTANT)));
        NAMESPACES.forEach(n -> scope.define(Symbol.builtin(n, Category.NAMESPACE)));
        TYPES.forEach(n -> scope.define(Symbol.builtin(n, Category.TYPE)));
        return scope;
    }
}
