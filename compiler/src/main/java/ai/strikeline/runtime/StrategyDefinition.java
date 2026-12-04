package ai.strikeline.runtime;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Description of a compiled strategy, filled in by the generated {@code $define(StrategyDefinition)} method.
 * Each entry names the generated static method that evaluates it; slot tables are in declaration order and
 * match the indexes used by {@code StrategyContext.constValue/inputValue/series/state}.
 */
public final class StrategyDefinition {

    record Slot(String name, String type, String method) {
    }

    record Input(String name, String type, String method, Map<String, String> meta) {
    }

    record Named(String name, String method) {
    }

    /** {@code scheduleMethod} evaluates the onSchedule argument; {@code null} for other events. */
    record Event(String name, String method, int arity, String scheduleMethod) {
    }

    record Function(String method, String name, String[] params) {
    }

    String kind = "strategy";
    String unitName = "";
    int warmupBars;
    int maxWarmupBars;
    final List<Named> header = new ArrayList<>();
    final List<Slot> consts = new ArrayList<>();
    final List<Input> inputs = new ArrayList<>();
    final List<Slot> series = new ArrayList<>();
    final List<Slot> states = new ArrayList<>();
    final List<Named> risk = new ArrayList<>();
    final List<Event> events = new ArrayList<>();
    final Map<String, Function> functions = new HashMap<>();
    final Set<String> externs = new HashSet<>();
    final Set<String> imports = new HashSet<>();

    public void unit(String kind, String name, int warmupBars, int maxWarmupBars) {
        this.kind = kind;
        this.unitName = name;
        this.warmupBars = warmupBars;
        this.maxWarmupBars = maxWarmupBars;
    }

    public void importName(String name) {
        imports.add(name);
    }

    public void extern(String name) {
        externs.add(name);
    }

    public void header(String name, String method) {
        header.add(new Named(name, method));
    }

    public void constant(String name, String type, String method) {
        consts.add(new Slot(name, type, method));
    }

    public void input(String name, String type, String method) {
        inputs.add(new Input(name, type, method, new LinkedHashMap<>()));
    }

    public void inputMeta(String input, String key, String method) {
        inputs.stream().filter(in -> in.name().equals(input)).findFirst()
                .orElseThrow(() -> new IllegalStateException("inputMeta for undeclared input " + input))
                .meta().put(key, method);
    }

    public void series(String name, String type, String method) {
        series.add(new Slot(name, type, method));
    }

    public void state(String name, String type, String method) {
        states.add(new Slot(name, type, method));
    }

    public void risk(String key, String method) {
        risk.add(new Named(key, method));
    }

    public void event(String name, String method, int arity, String scheduleMethod) {
        events.add(new Event(name, method, arity, scheduleMethod));
    }

    /** @param params comma-separated parameter names ({@code ""} when there are none) */
    public void function(String method, String name, String params) {
        functions.put(method, new Function(method, name, params.isEmpty() ? new String[0] : params.split(",")));
    }

    boolean isLibrary() {
        return kind.equals("library");
    }
}
