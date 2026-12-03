package ai.strikeline.compiler.sema;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Lexical scope; lookups walk outward through parent scopes. */
public final class Scope {

    private final Scope parent;
    private final Map<String, Symbol> symbols = new LinkedHashMap<>();

    public Scope(Scope parent) {
        this.parent = parent;
    }

    public Symbol resolve(String name) {
        for (Scope s = this; s != null; s = s.parent) {
            Symbol found = s.symbols.get(name);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    public Symbol lookupLocal(String name) {
        return symbols.get(name);
    }

    public void define(Symbol symbol) {
        symbols.put(symbol.name(), symbol);
    }

    /** All visible names, innermost first (used for "did you mean" suggestions). */
    public List<String> visibleNames() {
        List<String> names = new ArrayList<>();
        for (Scope s = this; s != null; s = s.parent) {
            names.addAll(s.symbols.keySet());
        }
        return names;
    }
}
