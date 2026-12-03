package ai.strikeline.compiler.sema;

import org.antlr.v4.runtime.ParserRuleContext;

/**
 * A resolved name. {@code index} is the slot within its table: const/input/series/state tables for unit-level
 * symbols, and the local-variable slot for parameters and locals.
 */
public record Symbol(Kind kind, String name, ParserRuleContext decl, int index, String type,
                     Builtins.Category category) {

    public enum Kind {
        BUILTIN, IMPORT, STRUCT, FUNCTION, EXTERN_FUNCTION, CONST, INPUT, SERIES, STATE, PARAMETER, LOCAL
    }

    public static Symbol builtin(String name, Builtins.Category category) {
        return new Symbol(Kind.BUILTIN, name, null, -1, null, category);
    }

    public static Symbol of(Kind kind, String name, ParserRuleContext decl, int index, String type) {
        return new Symbol(kind, name, decl, index, type, null);
    }

    public boolean isSeries() {
        return kind == Kind.SERIES || (kind == Kind.BUILTIN && category == Builtins.Category.SERIES);
    }

    public String describe() {
        return switch (kind) {
            case BUILTIN -> "built-in " + category.name().toLowerCase();
            case EXTERN_FUNCTION -> "extern function";
            default -> kind.name().toLowerCase();
        };
    }
}
