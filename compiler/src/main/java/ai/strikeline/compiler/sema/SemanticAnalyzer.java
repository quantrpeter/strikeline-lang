package ai.strikeline.compiler.sema;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import org.antlr.v4.runtime.ParserRuleContext;

import ai.strikeline.compiler.diag.Diagnostic.Severity;
import ai.strikeline.compiler.diag.DiagnosticCollector;
import ai.strikeline.compiler.parser.StrikeLineParser.*;
import ai.strikeline.compiler.sema.Symbol.Kind;

/**
 * Name resolution and StrikeLine-specific safety checks:
 * <ul>
 *   <li>undefined identifiers/types, duplicate declarations, invalid assignment targets</li>
 *   <li>causal series indexing (no negative offsets → no lookahead bias)</li>
 *   <li>input metadata ranges, risk limits, event handler signatures</li>
 *   <li>FFI determinism annotations</li>
 * </ul>
 * Assigns const/input/series/state table indexes and local-variable slots for the code generator.
 */
public final class SemanticAnalyzer {

    private static final Set<String> SERIES_MEMBERS = Set.of("open", "high", "low", "close", "volume", "vwap");

    private final DiagnosticCollector diags;
    private final AnalysisResult result = new AnalysisResult();
    private final ConstEvaluator constEvaluator = new ConstEvaluator(result);
    private final Scope global = new Scope(Builtins.prelude());

    private Frame frame;
    private int loopDepth;

    private static final class Frame {
        int next;
    }

    public SemanticAnalyzer(DiagnosticCollector diags) {
        this.diags = diags;
    }

    public AnalysisResult analyze(ProgramContext program) {
        List<UnitDeclContext> units = new ArrayList<>();
        List<ConstDeclContext> globalConsts = new ArrayList<>();
        List<FunctionDeclContext> globalFunctions = new ArrayList<>();
        List<StructDeclContext> globalStructs = new ArrayList<>();

        for (TopLevelDeclContext decl : program.topLevelDecl()) {
            if (decl.importDecl() != null) {
                declareImport(decl.importDecl());
            } else if (decl.libraryDecl() != null) {
                if (result.library != null) {
                    diags.error(decl.libraryDecl(), "E0104", "Duplicate 'library' declaration");
                } else {
                    result.library = decl.libraryDecl();
                }
            } else if (decl.externBlock() != null) {
                declareExterns(decl.externBlock());
            } else if (decl.structDecl() != null) {
                declareStruct(global, decl.structDecl());
                globalStructs.add(decl.structDecl());
            } else if (decl.functionDecl() != null) {
                declareFunction(global, decl.functionDecl());
                globalFunctions.add(decl.functionDecl());
            } else if (decl.constDecl() != null) {
                declareConst(global, decl.constDecl());
                globalConsts.add(decl.constDecl());
            } else if (decl.unitDecl() != null) {
                units.add(decl.unitDecl());
            }
        }
        checkUnitPresence(units);

        globalStructs.forEach(s -> checkStruct(s, global));
        result.externBlocks.forEach(this::checkExterns);
        for (ConstDeclContext c : globalConsts) {
            checkType(c.typeRef(), global);
            checkExpr(c.expression(), global);
        }
        globalFunctions.forEach(f -> checkFunction(f, global));
        if (!units.isEmpty()) {
            result.unit = units.get(0);
            checkUnit(result.unit);
        }
        return result;
    }

    // ------------------------------------------------------------------ declarations

    private void checkUnitPresence(List<UnitDeclContext> units) {
        if (result.library != null && !units.isEmpty()) {
            diags.error(units.get(0), "E0103", "A 'library' file cannot declare a strategy or indicator");
        } else if (result.library == null && units.isEmpty()) {
            diags.add(Severity.ERROR, "E0101", "Missing strategy \"Name\" { ... } declaration", 1, 1);
        }
        for (int i = 1; i < units.size(); i++) {
            diags.error(units.get(i), "E0102", "Only one strategy or indicator may be declared per file");
        }
    }

