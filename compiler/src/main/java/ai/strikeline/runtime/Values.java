package ai.strikeline.runtime;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Runtime value model. StrikeLine values are plain Java objects: {@link Long} (int), {@link Double},
 * {@link BigDecimal} (decimal), {@link Boolean}, {@link String}, {@link Instant} (timestamp), {@link List}
 * (array), {@code null} (na) and the records below.
 */
public final class Values {

    private Values() {
    }

    public record SlSymbol(String name) {
        @Override
        public String toString() {
            return "@" + name;
        }
    }

    /** Built-in enumerations: BUY, SELL, FLAT, MARKET, CALL, ... */
    public record SlEnum(String name) {
        @Override
        public String toString() {
            return name;
        }
    }

    public record SlDuration(long nanos) {
        @Override
        public String toString() {
            return formatDuration(nanos);
        }
    }

    /** Struct instance ({@code type} = struct name) or object literal ({@code type == null}). */
    public static final class SlRecord {

        private final String type;
        private final Map<String, Object> fields;

        public SlRecord(String type, Map<String, Object> fields) {
            this.type = type;
            this.fields = new LinkedHashMap<>(fields);
        }

        public String type() {
            return type;
        }

        public Map<String, Object> fields() {
            return fields;
        }

        @Override
        public String toString() {
            return format(this);
        }
    }

    public static boolean isNumber(Object v) {
        return v instanceof Long || v instanceof Double || v instanceof BigDecimal;
    }

    public static double toDouble(Object v) {
        return ((Number) v).doubleValue();
    }

    public static BigDecimal toDecimal(Object v) {
        return switch (v) {
            case BigDecimal d -> d;
            case Long l -> BigDecimal.valueOf(l);
            case Double d -> BigDecimal.valueOf(d);
            default -> throw new SlRuntimeException("Expected a number but got " + typeName(v));
        };
    }

    public static String typeName(Object v) {
        return switch (v) {
            case null -> "na";
            case Long l -> "int";
            case Double d -> "double";
            case BigDecimal d -> "decimal";
            case Boolean b -> "bool";
            case String s -> "string";
            case Instant t -> "timestamp";
            case SlDuration d -> "duration";
            case SlSymbol s -> "Symbol";
            case SlEnum e -> "enum " + e.name();
            case List<?> l -> "array";
            case SlRecord r -> r.type() != null ? r.type() : "object";
            case SeriesRef s -> "series";
            case SlCallable c -> "function";
            default -> v.getClass().getSimpleName();
        };
    }

    /** Text used by {@code print} and string concatenation. */
    public static String format(Object v) {
        return format(v, false);
    }

    private static String format(Object v, boolean nested) {
        return switch (v) {
            case null -> "na";
            case SeriesRef s -> format(s.at(0), nested);
            case Double d -> d.isNaN() || d.isInfinite() ? d.toString() : BigDecimal.valueOf(d).toPlainString();
            case BigDecimal d -> plain(d);
            case String s -> nested ? "\"" + s + "\"" : s;
            case List<?> l -> l.stream().map(x -> format(x, true)).collect(Collectors.joining(", ", "[", "]"));
            case SlRecord r -> (r.type() == null ? "" : r.type() + " ") + r.fields().entrySet().stream()
                    .map(e -> e.getKey() + ": " + format(e.getValue(), true))
                    .collect(Collectors.joining(", ", "{", "}"));
            default -> v.toString();
        };
    }

    private static String plain(BigDecimal d) {
        BigDecimal value = d.scale() > 12 ? d.setScale(12, RoundingMode.HALF_EVEN) : d;
        return value.signum() == 0 ? "0" : value.stripTrailingZeros().toPlainString();
    }

