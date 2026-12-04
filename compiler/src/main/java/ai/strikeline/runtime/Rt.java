package ai.strikeline.runtime;

import java.math.BigDecimal;
import java.math.MathContext;
import java.lang.invoke.CallSite;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import ai.strikeline.runtime.Values.SlDuration;
import ai.strikeline.runtime.Values.SlRecord;
import ai.strikeline.runtime.Values.SlSymbol;

/**
 * Operations invoked by compiled StrikeLine classes. Values are dynamically typed; {@code null} is na and
 * propagates through arithmetic (division by zero also yields na). Series operands use their current value.
 */
public final class Rt {

    private static final MethodHandle INVOKE;
    private static final MethodHandle INVOKE_KW;
    private static final MethodHandle NEW_ARRAY;
    private static final MethodHandle NEW_OBJECT;
    private static final MethodHandle NEW_STRUCT;

    static {
        try {
            MethodHandles.Lookup l = MethodHandles.lookup();
            INVOKE = l.findStatic(Rt.class, "invoke",
                    MethodType.methodType(Object.class, SiteState.class, Object.class, Object[].class));
            INVOKE_KW = l.findStatic(Rt.class, "invokeKw",
                    MethodType.methodType(Object.class, SiteState.class, String[].class, Object.class, Object[].class));
            NEW_ARRAY = l.findStatic(Rt.class, "newArray", MethodType.methodType(Object.class, Object[].class));
            NEW_OBJECT = l.findStatic(Rt.class, "newObject",
                    MethodType.methodType(Object.class, String[].class, Object[].class));
            NEW_STRUCT = l.findStatic(Rt.class, "newStruct",
                    MethodType.methodType(Object.class, String[].class, Object[].class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private Rt() {
    }

    // ------------------------------------------------------------------ constants

    public static Object decimal(String text) {
        return new BigDecimal(text);
    }

    public static Object symbol(String name) {
        return new SlSymbol(name);
    }

    public static Object duration(long nanos) {
        return new SlDuration(nanos);
    }

    public static Object timestamp(String text) {
        return Values.parseTimestamp(text);
    }

    /** Current value of a series; other values unchanged. */
    public static Object value(Object v) {
        return v instanceof SeriesRef s ? s.at(0) : v;
    }

    // ------------------------------------------------------------------ arithmetic

    public static Object add(Object a, Object b) {
        a = value(a);
        b = value(b);
        if (a instanceof String || b instanceof String) {
            return Values.format(a) + Values.format(b);
        }
        if (a == null || b == null) {
            return null;
        }
        if (a instanceof SlDuration x && b instanceof SlDuration y) {
            return new SlDuration(Math.addExact(x.nanos(), y.nanos()));
        }
        if (a instanceof Instant t && b instanceof SlDuration d) {
            return t.plusNanos(d.nanos());
        }
        if (a instanceof SlDuration d && b instanceof Instant t) {
            return t.plusNanos(d.nanos());
        }
        return numeric('+', a, b);
    }

    public static Object sub(Object a, Object b) {
        a = value(a);
        b = value(b);
        if (a == null || b == null) {
            return null;
        }
        if (a instanceof SlDuration x && b instanceof SlDuration y) {
            return new SlDuration(Math.subtractExact(x.nanos(), y.nanos()));
        }
        if (a instanceof Instant t && b instanceof SlDuration d) {
            return t.minusNanos(d.nanos());
        }
        if (a instanceof Instant x && b instanceof Instant y) {
            return new SlDuration(java.time.Duration.between(y, x).toNanos());
        }
        return numeric('-', a, b);
    }

    public static Object mul(Object a, Object b) {
        a = value(a);
        b = value(b);
        if (a == null || b == null) {
            return null;
        }
        if (a instanceof SlDuration d && b instanceof Long n) {
            return new SlDuration(Math.multiplyExact(d.nanos(), n));
        }
        if (a instanceof Long n && b instanceof SlDuration d) {
            return new SlDuration(Math.multiplyExact(d.nanos(), n));
        }
        return numeric('*', a, b);
    }

    public static Object div(Object a, Object b) {
        a = value(a);
        b = value(b);
        return a == null || b == null ? null : numeric('/', a, b);
    }

    public static Object mod(Object a, Object b) {
        a = value(a);
        b = value(b);
        return a == null || b == null ? null : numeric('%', a, b);
    }

    public static Object neg(Object a) {
        a = value(a);
        return switch (a) {
            case null -> null;
            case Long l -> l == Long.MIN_VALUE ? (Object) (-(double) l) : (Object) (-l);
            case Double d -> -d;
            case BigDecimal d -> d.negate();
            case SlDuration d -> new SlDuration(Math.negateExact(d.nanos()));
            default -> throw new SlRuntimeException("Cannot negate " + Values.typeName(a));
        };
    }

    private static Object numeric(char op, Object a, Object b) {
        if (!Values.isNumber(a) || !Values.isNumber(b)) {
            throw new SlRuntimeException("Cannot apply '" + op + "' to " + Values.typeName(a) + " and "
                    + Values.typeName(b));
        }
        if (a instanceof Long x && b instanceof Long y) {
            try {
                return switch (op) {
                    case '+' -> Math.addExact(x, y);
                    case '-' -> Math.subtractExact(x, y);
                    case '*' -> Math.multiplyExact(x, y);
                    case '/' -> y == 0 ? null : x % y == 0 ? (Object) Math.divideExact(x, y) : (Object) ((double) x / y);
                    case '%' -> y == 0 ? null : (Object) (x % y);
                    default -> throw new IllegalStateException();
                };
            } catch (ArithmeticException overflow) {
                return numeric(op, (double) x, (double) y);
            }
        }
        if (a instanceof Double || b instanceof Double) {
            double x = Values.toDouble(a);
            double y = Values.toDouble(b);
            return switch (op) {
                case '+' -> x + y;
                case '-' -> x - y;
                case '*' -> x * y;
                case '/' -> y == 0 ? null : (Object) (x / y);
                case '%' -> y == 0 ? null : (Object) (x % y);
                default -> throw new IllegalStateException();
            };
        }
        BigDecimal x = Values.toDecimal(a);
        BigDecimal y = Values.toDecimal(b);
        return switch (op) {
            case '+' -> x.add(y);
            case '-' -> x.subtract(y);
            case '*' -> x.multiply(y);
            case '/' -> y.signum() == 0 ? null : x.divide(y, MathContext.DECIMAL128);
            case '%' -> y.signum() == 0 ? null : x.remainder(y);
            default -> throw new IllegalStateException();
        };
    }

    // ------------------------------------------------------------------ comparison & logic

    public static Object eq(Object a, Object b) {
        return Boolean.valueOf(equal(value(a), value(b)));
    }

    public static Object ne(Object a, Object b) {
        return Boolean.valueOf(!equal(value(a), value(b)));
    }

    private static boolean equal(Object a, Object b) {
        if (a == null || b == null) {
            return a == b;
        }
        if (Values.isNumber(a) && Values.isNumber(b)) {
            if (a instanceof Double || b instanceof Double) {
                return Values.toDouble(a) == Values.toDouble(b);
            }
            return Values.toDecimal(a).compareTo(Values.toDecimal(b)) == 0;
        }
        return Objects.equals(a, b);
    }

    public static Object lt(Object a, Object b) {
        return compare(a, b, "<", c -> c < 0);
    }

    public static Object le(Object a, Object b) {
        return compare(a, b, "<=", c -> c <= 0);
    }

    public static Object gt(Object a, Object b) {
        return compare(a, b, ">", c -> c > 0);
    }

    public static Object ge(Object a, Object b) {
        return compare(a, b, ">=", c -> c >= 0);
    }

    private interface Test {
        boolean test(int comparison);
    }

    private static Object compare(Object a, Object b, String op, Test test) {
        a = value(a);
        b = value(b);
        if (a == null || b == null) {
            return Boolean.FALSE;
        }
        int c;
        if (Values.isNumber(a) && Values.isNumber(b)) {
            if (a instanceof Double || b instanceof Double) {
                double x = Values.toDouble(a);
                double y = Values.toDouble(b);
                if (Double.isNaN(x) || Double.isNaN(y)) {
                    return Boolean.FALSE;
                }
                c = x < y ? -1 : x > y ? 1 : 0;
            } else if (a instanceof Long x && b instanceof Long y) {
                c = Long.compare(x, y);
            } else {
                c = Values.toDecimal(a).compareTo(Values.toDecimal(b));
            }
        } else if (a instanceof String x && b instanceof String y) {
            c = x.compareTo(y);
        } else if (a instanceof Instant x && b instanceof Instant y) {
            c = x.compareTo(y);
        } else if (a instanceof SlDuration x && b instanceof SlDuration y) {
            c = Long.compare(x.nanos(), y.nanos());
        } else {
            throw new SlRuntimeException("Cannot compare " + Values.typeName(a) + " " + op + " " + Values.typeName(b));
        }
        return Boolean.valueOf(test.test(c));
    }

    public static boolean truthy(Object v) {
        return switch (value(v)) {
            case null -> false;
            case Boolean b -> b;
            case Long l -> l != 0;
            case Double d -> d != 0 && !d.isNaN();
            case BigDecimal d -> d.signum() != 0;
            default -> true;
        };
    }

    /** True when the value (or a series' current value) is na; used by {@code ??}. */
    public static boolean isNa(Object v) {
        return value(v) == null;
    }

    public static Object not(Object v) {
        return Boolean.valueOf(!truthy(v));
    }

    // ------------------------------------------------------------------ members, indexing, iteration

    public static Object getMember(Object target, String name) {
        if (target instanceof Unsupported u) {
            throw u.member(name);
        }
        if (target instanceof SeriesRef s) {
            if (name.equals("window")) {
                return windowFunction(s);
            }
            target = s.at(0);
        }
        return switch (target) {
            case null -> throw new SlRuntimeException("Cannot read '" + name + "' of na; use '?." + name
                    + "' for optional values");
            case SlRecord r -> {
                if (!r.fields().containsKey(name)) {
                    throw new SlRuntimeException(Values.typeName(r) + " has no field '" + name + "'");
                }
                yield r.fields().get(name);
            }
            case List<?> l when name.equals("length") || name.equals("size") -> (long) l.size();
            case String s when name.equals("length") -> (long) s.length();
            default -> throw new SlRuntimeException(Values.typeName(target) + " has no member '" + name + "'");
        };
    }

    public static Object getMemberSafe(Object target, String name) {
        return value(target) == null && !(target instanceof Unsupported) ? null : getMember(target, name);
    }

    public static void setMember(Object target, Object newValue, String name) {
        if (value(target) instanceof SlRecord r) {
            r.fields().put(name, value(newValue));
            return;
        }
        throw new SlRuntimeException("Cannot set '" + name + "' on " + Values.typeName(value(target)));
    }

    public static Object index(Object target, Object index) {
        Object i = value(index);
        if (target instanceof SeriesRef s) {
            return s.at(offset(i, "Series offset"));
        }
        return switch (target) {
            case null -> null;
            case List<?> l -> l.get(listIndex(l, i));
            case SlRecord r when i instanceof String key -> getMember(r, key);
            default -> throw new SlRuntimeException("Cannot index " + Values.typeName(target)
                    + "; only series, arrays and records support [ ] (assign expressions to a 'var' to index history)");
        };
    }

    @SuppressWarnings("unchecked")
    public static void setIndex(Object target, Object index, Object newValue) {
        Object i = value(index);
        switch (value(target)) {
            case List<?> l -> ((List<Object>) l).set(listIndex(l, i), value(newValue));
            case SlRecord r when i instanceof String key -> r.fields().put(key, value(newValue));
            case null, default -> throw new SlRuntimeException("Cannot assign by index to "
                    + Values.typeName(value(target)));
        }
    }

    private static int offset(Object i, String what) {
        if (i instanceof Long l && l >= 0 && l <= Integer.MAX_VALUE) {
            return (int) (long) l;
        }
        if (Values.isNumber(i)) {
            double d = Values.toDouble(i);
            if (d >= 0 && d == Math.rint(d) && d <= Integer.MAX_VALUE) {
                return (int) d;
            }
        }
        throw new SlRuntimeException(what + " must be a non-negative integer, got " + Values.format(i));
    }

    private static int listIndex(List<?> list, Object i) {
        int index = offset(i, "Array index");
        if (index >= list.size()) {
            throw new SlRuntimeException("Array index " + index + " out of bounds for length " + list.size());
        }
        return index;
    }

    public static Object iter(Object iterable) {
        return switch (value(iterable)) {
            case List<?> l -> new ArrayList<>(l).iterator();
            case SlRecord r -> new ArrayList<>(r.fields().keySet()).iterator();
            case null, default -> throw new SlRuntimeException("Cannot iterate over " + Values.typeName(value(iterable)));
        };
    }

    public static boolean hasNext(Object iterator) {
        return ((Iterator<?>) iterator).hasNext();
    }

    public static Object next(Object iterator) {
        return ((Iterator<?>) iterator).next();
    }

    private static SlCallable windowFunction(SeriesRef s) {
        return (site, args, names) -> {
            Object[] a = Args.bind(s.name() + ".window", args, names, 1, "n");
            int n = offset(value(a[0]), "Window length");
            List<Object> values = new ArrayList<>(n);
            for (int i = n - 1; i >= 0; i--) {
                values.add(s.at(i));
            }
            return values;
        };
    }

    // ------------------------------------------------------------------ calls & literals (invokedynamic)

    public static CallSite bootstrapCall(MethodHandles.Lookup caller, String name, MethodType type) {
        MethodHandle target = MethodHandles.insertArguments(INVOKE, 0, new SiteState())
                .asCollector(Object[].class, type.parameterCount() - 1);
        return new ConstantCallSite(target.asType(type));
    }

    public static CallSite bootstrapCallKw(MethodHandles.Lookup caller, String name, MethodType type, String... names) {
        MethodHandle target = MethodHandles.insertArguments(INVOKE_KW, 0, new SiteState(), names)
                .asCollector(Object[].class, type.parameterCount() - 1);
        return new ConstantCallSite(target.asType(type));
    }

    public static CallSite bootstrapArray(MethodHandles.Lookup caller, String name, MethodType type) {
        return new ConstantCallSite(NEW_ARRAY.asCollector(Object[].class, type.parameterCount()).asType(type));
    }

    public static CallSite bootstrapObject(MethodHandles.Lookup caller, String name, MethodType type, String... keys) {
        MethodHandle target = MethodHandles.insertArguments(NEW_OBJECT, 0, (Object) keys)
                .asCollector(Object[].class, type.parameterCount());
        return new ConstantCallSite(target.asType(type));
    }

    public static CallSite bootstrapStruct(MethodHandles.Lookup caller, String name, MethodType type, String... shape) {
        MethodHandle target = MethodHandles.insertArguments(NEW_STRUCT, 0, (Object) shape)
                .asCollector(Object[].class, type.parameterCount());
        return new ConstantCallSite(target.asType(type));
    }

    static Object invoke(SiteState site, Object callee, Object[] args) {
        return callable(callee).call(site, args, null);
    }

    static Object invokeKw(SiteState site, String[] names, Object callee, Object[] args) {
        return callable(callee).call(site, args, names);
    }

    private static SlCallable callable(Object callee) {
        if (callee instanceof SlCallable c) {
            return c;
        }
        throw new SlRuntimeException("Cannot call " + Values.typeName(value(callee)) + " value "
                + Values.format(value(callee)));
    }

    static Object newArray(Object[] values) {
        List<Object> list = new ArrayList<>(values.length);
        for (Object v : values) {
            list.add(value(v));
        }
        return list;
    }

    static Object newObject(String[] keys, Object[] values) {
        return new SlRecord(null, fields(keys, 0, values));
    }

    static Object newStruct(String[] shape, Object[] values) {
        return new SlRecord(shape[0], fields(shape, 1, values));
    }

    private static Map<String, Object> fields(String[] keys, int from, Object[] values) {
        Map<String, Object> fields = new LinkedHashMap<>();
        for (int i = 0; i < values.length; i++) {
            fields.put(keys[from + i], value(values[i]));
        }
        return fields;
    }
}