    private void declareImport(ImportDeclContext imp) {
        result.imports.add(imp);
        boolean stringRoot = imp.importRoot().STRING_LIT() != null;
        List<String> path = new ArrayList<>();
        if (!stringRoot) {
            path.add(imp.importRoot().ident().getText());
        }
        imp.importSegment().forEach(s -> path.add(s.ident().getText()));
        if (!stringRoot && path.get(0).equals("std")) {
            if (path.size() < 2) {
                diags.error(imp, "E0309", "Import of 'std' must name a module, e.g. import std::stats;");
            } else if (!Builtins.STD_MODULES.contains(path.get(1))) {
                diags.error(imp, "E0309", "Unknown standard library module 'std::" + path.get(1) + "'"
                        + suggestion(path.get(1), Builtins.STD_MODULES));
            }
        }

        List<IdentContext> bound;
        if (imp.importSelector() != null) {
            bound = imp.importSelector().ident();
        } else if (!imp.importSegment().isEmpty()) {
            bound = List.of(imp.importSegment().getLast().ident());
        } else if (!stringRoot) {
            bound = List.of(imp.importRoot().ident());
        } else {
            bound = List.of();
        }
        for (IdentContext id : bound) {
            define(global, Symbol.of(Kind.IMPORT, id.getText(), imp, -1, null), id);
        }
    }

    private void declareExterns(ExternBlockContext block) {
        result.externBlocks.add(block);
        for (ExternFunctionContext fn : block.externFunction()) {
            define(global, Symbol.of(Kind.EXTERN_FUNCTION, fn.ident().getText(), fn, -1, null), fn.ident());
        }
    }

    private void declareStruct(Scope scope, StructDeclContext struct) {
        if (define(scope, Symbol.of(Kind.STRUCT, struct.ident().getText(), struct, -1, null), struct.ident())) {
            result.structs.add(struct);
        }
    }

    private void declareFunction(Scope scope, FunctionDeclContext fn) {
        if (define(scope, Symbol.of(Kind.FUNCTION, fn.ident().getText(), fn, -1, null), fn.ident())) {
            result.functions.add(fn);
        }
    }

    private void declareConst(Scope scope, ConstDeclContext c) {
        Symbol symbol = Symbol.of(Kind.CONST, c.ident().getText(), c, result.consts.size(), c.typeRef().getText());
        if (define(scope, symbol, c.ident())) {
            result.consts.add(symbol);
        }
    }

    private void declareSlot(Scope scope, List<Symbol> table, Kind kind, IdentContext name, ParserRuleContext decl,
                             TypeRefContext type) {
        Symbol symbol = Symbol.of(kind, name.getText(), decl, table.size(), type == null ? null : type.getText());
        if (define(scope, symbol, name)) {
            table.add(symbol);
        }
    }

    private boolean define(Scope scope, Symbol symbol, ParserRuleContext at) {
        Symbol existing = scope.lookupLocal(symbol.name());
        if (existing != null) {
            diags.error(at, "E0303", "Duplicate declaration of '" + symbol.name() + "' (already declared as "
                    + existing.describe() + ")");
            return false;
        }
        scope.define(symbol);
        return true;
    }

    // ------------------------------------------------------------------ top-level checks

    private void checkStruct(StructDeclContext struct, Scope scope) {
        Set<String> fields = new HashSet<>();
        for (StructFieldContext field : struct.structField()) {
            checkType(field.typeRef(), scope);
            if (!fields.add(field.ident().getText())) {
                diags.error(field.ident(), "E0303", "Duplicate field '" + field.ident().getText() + "' in struct '"
                        + struct.ident().getText() + "'");
            }
        }
    }

