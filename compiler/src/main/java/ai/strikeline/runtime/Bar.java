package ai.strikeline.runtime;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** One OHLCV bar. {@code volume} and {@code vwap} are {@code null} when the CSV has no such column. */
public record Bar(Instant time, double open, double high, double low, double close, Double volume, Double vwap) {

    /**
     * Loads bars from CSV with a header row. Required columns: {@code time} (or {@code timestamp}/{@code date}),
     * {@code open}, {@code high}, {@code low}, {@code close}; optional {@code volume}, {@code vwap}. Times are
     * ISO dates/date-times (UTC unless an offset is given) or epoch seconds/milliseconds, in ascending order.
     */
    public static List<Bar> loadCsv(Path file) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        Map<String, Integer> columns = null;
        List<Bar> bars = new ArrayList<>();
        for (int n = 0; n < lines.size(); n++) {
            String line = lines.get(n).strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] cells = line.split(",", -1);
            if (columns == null) {
                columns = header(file, cells);
                continue;
            }
            String where = file.getFileName() + ":" + (n + 1);
            try {
                Bar bar = new Bar(
                        Values.parseTimestamp(cell(cells, columns.get("time"), where)),
                        number(cells, columns.get("open"), where),
                        number(cells, columns.get("high"), where),
                        number(cells, columns.get("low"), where),
                        number(cells, columns.get("close"), where),
                        optional(cells, columns.get("volume"), where),
                        optional(cells, columns.get("vwap"), where));
                if (!bars.isEmpty() && !bar.time().isAfter(bars.getLast().time())) {
                    throw new SlRuntimeException(where + ": bars must be in strictly ascending time order");
                }
                bars.add(bar);
            } catch (SlRuntimeException e) {
                throw e.getMessage().startsWith(where) ? e : new SlRuntimeException(where + ": " + e.getMessage());
            }
        }
        if (bars.isEmpty()) {
            throw new SlRuntimeException(file + ": no bars found");
        }
        return bars;
    }

    private static Map<String, Integer> header(Path file, String[] cells) {
        Map<String, Integer> columns = new HashMap<>();
        for (int i = 0; i < cells.length; i++) {
            String name = cells[i].strip().toLowerCase(Locale.ROOT);
            switch (name) {
                case "time", "timestamp", "date", "datetime" -> columns.put("time", i);
                case "open", "high", "low", "close", "volume", "vwap" -> columns.put(name, i);
                default -> {
                }
            }
        }
        for (String required : List.of("time", "open", "high", "low", "close")) {
            if (!columns.containsKey(required)) {
                throw new SlRuntimeException(file + ": missing required CSV column '" + required
                        + "' (expected header: time,open,high,low,close[,volume][,vwap])");
            }
        }
        return columns;
    }

    private static String cell(String[] cells, int index, String where) {
        if (index >= cells.length) {
            throw new SlRuntimeException(where + ": missing column " + (index + 1));
        }
        return cells[index].strip();
    }

    private static double number(String[] cells, int index, String where) {
        String text = cell(cells, index, where);
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException e) {
            throw new SlRuntimeException(where + ": invalid number '" + text + "'");
        }
    }

    private static Double optional(String[] cells, Integer index, String where) {
        return index == null || index >= cells.length || cells[index].isBlank() ? null : number(cells, index, where);
    }
}
