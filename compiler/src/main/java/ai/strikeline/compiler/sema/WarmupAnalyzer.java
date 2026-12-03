package ai.strikeline.compiler.sema;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.antlr.v4.runtime.ParserRuleContext;
import org.antlr.v4.runtime.tree.ParseTree;
import org.antlr.v4.runtime.tree.Trees;

import ai.strikeline.compiler.diag.DiagnosticCollector;
import ai.strikeline.compiler.parser.StrikeLineParser;
import ai.strikeline.compiler.parser.StrikeLineParser.*;

/**
 * Infers the minimum number of bars a strategy needs before every series is valid ("warmup"), e.g.
 * {@code Highest(high, 20)} referenced as {@code upper[1]} needs 21 bars. Computed for input defaults and for
 * input {@code max} values (ring-buffer capacity for optimizer sweeps).
 */
public final class WarmupAnalyzer {

    public static final int UNKNOWN = -1;

    /** @param seriesBars bars required per unit {@code var} (input defaults), {@link #UNKNOWN} if dynamic */
    public record Result(int warmupBars, int maxWarmupBars, Map<String, Integer> seriesBars) {
    }

    /** Window indicator: period argument index (-1 = last argument), default period, extra bars. */
    private record Spec(int periodIndex, int defaultPeriod, int extra) {
    }

    private static final Map<String, Spec> WINDOW = Map.ofEntries(
            Map.entry("SMA", new Spec(1, 0, 0)),
            Map.entry("EMA", new Spec(1, 0, 0)),
            Map.entry("WMA", new Spec(1, 0, 0)),
            Map.entry("Highest", new Spec(1, 0, 0)),
            Map.entry("Lowest", new Spec(1, 0, 0)),
            Map.entry("StdDev", new Spec(1, 20, 0)),
            Map.entry("RSI", new Spec(1, 14, 1)),
            Map.entry("ATR", new Spec(-1, 14, 1)),
            Map.entry("BollingerBands", new Spec(1, 20, 0)),
            Map.entry("Donchian", new Spec(-1, 20, 0)),
            Map.entry("Supertrend", new Spec(0, 10, 1)),
            Map.entry("stddev", new Spec(1, 0, 0)),
            Map.entry("variance", new Spec(1, 0, 0)),
            Map.entry("zscore", new Spec(1, 0, 0)),
            Map.entry("percentileRank", new Spec(1, 0, 0)),
            Map.entry("halfLife", new Spec(1, 0, 0)),
            Map.entry("hurstExponent", new Spec(1, 0, 0)),
            Map.entry("adfStat", new Spec(1, 0, 0)),
            Map.entry("olsBeta", new Spec(2, 0, 0)),
            Map.entry("correlation", new Spec(2, 0, 0)),
            Map.entry("covariance", new Spec(2, 0, 0)));

    private static final Set<String> CROSS = Set.of("crossOver", "crossUnder");
    private static final Set<String> SERIES_MEMBERS = Set.of("open", "high", "low", "close", "volume", "vwap");

    private final AnalysisResult analysis;
    private final DiagnosticCollector diags;
    private final ConstEvaluator evaluator;
    private final Map<Symbol, Integer> memo = new HashMap<>();
    private final Set<Symbol> inProgress = new HashSet<>();
    private final Set<ParserRuleContext> reported = new HashSet<>();
    private ConstEvaluator.Mode mode = ConstEvaluator.Mode.DEFAULT;

    public WarmupAnalyzer(AnalysisResult analysis, DiagnosticCollector diags) {
        this.analysis = analysis;
        this.diags = diags;
        this.evaluator = new ConstEvaluator(analysis);
    }

    public static boolean isIndicator(String name) {
        return WINDOW.containsKey(name) || CROSS.contains(name) || name.equals("MACD");
    }

    public Result analyze() {
        if (analysis.unit == null) {
            return new Result(0, 0, Map.of());
        }
        Integer warmup = compute(ConstEvaluator.Mode.DEFAULT);
        Map<String, Integer> seriesBars = new LinkedHashMap<>();
        for (Symbol s : analysis.series) {
            Integer bars = memo.get(s);
            seriesBars.put(s.name(), bars == null ? UNKNOWN : bars);
        }
        Integer maxWarmup = compute(ConstEvaluator.Mode.MAX);
        return new Result(warmup == null ? UNKNOWN : warmup, maxWarmup == null ? UNKNOWN : maxWarmup, seriesBars);
    }

    private Integer compute(ConstEvaluator.Mode computeMode) {
        mode = computeMode;
        memo.clear();
        Integer total = 0;
        for (Symbol s : analysis.series) {
            total = max(total, seriesBars(s));
        }
        for (UnitMemberContext member : analysis.unit.unitMember()) {
            ParserRuleContext body = member.eventHandler() != null ? member.eventHandler() : member.functionDecl();
            if (body == null) {
                continue;
            }
            for (ParseTree node : Trees.findAllRuleNodes(body, StrikeLineParser.RULE_expression)) {
                if (!(node.getParent() instanceof ExpressionContext)) {
                    total = max(total, bars((ExpressionContext) node));
                }
            }
        }
        return total;
    }

