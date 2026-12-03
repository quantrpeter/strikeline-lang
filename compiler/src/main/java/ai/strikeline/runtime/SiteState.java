package ai.strikeline.runtime;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * State owned by one call instruction in the compiled code. Indicators such as {@code EMA(close - open, 10)}
 * keep their incremental state and the history of non-series arguments here, like Pine Script call sites.
 */
public final class SiteState {

    private final Map<String, Object> data = new HashMap<>();
    private final Map<Integer, History> histories = new HashMap<>();

    @SuppressWarnings("unchecked")
    <T> T data(String key, Supplier<T> initial) {
        return (T) data.computeIfAbsent(key, k -> initial.get());
    }

    History history(int slot) {
        return histories.computeIfAbsent(slot, s -> new History());
    }

    /** One value per bar; re-evaluating within the same bar overwrites that bar's value. */
    static final class History implements SeriesRef {

        private final List<Object> values = new ArrayList<>();
        private long lastBar = Long.MIN_VALUE;

        void record(long bar, Object value) {
            if (bar == lastBar && !values.isEmpty()) {
                values.set(values.size() - 1, value);
            } else {
                values.add(value);
                lastBar = bar;
            }
        }

        @Override
        public Object at(int offset) {
            int i = values.size() - 1 - offset;
            return offset >= 0 && i >= 0 ? values.get(i) : null;
        }

        @Override
        public String name() {
            return "expression";
        }
    }
}