    private void checkExterns(ExternBlockContext block) {
        String abi = Literals.unquote(block.abi.getText());
        if (!abi.equals("C") && !abi.equals("python")) {
            diags.error(block.abi, "E0603", "Unsupported extern ABI \"" + abi + "\" (expected \"C\" or \"python\")");
        }
        if (abi.equals("python") && block.module == null) {
            diags.error(block.abi, "E0603",
                    "extern \"python\" requires a module: extern \"python\" from \"package.module\" { ... }");
        }
        boolean blockDeterministic = hasAttribute(block.attribute(), "deterministic");
        boolean blockImpure = hasAttribute(block.attribute(), "impure");

        for (ExternFunctionContext fn : block.externFunction()) {
            String name = fn.ident().getText();
            boolean deterministic = blockDeterministic || hasAttribute(fn.attribute(), "deterministic");
            boolean impure = blockImpure || hasAttribute(fn.attribute(), "impure");
            if (deterministic && impure) {
                diags.error(fn.ident(), "E0604", "Extern function '" + name
                        + "' cannot be both #[deterministic] and #[impure]");
            } else if (abi.equals("C") && !deterministic && !impure) {
                diags.error(fn.ident(), "E0601", "Extern \"C\" function '" + name
                        + "' must be annotated #[deterministic] or #[impure]");
            } else if (abi.equals("python") && !impure) {
                diags.error(fn.ident(), "E0602", "Extern \"python\" function '" + name
                        + "' must be #[impure] (Python calls are not replay-deterministic)");
            }
            Set<String> params = new HashSet<>();
            for (ExternParamContext p : fn.externParam()) {
                checkType(p.typeRef(), global);
                if (!params.add(p.ident().getText())) {
                    diags.error(p.ident(), "E0303", "Duplicate parameter '" + p.ident().getText() + "'");
                }
            }
            if (fn.typeRef() != null) {
                checkType(fn.typeRef(), global);
            }
        }
    }

    private void checkFunction(FunctionDeclContext fn, Scope scope) {
        Frame savedFrame = frame;
        int savedLoopDepth = loopDepth;
        frame = new Frame();
        loopDepth = 0;

        Scope fnScope = new Scope(scope);
        if (fn.parameterList() != null) {
            declareParameters(fn.parameterList(), fnScope);
        }
        if (fn.typeRef() != null) {
            checkType(fn.typeRef(), scope);
        }
        checkBlockBody(fn.block(), fnScope);
        result.frameSizes.put(fn, frame.next);

        frame = savedFrame;
        loopDepth = savedLoopDepth;
    }

    private void declareParameters(ParameterListContext params, Scope scope) {
        for (ParameterContext p : params.parameter()) {
            checkType(p.typeRef(), scope);
            Symbol symbol = Symbol.of(Kind.PARAMETER, p.ident().getText(), p, frame.next++, p.typeRef().getText());
            if (define(scope, symbol, p.ident())) {
                result.declarations.put(p, symbol);
            }
        }
    }

    // ------------------------------------------------------------------ strategy / indicator

    private void checkUnit(UnitDeclContext unit) {
        Scope unitScope = new Scope(global);
        result.maxBarsBackDeclared = hasAttribute(unit.attribute(), "max_bars_back");

        if (unit.unitParams() != null) {
            Set<String> seen = new HashSet<>();
            for (UnitParamContext p : unit.unitParams().unitParam()) {
                if (!seen.add(p.ident().getText())) {
                    diags.error(p.ident(), "E0303", "Duplicate strategy parameter '" + p.ident().getText() + "'");
                }
                checkExpr(p.expression(), global);
            }
        }

        List<RiskBlockContext> riskBlocks = new ArrayList<>();
        for (UnitMemberContext m : unit.unitMember()) {
            if (m.constDecl() != null) {
                declareConst(unitScope, m.constDecl());
            } else if (m.inputDecl() != null) {
                InputDeclContext in = m.inputDecl();
                declareSlot(unitScope, result.inputs, Kind.INPUT, in.ident(), in, in.typeRef());
            } else if (m.seriesDecl() != null) {
                SeriesDeclContext s = m.seriesDecl();
                declareSlot(unitScope, result.series, Kind.SERIES, s.ident(), s, s.typeRef());
                result.maxBarsBackDeclared |= hasAttribute(s.attribute(), "max_bars_back");
            } else if (m.stateDecl() != null) {
                StateDeclContext s = m.stateDecl();
                declareSlot(unitScope, result.states, Kind.STATE, s.ident(), s, s.typeRef());
            } else if (m.structDecl() != null) {
                declareStruct(unitScope, m.structDecl());
            } else if (m.functionDecl() != null) {
                declareFunction(unitScope, m.functionDecl());
            } else if (m.riskBlock() != null) {
                riskBlocks.add(m.riskBlock());
            }
        }
        for (int i = 1; i < riskBlocks.size(); i++) {
            diags.error(riskBlocks.get(i), "E0505", "Only one 'risk' block is allowed per strategy");
        }

        // Phase A: declarations whose initializers may be folded by later checks.
        for (UnitMemberContext m : unit.unitMember()) {
            if (m.constDecl() != null) {
                checkType(m.constDecl().typeRef(), unitScope);
                checkExpr(m.constDecl().expression(), unitScope);
            } else if (m.inputDecl() != null) {
                checkType(m.inputDecl().typeRef(), unitScope);
                checkExpr(m.inputDecl().expression(), unitScope);
                checkInputMeta(m.inputDecl(), unitScope);
            } else if (m.seriesDecl() != null) {
                if (m.seriesDecl().typeRef() != null) {
                    checkType(m.seriesDecl().typeRef(), unitScope);
                }
                checkExpr(m.seriesDecl().expression(), unitScope);
            } else if (m.stateDecl() != null) {
                checkType(m.stateDecl().typeRef(), unitScope);
                checkExpr(m.stateDecl().expression(), unitScope);
            } else if (m.structDecl() != null) {
                checkStruct(m.structDecl(), unitScope);
            } else if (m.riskBlock() != null) {
                checkRisk(m.riskBlock(), unitScope);
            }
        }

        // Phase B: executable code.
        Set<String> eventKeys = new HashSet<>();
        for (UnitMemberContext m : unit.unitMember()) {
            if (m.functionDecl() != null) {
                checkFunction(m.functionDecl(), unitScope);
            } else if (m.eventHandler() != null) {
                checkEvent(m.eventHandler(), unitScope, eventKeys);
            }
        }
    }