    private Integer seriesBars(Symbol series) {
        if (memo.containsKey(series)) {
            return memo.get(series);
        }
        if (!inProgress.add(series)) {
            return 0;
        }
        Integer bars = bars(((SeriesDeclContext) series.decl()).expression());
        inProgress.remove(series);
        memo.put(series, bars);
        return bars;
    }

    private Integer bars(ExpressionContext expr) {
        return switch (expr) {
            case PrimaryExprContext p -> primaryBars(p.primary());
            case MemberExprContext m -> SERIES_MEMBERS.contains(m.ident().getText())
                    ? max(1, bars(m.expression()))
                    : bars(m.expression());
            case SafeMemberExprContext m -> bars(m.expression());
            case PathExprContext p -> 0;
            case CallExprContext c -> callBars(c);
            case IndexExprContext i -> indexBars(i);
            default -> maxOf(expr.getRuleContexts(ExpressionContext.class));
        };
    }

    private Integer primaryBars(PrimaryContext primary) {
        return switch (primary) {
            case IdentPrimaryContext id -> {
                Symbol s = analysis.references.get(id);
                if (s == null) {
                    yield 0;
                }
                if (s.kind() == Symbol.Kind.SERIES) {
                    yield seriesBars(s);
                }
                yield s.isSeries() ? 1 : 0;
            }
            case ParenPrimaryContext p -> bars(p.expression());
            case ArrayLiteralContext a -> maxOf(a.expression());
            case ObjectLiteralContext o -> maxOf(o.fieldInit().stream().map(FieldInitContext::expression).toList());
            case StructLiteralContext s -> maxOf(s.fieldInit().stream().map(FieldInitContext::expression).toList());
            default -> 0;
        };
    }

    private Integer indexBars(IndexExprContext index) {
        Integer target = bars(index.expression(0));
        if (target == null) {
            return null;
        }
        Optional<BigDecimal> offset = evaluator.evaluate(index.expression(1), mode);
        if (target == 0) {
            return bars(index.expression(1));
        }
        return offset.map(o -> target + Math.max(0, o.intValue())).orElse(null);
    }

    private Integer callBars(CallExprContext call) {
        List<ExpressionContext> args = call.argumentList() == null ? List.of()
                : call.argumentList().argument().stream().map(ArgumentContext::expression).toList();
        String name = calleeName(call.expression());

        if (name == null && call.expression() instanceof MemberExprContext m
                && m.ident().getText().equals("window") && args.size() == 1) {
            Integer base = bars(m.expression());
            Integer n = period(args.get(0));
            return base == null || n == null ? null : Math.max(base, 1) + n - 1;
        }
        if (name != null && CROSS.contains(name)) {
            Integer inner = maxOf(args);
            return inner == null ? null : inner + 1;
        }
        if (name != null && name.equals("MACD")) {
            Integer base = args.isEmpty() ? 1 : max(1, bars(args.get(0)));
            Integer slow = args.size() > 2 ? period(args.get(2)) : Integer.valueOf(26);
            Integer signal = args.size() > 3 ? period(args.get(3)) : Integer.valueOf(9);
            return base == null || slow == null || signal == null ? null : base + slow + signal - 2;
        }
        if (name != null && WINDOW.containsKey(name)) {
            Spec spec = WINDOW.get(name);
            int idx = spec.periodIndex() < 0 ? args.size() - 1 : spec.periodIndex();
            Integer period;
            if (idx >= 0 && idx < args.size()) {
                period = period(args.get(idx));
            } else {
                period = spec.defaultPeriod() > 0 ? spec.defaultPeriod() : 1;
                idx = -1;
            }
            Integer base = 1;
            for (int i = 0; i < args.size(); i++) {
                if (i != idx) {
                    base = max(base, bars(args.get(i)));
                }
            }
            return base == null || period == null ? null : base + period - 1 + spec.extra();
        }
        return max(bars(call.expression()), maxOf(args));
    }

    private String calleeName(ExpressionContext callee) {
        if (callee instanceof PrimaryExprContext p && p.primary() instanceof IdentPrimaryContext id) {
            Symbol s = analysis.references.get(id);
            if (s != null && (s.kind() == Symbol.Kind.BUILTIN || s.kind() == Symbol.Kind.IMPORT)) {
                return s.name();
            }
        }
        return null;
    }

    private Integer period(ExpressionContext arg) {
        Optional<BigDecimal> value = evaluator.evaluate(arg, mode);
        if (value.isEmpty()) {
            if (mode == ConstEvaluator.Mode.DEFAULT && reported.add(arg)) {
                diags.warning(arg, "W0403", "Indicator period '" + arg.getText()
                        + "' is not a compile-time constant; warmup cannot be inferred");
            }
            return null;
        }
        return Math.max(1, value.get().intValue());
    }

    private Integer maxOf(List<? extends ExpressionContext> exprs) {
        Integer result = 0;
        for (ExpressionContext e : exprs) {
            result = max(result, bars(e));
        }
        return result;
    }

    private static Integer max(Integer a, Integer b) {
        return a == null || b == null ? null : Math.max(a, b);
    }
}