    /**
     * Converts a value to a declared StrikeLine type ({@code int}, {@code double}, {@code decimal}, ...). Other
     * declared types are not checked at runtime. {@code what} names the target in error messages.
     */
    public static Object coerce(Object v, String declaredType, String what) {
        if (v == null || declaredType == null) {
            return v;
        }
        String type = declaredType.endsWith("?") ? declaredType.substring(0, declaredType.length() - 1) : declaredType;
        return switch (type) {
            case "int" -> switch (v) {
                case Long l -> l;
                case Double d when d == Math.rint(d) && !d.isInfinite() -> (long) (double) d;
                case BigDecimal d when d.stripTrailingZeros().scale() <= 0 -> d.longValueExact();
                default -> throw mismatch(v, type, what);
            };
            case "double" -> isNumber(v) ? (Object) toDouble(v) : throwMismatch(v, type, what);
            case "decimal" -> isNumber(v) ? toDecimal(v) : throwMismatch(v, type, what);
            case "bool" -> v instanceof Boolean ? v : throwMismatch(v, type, what);
            case "string" -> v instanceof String ? v : throwMismatch(v, type, what);
            case "timestamp" -> v instanceof Instant ? v : throwMismatch(v, type, what);
            case "duration", "Timeframe" -> switch (v) {
                case SlDuration d -> d;
                // `1d` is lexed as a decimal; it converts to one day wherever a duration is expected.
                case BigDecimal d when d.stripTrailingZeros().scale() <= 0 ->
                        new SlDuration(Math.multiplyExact(d.longValueExact(), 86_400_000_000_000L));
                default -> throw mismatch(v, type, what);
            };
            case "Symbol" -> v instanceof SlSymbol ? v : throwMismatch(v, type, what);
            default -> v;
        };
    }

    private static Object throwMismatch(Object v, String type, String what) {
        throw mismatch(v, type, what);
    }

    private static SlRuntimeException mismatch(Object v, String type, String what) {
        return new SlRuntimeException("Cannot use " + typeName(v) + " value " + format(v, true) + " as " + type
                + (what == null ? "" : " for " + what));
    }

    /** Parses a command-line literal: {@code 10}, {@code 2.5}, {@code 0.01d}, {@code true}, {@code @AAPL}, text. */
    public static Object parseLiteral(String text) {
        String t = text.trim().replace("_", "");
        if (t.equals("true") || t.equals("false")) {
            return Boolean.valueOf(t);
        }
        if (t.startsWith("@") && t.length() > 1) {
            return new SlSymbol(t.substring(1));
        }
        try {
            if (t.endsWith("d")) {
                return new BigDecimal(t.substring(0, t.length() - 1));
            }
            if (t.matches("[+-]?\\d+")) {
                return Long.parseLong(t);
            }
            return Double.parseDouble(t);
        } catch (NumberFormatException e) {
            return text;
        }
    }

    /** ISO date, date-time (with or without offset; UTC assumed) or epoch seconds/milliseconds. */
    public static Instant parseTimestamp(String text) {
        String t = text.trim();
        if (t.matches("\\d{1,11}")) {
            return Instant.ofEpochSecond(Long.parseLong(t));
        }
        if (t.matches("\\d{12,}")) {
            return Instant.ofEpochMilli(Long.parseLong(t));
        }
        String iso = t.replace(' ', 'T');
        try {
            if (!iso.contains("T")) {
                return LocalDate.parse(iso).atStartOfDay(ZoneOffset.UTC).toInstant();
            }
            if (iso.endsWith("Z") || iso.matches(".*[+-]\\d{2}:\\d{2}$")) {
                return OffsetDateTime.parse(iso).toInstant();
            }
            return LocalDateTime.parse(iso).toInstant(ZoneOffset.UTC);
        } catch (DateTimeParseException e) {
            throw new SlRuntimeException("Invalid timestamp '" + text + "'");
        }
    }

    public static String formatDuration(long nanos) {
        long[] units = {604_800_000_000_000L, 86_400_000_000_000L, 3_600_000_000_000L, 60_000_000_000L,
                1_000_000_000L, 1_000_000L, 1_000L};
        String[] names = {"w", "d", "h", "m", "s", "ms", "us"};
        for (int i = 0; i < units.length; i++) {
            if (nanos != 0 && nanos % units[i] == 0) {
                return (nanos / units[i]) + names[i];
            }
        }
        return nanos + "ns";
    }
}