    private void checkInputMeta(InputDeclContext in, Scope scope) {
        if (in.inputMeta() == null) {
            return;
        }
        Map<String, MetaEntryContext> entries = new LinkedHashMap<>();
        for (MetaEntryContext entry : in.inputMeta().metaEntry()) {
            String key = entry.ident().getText();
            if (entries.putIfAbsent(key, entry) != null) {
                diags.error(entry, "E0303", "Duplicate input metadata key '" + key + "'");
                continue;
            }
            if (!Builtins.INPUT_META_KEYS.contains(key)) {
                diags.warning(entry, "W0502", "Unknown input metadata key '" + key + "' (expected one of: "
                        + String.join(", ", new TreeSet<>(Builtins.INPUT_META_KEYS)) + ")");
            }
            checkExpr(entry.expression(), scope);
        }

        String name = in.ident().getText();
        Optional<BigDecimal> min = metaValue(entries.get("min"));
        Optional<BigDecimal> max = metaValue(entries.get("max"));
        Optional<BigDecimal> step = metaValue(entries.get("step"));
        Optional<BigDecimal> def = constEvaluator.evaluate(in.expression(), ConstEvaluator.Mode.DEFAULT);

        if (min.isPresent() && max.isPresent() && min.get().compareTo(max.get()) > 0) {
            diags.error(in.inputMeta(), "E0501", "Input '" + name + "' has min (" + plain(min.get())
                    + ") greater than max (" + plain(max.get()) + ")");
        }
        if (step.isPresent() && step.get().signum() <= 0) {
            diags.error(entries.get("step"), "E0501", "Input '" + name + "' step must be positive");
        }
        if (def.isPresent()) {
            boolean belowMin = min.isPresent() && def.get().compareTo(min.get()) < 0;
            boolean aboveMax = max.isPresent() && def.get().compareTo(max.get()) > 0;
            if (belowMin || aboveMax) {
                diags.error(in.expression(), "E0501", "Default value " + plain(def.get()) + " of input '" + name
                        + "' is outside its range [" + min.map(this::plain).orElse("-inf") + ", "
                        + max.map(this::plain).orElse("+inf") + "]");
            }
        }
    }

    private Optional<BigDecimal> metaValue(MetaEntryContext entry) {
        return entry == null ? Optional.empty() : constEvaluator.evaluate(entry.expression(), ConstEvaluator.Mode.DEFAULT);
    }

    private void checkRisk(RiskBlockContext risk, Scope scope) {
        Set<String> seen = new HashSet<>();
        for (RiskEntryContext entry : risk.riskEntry()) {
            String key = entry.ident().getText();
            if (!seen.add(key)) {
                diags.error(entry, "E0504", "Duplicate risk limit '" + key + "'");
            } else if (!Builtins.RISK_KEYS.contains(key)) {
                diags.error(entry, "E0503", "Unknown risk limit '" + key + "'" + suggestion(key, Builtins.RISK_KEYS));
            }
            checkExpr(entry.expression(), scope);
        }
    }

