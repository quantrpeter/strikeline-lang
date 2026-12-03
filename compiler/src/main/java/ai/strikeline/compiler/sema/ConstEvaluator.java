package ai.strikeline.compiler.sema;

import java.math.BigDecimal;
import java.math.MathContext;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

import org.antlr.v4.runtime.ParserRuleContext;

import ai.strikeline.compiler.parser.StrikeLineParser;
import ai.strikeline.compiler.parser.StrikeLineParser.AdditiveExprContext;
import ai.strikeline.compiler.parser.StrikeLineParser.ConstDeclContext;
import ai.strikeline.compiler.parser.StrikeLineParser.ExpressionContext;
import ai.strikeline.compiler.parser.StrikeLineParser.IdentPrimaryContext;
import ai.strikeline.compiler.parser.StrikeLineParser.InputDeclContext;
import ai.strikeline.compiler.parser.StrikeLineParser.LiteralContext;
import ai.strikeline.compiler.parser.StrikeLineParser.LiteralPrimaryContext;
import ai.strikeline.compiler.parser.StrikeLineParser.MetaEntryContext;
import ai.strikeline.compiler.parser.StrikeLineParser.MultiplicativeExprContext;
import ai.strikeline.compiler.parser.StrikeLineParser.ParenPrimaryContext;
import ai.strikeline.compiler.parser.StrikeLineParser.PrimaryExprContext;
import ai.strikeline.compiler.parser.StrikeLineParser.UnaryExprContext;

/**
 * Folds numeric compile-time constants: literals, {@code const} declarations and {@code input} values
 * (default value, or the declared {@code max} in {@link Mode#MAX} for optimizer buffer sizing).
 */
public final class ConstEvaluator {

    public enum Mode { DEFAULT, MAX }

    private final AnalysisResult analysis;
    private final Set<ParserRuleContext> evaluating = new HashSet<>();

    public ConstEvaluator(AnalysisResult analysis) {
        this.analysis = analysis;
    }

    public Optional<BigDecimal> evaluate(ExpressionContext expr, Mode mode) {
        if (expr == null) {
            return Optional.empty();
        }
        return switch (expr) {
            case PrimaryExprContext p -> evaluatePrimary(p, mode);
            case UnaryExprContext u -> u.op.getType() == StrikeLineParser.MINUS
                    ? evaluate(u.expression(), mode).map(BigDecimal::negate)
                    : Optional.empty();
            case AdditiveExprContext a -> binary(a.expression(0), a.expression(1), a.op.getType(), mode);
            case MultiplicativeExprContext m -> binary(m.expression(0), m.expression(1), m.op.getType(), mode);
            default -> Optional.empty();
        };
    }

    private Optional<BigDecimal> evaluatePrimary(PrimaryExprContext p, Mode mode) {
        return switch (p.primary()) {
            case LiteralPrimaryContext l -> literal(l.literal());
            case ParenPrimaryContext paren -> evaluate(paren.expression(), mode);
            case IdentPrimaryContext id -> symbol(analysis.references.get(id), mode);
            default -> Optional.empty();
        };
    }

    private Optional<BigDecimal> symbol(Symbol symbol, Mode mode) {
        if (symbol == null || symbol.decl() == null || !evaluating.add(symbol.decl())) {
            return Optional.empty();
        }
        try {
            if (symbol.kind() == Symbol.Kind.CONST && symbol.decl() instanceof ConstDeclContext c) {
                return evaluate(c.expression(), mode);
            }
            if (symbol.kind() == Symbol.Kind.INPUT && symbol.decl() instanceof InputDeclContext in) {
                if (mode == Mode.MAX && in.inputMeta() != null) {
                    for (MetaEntryContext entry : in.inputMeta().metaEntry()) {
                        if (entry.ident().getText().equals("max")) {
                            return evaluate(entry.expression(), mode);
                        }
                    }
                }
                return evaluate(in.expression(), mode);
            }
            return Optional.empty();
        } finally {
            evaluating.remove(symbol.decl());
        }
    }

    private Optional<BigDecimal> binary(ExpressionContext left, ExpressionContext right, int op, Mode mode) {
        Optional<BigDecimal> l = evaluate(left, mode);
        Optional<BigDecimal> r = evaluate(right, mode);
        if (l.isEmpty() || r.isEmpty()) {
            return Optional.empty();
        }
        BigDecimal a = l.get();
        BigDecimal b = r.get();
        return switch (op) {
            case StrikeLineParser.PLUS -> Optional.of(a.add(b));
            case StrikeLineParser.MINUS -> Optional.of(a.subtract(b));
            case StrikeLineParser.STAR -> Optional.of(a.multiply(b));
            case StrikeLineParser.SLASH -> b.signum() == 0 ? Optional.empty() : Optional.of(a.divide(b, MathContext.DECIMAL64));
            default -> Optional.empty();
        };
    }

    public static Optional<BigDecimal> literal(LiteralContext literal) {
        String text = literal.getText().replace("_", "");
        return switch (literal.getStart().getType()) {
            case StrikeLineParser.INT_LIT, StrikeLineParser.FLOAT_LIT -> Optional.of(new BigDecimal(text));
            case StrikeLineParser.DECIMAL_LIT -> Optional.of(new BigDecimal(text.substring(0, text.length() - 1)));
            default -> Optional.empty();
        };
    }
}