    private void checkEvent(EventHandlerContext event, Scope unitScope, Set<String> eventKeys) {
        String name = event.ident().getText();
        if (!Builtins.EVENTS.contains(name)) {
            diags.error(event.ident(), "E0201", "Unknown event handler '" + name + "'"
                    + suggestion(name, Builtins.EVENTS) + "; declare helper functions with 'fn " + name + "(...) { ... }'");
        }

        String key;
        if (name.equals("onSchedule")) {
            if (event.argumentList() == null || event.argumentList().argument().size() != 1) {
                diags.error(event, "E0203", "onSchedule requires exactly one schedule argument, e.g. "
                        + "onSchedule(everyDay(\"15:55\", tz: \"America/New_York\"))");
            }
            if (event.argumentList() != null) {
                checkArguments(event.argumentList(), unitScope);
            }
            key = name + "(" + (event.argumentList() == null ? "" : event.argumentList().getText()) + ")";
        } else {
            if (event.argumentList() != null) {
                diags.error(event.argumentList(), "E0203", "Event handler '" + name
                        + "' parameters must be declared as 'Type name'");
            }
            int arity = event.parameterList() == null ? 0 : event.parameterList().parameter().size();
            key = name + "/" + arity;
        }
        if (!eventKeys.add(key)) {
            diags.error(event.ident(), "E0202", "Duplicate event handler '" + name + "'");
        }

        frame = new Frame();
        loopDepth = 0;
        Scope scope = new Scope(unitScope);
        if (event.parameterList() != null) {
            declareParameters(event.parameterList(), scope);
        }
        checkBlockBody(event.block(), scope);
        result.frameSizes.put(event, frame.next);
        frame = null;
    }

    // ------------------------------------------------------------------ statements

    private void checkBlockBody(BlockContext block, Scope scope) {
        for (StatementContext stmt : block.statement()) {
            checkStatement(stmt, scope);
        }
    }

    private void checkStatement(StatementContext stmt, Scope scope) {
        switch (stmt) {
            case BlockStmtContext b -> checkBlockBody(b.block(), new Scope(scope));
            case LocalVarStmtContext l -> declareLocal(l.localVarDecl().localVarDeclNoSemi(), scope);
            case IfStmtContext i -> {
                checkExpr(i.expression(), scope);
                i.statement().forEach(s -> checkStatement(s, new Scope(scope)));
            }
            case WhileStmtContext w -> {
                checkExpr(w.expression(), scope);
                loopDepth++;
                checkStatement(w.statement(), new Scope(scope));
                loopDepth--;
            }
            case ForInStmtContext f -> {
                checkExpr(f.expression(), scope);
                Scope body = new Scope(scope);
                Symbol variable = Symbol.of(Kind.LOCAL, f.ident().getText(), f, frame.next++, null);
                body.define(variable);
                result.declarations.put(f, variable);
                loopDepth++;
                checkStatement(f.statement(), body);
                loopDepth--;
            }
            case ForStmtContext f -> {
                Scope loopScope = new Scope(scope);
                if (f.forInit() != null) {
                    if (f.forInit().localVarDeclNoSemi() != null) {
                        declareLocal(f.forInit().localVarDeclNoSemi(), loopScope);
                    } else {
                        checkAssignment(f.forInit().assignment(), loopScope);
                    }
                }
                if (f.expression() != null) {
                    checkExpr(f.expression(), loopScope);
                }
                if (f.forUpdate() != null) {
                    checkAssignment(f.forUpdate().assignment(), loopScope);
                }
                loopDepth++;
                checkStatement(f.statement(), new Scope(loopScope));
                loopDepth--;
            }
            case ReturnStmtContext r -> {
                if (r.expression() != null) {
                    checkExpr(r.expression(), scope);
                }
            }
            case BreakStmtContext b -> {
                if (loopDepth == 0) {
                    diags.error(b, "E0701", "'break' outside of a loop");
                }
            }
            case ContinueStmtContext c -> {
                if (loopDepth == 0) {
                    diags.error(c, "E0701", "'continue' outside of a loop");
                }
            }
            case AssignStmtContext a -> checkAssignment(a.assignment(), scope);
            case ExprStmtContext e -> checkExpr(e.expression(), scope);
            default -> {
            }
        }
    }

    private void declareLocal(LocalVarDeclNoSemiContext decl, Scope scope) {
        if (decl.typeRef() != null) {
            checkType(decl.typeRef(), scope);
        }
        checkExpr(decl.expression(), scope);
        String type = decl.typeRef() == null ? null : decl.typeRef().getText();
        Symbol symbol = Symbol.of(Kind.LOCAL, decl.ident().getText(), decl, frame.next++, type);
        if (define(scope, symbol, decl.ident())) {
            result.declarations.put(decl, symbol);
        }
    }

    private void checkAssignment(AssignmentContext assignment, Scope scope) {
        ExpressionContext target = assignment.expression(0);
        checkExpr(target, scope);
        checkExpr(assignment.expression(1), scope);
        if (target instanceof PrimaryExprContext p && p.primary() instanceof IdentPrimaryContext id) {
            Symbol symbol = result.references.get(id);
            if (symbol != null && symbol.kind() != Kind.LOCAL && symbol.kind() != Kind.PARAMETER
                    && symbol.kind() != Kind.STATE) {
                String hint = switch (symbol.kind()) {
                    case SERIES -> "; series are recomputed every bar, use 'state' for mutable values";
                    case INPUT -> "; inputs are read-only at runtime";
                    default -> "";
                };
                diags.error(target, "E0305", "Cannot assign to " + symbol.describe() + " '" + symbol.name() + "'" + hint);
            }
        } else if (!(target instanceof MemberExprContext) && !(target instanceof IndexExprContext)) {
            diags.error(target, "E0304", "Invalid assignment target '" + target.getText() + "'");
        }
    }

    // ------------------------------------------------------------------ expressions

    private void checkExpr(ExpressionContext expr, Scope scope) {
        switch (expr) {
            case PrimaryExprContext p -> checkPrimary(p.primary(), scope);
            case CallExprContext c -> {
                checkExpr(c.expression(), scope);
                if (c.argumentList() != null) {
                    checkArguments(c.argumentList(), scope);
                }
            }
            case IndexExprContext i -> {
                checkExpr(i.expression(0), scope);
                checkExpr(i.expression(1), scope);
                checkIndex(i);
            }
            default -> {
                for (ExpressionContext child : expr.getRuleContexts(ExpressionContext.class)) {
                    checkExpr(child, scope);
                }
            }
        }
    }

    private void checkArguments(ArgumentListContext args, Scope scope) {
        Set<String> names = new HashSet<>();
        boolean sawNamed = false;
        for (ArgumentContext arg : args.argument()) {
            if (arg.ident() != null) {
                sawNamed = true;
                if (!names.add(arg.ident().getText())) {
                    diags.error(arg, "E0303", "Duplicate named argument '" + arg.ident().getText() + "'");
                }
            } else if (sawNamed) {
                diags.error(arg, "E0308", "Positional argument cannot follow a named argument");
            }
            checkExpr(arg.expression(), scope);
        }
    }

    private void checkPrimary(PrimaryContext primary, Scope scope) {
        switch (primary) {
            case IdentPrimaryContext id -> {
                String name = id.getText();
                Symbol symbol = scope.resolve(name);
                if (symbol == null) {
                    diags.error(id, "E0301", "Undefined identifier '" + name + "'" + suggestion(name, scope.visibleNames()));
                } else {
                    result.references.put(id, symbol);
                }
            }
            case ParenPrimaryContext p -> checkExpr(p.expression(), scope);
            case ArrayLiteralContext a -> a.expression().forEach(e -> checkExpr(e, scope));
            case ObjectLiteralContext o -> checkFields(o.fieldInit(), scope);
            case StructLiteralContext s -> {
                String name = s.ident().getText();
                Symbol target = scope.resolve(name);
                if (target == null) {
                    diags.error(s.ident(), "E0301", "Undefined struct '" + name + "'" + suggestion(name, scope.visibleNames()));
                } else if (target.kind() != Kind.STRUCT && target.kind() != Kind.IMPORT) {
                    diags.error(s.ident(), "E0306", "'" + name + "' is a " + target.describe() + ", not a struct");
                }
                checkFields(s.fieldInit(), scope);
            }
            default -> {
            }
        }
    }

    private void checkFields(List<FieldInitContext> fields, Scope scope) {
        Set<String> keys = new HashSet<>();
        for (FieldInitContext field : fields) {
            String key = fieldKey(field);
            if (!keys.add(key)) {
                diags.error(field, "E0303", "Duplicate field '" + key + "'");
            }
            checkExpr(field.expression(), scope);
        }
    }

    private void checkIndex(IndexExprContext index) {
        boolean seriesTarget = isSeriesLike(index.expression(0));
        ExpressionContext offsetExpr = index.expression(1);
        Optional<BigDecimal> offset = constEvaluator.evaluate(offsetExpr, ConstEvaluator.Mode.DEFAULT);
        if (offset.isPresent()) {
            BigDecimal value = offset.get();
            if (value.signum() < 0) {
                String message = seriesTarget
                        ? "Non-causal negative series offset " + plain(value) + ": '" + index.getText()
                          + "' would read future bars (offsets must be >= 0)"
                        : "Negative index " + plain(value) + " in '" + index.getText() + "'";
                diags.error(offsetExpr, "E0401", message);
            } else if (seriesTarget && value.stripTrailingZeros().scale() > 0) {
                diags.error(offsetExpr, "E0402", "Series offset must be an integer, got " + plain(value));
            }
        } else if (seriesTarget && !result.maxBarsBackDeclared) {
            diags.warning(offsetExpr, "W0402", "Dynamic series offset in '" + index.getText()
                    + "' cannot be bounded at compile time; annotate the strategy with #[max_bars_back(n)]");
        }
    }

    private boolean isSeriesLike(ExpressionContext expr) {
        return switch (expr) {
            case PrimaryExprContext p when p.primary() instanceof IdentPrimaryContext id -> {
                Symbol symbol = result.references.get(id);
                yield symbol != null && symbol.isSeries();
            }
            case PrimaryExprContext p when p.primary() instanceof ParenPrimaryContext paren ->
                    isSeriesLike(paren.expression());
            case MemberExprContext m -> SERIES_MEMBERS.contains(m.ident().getText());
            case CallExprContext c when c.expression() instanceof PrimaryExprContext p
                    && p.primary() instanceof IdentPrimaryContext id -> {
                Symbol symbol = result.references.get(id);
                yield symbol != null && symbol.kind() == Kind.BUILTIN && WarmupAnalyzer.isIndicator(symbol.name());
            }
            default -> false;
        };
    }

    // ------------------------------------------------------------------ types

    private void checkType(TypeRefContext type, Scope scope) {
        List<IdentContext> parts = type.qualifiedName().ident();
        String head = parts.get(0).getText();
        Symbol symbol = scope.resolve(head);
        if (parts.size() == 1) {
            boolean isType = symbol != null && (symbol.kind() == Kind.STRUCT || symbol.kind() == Kind.IMPORT
                    || (symbol.kind() == Kind.BUILTIN && symbol.category() == Builtins.Category.TYPE));
            if (!isType) {
                diags.error(type, "E0302", "Unknown type '" + head + "'" + suggestion(head, scope.visibleNames()));
            }
        } else {
            boolean isModule = symbol != null && (symbol.kind() == Kind.IMPORT
                    || (symbol.kind() == Kind.BUILTIN && symbol.category() == Builtins.Category.NAMESPACE));
            if (!isModule) {
                diags.error(type, "E0302", "Unknown type '" + type.qualifiedName().getText() + "': '" + head
                        + "' is not an imported module");
            }
        }
        if (type.typeArguments() != null) {
            type.typeArguments().typeRef().forEach(arg -> checkType(arg, scope));
        }
    }

    // ------------------------------------------------------------------ helpers

    public static boolean hasAttribute(List<AttributeContext> attributes, String name) {
        return attributes.stream()
                .flatMap(a -> a.attributeItem().stream())
                .anyMatch(item -> item.ident().getText().equals(name));
    }

    public static String fieldKey(FieldInitContext field) {
        return field.ident() != null ? field.ident().getText() : Literals.unquote(field.STRING_LIT().getText());
    }

    private String plain(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }

    private static String suggestion(String name, Collection<String> candidates) {
        String best = null;
        int bestDistance = Math.max(1, name.length() / 3) + 1;
        for (String candidate : candidates) {
            int distance = Literals.editDistance(name, candidate);
            if (distance < bestDistance && !candidate.equals(name)) {
                best = candidate;
                bestDistance = distance;
            }
        }
        return best == null ? "" : "; did you mean '" + best + "'?";
    }
}
