package ai.strikeline.compiler.codegen;

import static java.lang.constant.ConstantDescs.CD_Boolean;
import static java.lang.constant.ConstantDescs.CD_CallSite;
import static java.lang.constant.ConstantDescs.CD_Double;
import static java.lang.constant.ConstantDescs.CD_Long;
import static java.lang.constant.ConstantDescs.CD_MethodHandles_Lookup;
import static java.lang.constant.ConstantDescs.CD_MethodType;
import static java.lang.constant.ConstantDescs.CD_Object;
import static java.lang.constant.ConstantDescs.CD_String;
import static java.lang.constant.ConstantDescs.CD_boolean;
import static java.lang.constant.ConstantDescs.CD_double;
import static java.lang.constant.ConstantDescs.CD_int;
import static java.lang.constant.ConstantDescs.CD_long;
import static java.lang.constant.ConstantDescs.CD_void;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Label;
import java.lang.classfile.attribute.SourceFileAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDesc;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicCallSiteDesc;
import java.lang.constant.MethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import org.antlr.v4.runtime.ParserRuleContext;

import ai.strikeline.compiler.parser.StrikeLineParser;
import ai.strikeline.compiler.parser.StrikeLineParser.*;
import ai.strikeline.compiler.sema.AnalysisResult;
import ai.strikeline.compiler.sema.Literals;
import ai.strikeline.compiler.sema.SemanticAnalyzer;
import ai.strikeline.compiler.sema.Symbol;
import ai.strikeline.compiler.sema.WarmupAnalyzer;

/**
 * Compiles an analyzed StrikeLine parse tree directly to a JVM class file.
 * <ul>
 *   <li>Every initializer expression, function and event handler becomes a private static method taking
 *       {@code StrategyContext} plus one {@code Object} per parameter; locals live in JVM local slots.</li>
 *   <li>All values are {@code Object}s; operators call {@code ai.strikeline.runtime.Rt}, and calls and
 *       array/object/struct literals use {@code invokedynamic} so each call site owns its indicator state.</li>
 *   <li>{@code $define(StrategyDefinition)} registers the inputs, series, state, events and functions with the
 *       runtime; {@code main} and {@code run} hand the class to {@code StrikeLineRuntime}.</li>
 * </ul>
 * Must only run when analysis reported no errors.
 */
public final class JvmCodeGenerator {

    private static final ClassDesc CD_CONTEXT = ClassDesc.of("ai.strikeline.runtime.StrategyContext");
    private static final ClassDesc CD_DEFINITION = ClassDesc.of("ai.strikeline.runtime.StrategyDefinition");
    private static final ClassDesc CD_RT = ClassDesc.of("ai.strikeline.runtime.Rt");
    private static final ClassDesc CD_RUNTIME = ClassDesc.of("ai.strikeline.runtime.StrikeLineRuntime");
    private static final ClassDesc CD_PRINT_STREAM = ClassDesc.of("java.io.PrintStream");
    private static final ClassDesc CD_METHOD_HANDLES = ClassDesc.of("java.lang.invoke.MethodHandles");

    private static final MethodTypeDesc MT_UNARY = MethodTypeDesc.of(CD_Object, CD_Object);
    private static final MethodTypeDesc MT_BINARY = MethodTypeDesc.of(CD_Object, CD_Object, CD_Object);
    private static final MethodTypeDesc MT_TEST = MethodTypeDesc.of(CD_boolean, CD_Object);
    private static final MethodTypeDesc MT_LOAD_SLOT = MethodTypeDesc.of(CD_Object, CD_int);
    private static final MethodTypeDesc MT_MEMBER = MethodTypeDesc.of(CD_Object, CD_Object, CD_String);
    private static final MethodTypeDesc MT_FROM_STRING = MethodTypeDesc.of(CD_Object, CD_String);

    private static final DirectMethodHandleDesc BSM_CALL = bootstrap("bootstrapCall", false);
    private static final DirectMethodHandleDesc BSM_CALL_KW = bootstrap("bootstrapCallKw", true);
    private static final DirectMethodHandleDesc BSM_ARRAY = bootstrap("bootstrapArray", false);
    private static final DirectMethodHandleDesc BSM_OBJECT = bootstrap("bootstrapObject", true);
    private static final DirectMethodHandleDesc BSM_STRUCT = bootstrap("bootstrapStruct", true);

    private record MethodSpec(String name, int params, int maxLocals, Consumer<MethodEmitter> body) {
    }

    private record Loop(Label breakTarget, Label continueTarget) {
    }

    private final AnalysisResult analysis;
    private final WarmupAnalyzer.Result warmup;
    private final String sourceName;
    private final ClassDesc self;
    private final Set<String> methodNames = new HashSet<>(Set.of("main", "run", "$define"));
    private final Map<ParserRuleContext, String> functionMethods = new HashMap<>();
    private final List<MethodSpec> methods = new ArrayList<>();
    private final List<Consumer<CodeBuilder>> definitions = new ArrayList<>();

    private JvmCodeGenerator(AnalysisResult analysis, WarmupAnalyzer.Result warmup, String sourceName,
                             String className) {
        this.analysis = analysis;
        this.warmup = warmup;
        this.sourceName = sourceName;
        this.self = ClassDesc.of(className);
    }

    /** Generates the class file bytes for {@code className} (a binary name, e.g. {@code MA_Crossover}). */
    public static byte[] generate(AnalysisResult analysis, WarmupAnalyzer.Result warmup, String sourceName,
                                  String className) {
        return new JvmCodeGenerator(analysis, warmup, sourceName, className).generate();
    }

    /** Derives a valid Java class name from a source file name, e.g. {@code dir/Multi-TF.sl → Multi_TF}. */
    public static String classNameFor(String sourceName) {
        String base = fileName(sourceName);
        if (base.endsWith(".sl")) {
            base = base.substring(0, base.length() - 3);
        }
        StringBuilder name = new StringBuilder();
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            name.append(Character.isJavaIdentifierPart(c) ? c : '_');
        }
        if (name.isEmpty() || !Character.isJavaIdentifierStart(name.charAt(0))) {
            name.insert(0, '_');
        }
        return name.toString();
    }

    private static String fileName(String path) {
        return path.substring(Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')) + 1);
    }

    // ------------------------------------------------------------------ class layout

    private byte[] generate() {
        describeModule();
        return ClassFile.of().build(self, cb -> {
            cb.withVersion(ClassFile.JAVA_25_VERSION, 0);
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            cb.withSuperclass(CD_Object);
            cb.with(SourceFileAttribute.of(fileName(sourceName)));

            cb.withMethodBody("main", MethodTypeDesc.of(CD_void, CD_String.arrayType()),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> {
                        code.invokestatic(CD_METHOD_HANDLES, "lookup", MethodTypeDesc.of(CD_MethodHandles_Lookup));
                        code.aload(0);
                        code.invokestatic(CD_RUNTIME, "launch",
                                MethodTypeDesc.of(CD_void, CD_MethodHandles_Lookup, CD_String.arrayType()));
                        code.return_();
                    });

            // Embedding entry point: run(args, out, err) returns the exit status instead of exiting.
            cb.withMethodBody("run", MethodTypeDesc.of(CD_int, CD_String.arrayType(), CD_PRINT_STREAM, CD_PRINT_STREAM),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> {
                        code.invokestatic(CD_METHOD_HANDLES, "lookup", MethodTypeDesc.of(CD_MethodHandles_Lookup));
                        code.aload(0);
                        code.aload(1);
                        code.aload(2);
                        code.invokestatic(CD_RUNTIME, "run", MethodTypeDesc.of(CD_int, CD_MethodHandles_Lookup,
                                CD_String.arrayType(), CD_PRINT_STREAM, CD_PRINT_STREAM));
                        code.ireturn();
                    });

            cb.withMethodBody("$define", MethodTypeDesc.of(CD_void, CD_DEFINITION),
                    ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, code -> {
                        definitions.forEach(d -> d.accept(code));
                        code.return_();
                    });

            for (MethodSpec spec : methods) {
                ClassDesc[] params = new ClassDesc[spec.params() + 1];
                params[0] = CD_CONTEXT;
                for (int i = 1; i < params.length; i++) {
                    params[i] = CD_Object;
                }
                cb.withMethodBody(spec.name(), MethodTypeDesc.of(CD_Object, params),
                        ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, code -> {
                            // JVM slot 0 = ctx; StrikeLine local n = slot n + 1. Locals start as na so every path verifies.
                            for (int local = spec.params(); local < spec.maxLocals(); local++) {
                                code.aconst_null();
                                code.astore(local + 1);
                            }
                            spec.body().accept(new MethodEmitter(code));
                        });
            }
        });
    }

    /** Collects the methods to generate and the {@code $define} registrations, in declaration order. */
    private void describeModule() {
        for (FunctionDeclContext fn : analysis.functions) {
            functionMethods.put(fn, unique("fn$" + fn.ident().getText()));
        }

        UnitDeclContext unit = analysis.unit;
        String kind = unit == null ? "library"
                : unit.kind.getType() == StrikeLineParser.STRATEGY ? "strategy" : "indicator";
        String unitName = unit != null ? Literals.unquote(unit.name.getText())
                : analysis.library != null ? Literals.unquote(analysis.library.STRING_LIT().getText()) : "";
        define("unit", kind, unitName, warmup.warmupBars(), warmup.maxWarmupBars());

        for (ImportDeclContext imp : analysis.imports) {
            importedNames(imp).forEach(name -> define("importName", name));
        }
        for (ExternBlockContext block : analysis.externBlocks) {
            block.externFunction().forEach(fn -> define("extern", fn.ident().getText()));
        }
        if (unit != null && unit.unitParams() != null) {
            for (UnitParamContext p : unit.unitParams().unitParam()) {
                String name = p.ident().getText();
                define("header", name, expressionMethod("header$" + name, p.expression()));
            }
        }
        for (Symbol c : analysis.consts) {
            ExpressionContext init = ((ConstDeclContext) c.decl()).expression();
            define("constant", c.name(), c.type(), expressionMethod("const$" + c.name(), init));
        }
        for (Symbol in : analysis.inputs) {
            InputDeclContext decl = (InputDeclContext) in.decl();
            define("input", in.name(), in.type(), expressionMethod("input$" + in.name(), decl.expression()));
            if (decl.inputMeta() != null) {
                for (MetaEntryContext entry : decl.inputMeta().metaEntry()) {
                    String key = entry.ident().getText();
                    define("inputMeta", in.name(), key,
                            expressionMethod("input$" + in.name() + "$" + key, entry.expression()));
                }
            }
        }
        for (Symbol s : analysis.series) {
            ExpressionContext init = ((SeriesDeclContext) s.decl()).expression();
            define("series", s.name(), s.type(), expressionMethod("series$" + s.name(), init));
        }
        for (Symbol s : analysis.states) {
            ExpressionContext init = ((StateDeclContext) s.decl()).expression();
            define("state", s.name(), s.type(), expressionMethod("state$" + s.name(), init));
        }
        if (unit != null) {
            boolean riskSeen = false;
            for (UnitMemberContext member : unit.unitMember()) {
                if (member.riskBlock() != null && !riskSeen) {
                    riskSeen = true;
                    for (RiskEntryContext entry : member.riskBlock().riskEntry()) {
                        String key = entry.ident().getText();
                        define("risk", key, expressionMethod("risk$" + key, entry.expression()));
                    }
                } else if (member.eventHandler() != null) {
                    describeEvent(member.eventHandler());
                }
            }
        }
        for (FunctionDeclContext fn : analysis.functions) {
            List<String> params = fn.parameterList() == null ? List.of()
                    : fn.parameterList().parameter().stream().map(p -> p.ident().getText()).toList();
            String method = functionMethods.get(fn);
            methods.add(new MethodSpec(method, params.size(), analysis.frameSizes.get(fn), em -> {
                em.block(fn.block());
                em.returnNa();
            }));
            define("function", method, fn.ident().getText(), String.join(",", params));
        }
    }

    private void describeEvent(EventHandlerContext event) {
        String name = event.ident().getText();
        String schedule = event.argumentList() == null ? null
                : expressionMethod(name + "$schedule", event.argumentList().argument(0).expression());
        int arity = event.parameterList() == null ? 0 : event.parameterList().parameter().size();
        String method = unique(name);
        methods.add(new MethodSpec(method, arity, analysis.frameSizes.get(event), em -> {
            em.block(event.block());
            em.returnNa();
        }));
        define("event", name, method, arity, schedule);
    }

    private static List<String> importedNames(ImportDeclContext imp) {
        if (imp.importSelector() != null) {
            return imp.importSelector().ident().stream().map(IdentContext::getText).toList();
        }
        if (!imp.importSegment().isEmpty()) {
            return List.of(imp.importSegment().getLast().ident().getText());
        }
        return imp.importRoot().ident() != null ? List.of(imp.importRoot().ident().getText()) : List.of();
    }

    private String expressionMethod(String baseName, ExpressionContext expr) {
        String name = unique(baseName);
        methods.add(new MethodSpec(name, 0, 0, em -> {
            em.expr(expr);
            em.code.areturn();
        }));
        return name;
    }

    private String unique(String base) {
        String name = base;
        for (int i = 2; !methodNames.add(name); i++) {
            name = base + "$" + i;
        }
        return name;
    }

    /** Records a {@code StrategyDefinition} call; arguments are {@link String} (or {@code null}) and {@link Integer}. */
    private void define(String method, Object... args) {
        ClassDesc[] types = new ClassDesc[args.length];
        for (int i = 0; i < args.length; i++) {
            types[i] = args[i] instanceof Integer ? CD_int : CD_String;
        }
        MethodTypeDesc type = MethodTypeDesc.of(CD_void, types);
        definitions.add(code -> {
            code.aload(0);
            for (Object arg : args) {
                if (arg == null) {
                    code.aconst_null();
                } else {
                    code.loadConstant((ConstantDesc) arg);
                }
            }
            code.invokevirtual(CD_DEFINITION, method, type);
        });
    }

    // ------------------------------------------------------------------ method bodies

    private final class MethodEmitter {

        final CodeBuilder code;
        private final Deque<Loop> loops = new ArrayDeque<>();

        MethodEmitter(CodeBuilder code) {
            this.code = code;
        }

        void returnNa() {
            code.aconst_null();
            code.areturn();
        }

        void block(BlockContext block) {
            block.statement().forEach(this::statement);
        }

        private void statement(StatementContext stmt) {
            switch (stmt) {
                case BlockStmtContext b -> block(b.block());
                case LocalVarStmtContext l -> local(l.localVarDecl().localVarDeclNoSemi());
                case IfStmtContext i -> {
                    Label otherwise = code.newLabel();
                    condition(i.expression());
                    code.ifeq(otherwise);
                    statement(i.statement(0));
                    if (i.statement().size() > 1) {
                        Label end = code.newLabel();
                        code.goto_(end);
                        code.labelBinding(otherwise);
                        statement(i.statement(1));
                        code.labelBinding(end);
                    } else {
                        code.labelBinding(otherwise);
                    }
                }
                case WhileStmtContext w -> {
                    Label top = code.newLabel();
                    Label end = code.newLabel();
                    code.labelBinding(top);
                    condition(w.expression());
                    code.ifeq(end);
                    loopBody(w.statement(), end, top);
                    code.goto_(top);
                    code.labelBinding(end);
                }
                case ForInStmtContext f -> {
                    // The iterator stays on the operand stack for the whole loop and is popped at `end`.
                    Label next = code.newLabel();
                    Label end = code.newLabel();
                    expr(f.expression());
                    code.invokestatic(CD_RT, "iter", MT_UNARY);
                    code.labelBinding(next);
                    code.dup();
                    code.invokestatic(CD_RT, "hasNext", MT_TEST);
                    code.ifeq(end);
                    code.dup();
                    code.invokestatic(CD_RT, "next", MT_UNARY);
                    code.astore(analysis.declarations.get(f).index() + 1);
                    loopBody(f.statement(), end, next);
                    code.goto_(next);
                    code.labelBinding(end);
                    code.pop();
                }
                case ForStmtContext f -> {
                    if (f.forInit() != null) {
                        if (f.forInit().localVarDeclNoSemi() != null) {
                            local(f.forInit().localVarDeclNoSemi());
                        } else {
                            assignment(f.forInit().assignment());
                        }
                    }
                    Label top = code.newLabel();
                    Label update = code.newLabel();
                    Label end = code.newLabel();
                    code.labelBinding(top);
                    if (f.expression() != null) {
                        condition(f.expression());
                        code.ifeq(end);
                    }
                    loopBody(f.statement(), end, update);
                    code.labelBinding(update);
                    if (f.forUpdate() != null) {
                        assignment(f.forUpdate().assignment());
                    }
                    code.goto_(top);
                    code.labelBinding(end);
                }
                case ReturnStmtContext r -> {
                    if (r.expression() != null) {
                        expr(r.expression());
                        code.areturn();
                    } else {
                        returnNa();
                    }
                }
                case BreakStmtContext b -> code.goto_(loops.peek().breakTarget());
                case ContinueStmtContext c -> code.goto_(loops.peek().continueTarget());
                case AssignStmtContext a -> assignment(a.assignment());
                case ExprStmtContext e -> {
                    expr(e.expression());
                    code.pop();
                }
                default -> {
                }
            }
        }

        private void loopBody(StatementContext body, Label breakTarget, Label continueTarget) {
            loops.push(new Loop(breakTarget, continueTarget));
            statement(body);
            loops.pop();
        }

        private void condition(ExpressionContext expr) {
            expr(expr);
            code.invokestatic(CD_RT, "truthy", MT_TEST);
        }

        private void local(LocalVarDeclNoSemiContext decl) {
            expr(decl.expression());
            code.astore(analysis.declarations.get(decl).index() + 1);
        }

        private void assignment(AssignmentContext assignment) {
            ExpressionContext target = assignment.expression(0);
            ExpressionContext value = assignment.expression(1);
            String compound = switch (assignment.assignOp().getStart().getType()) {
                case StrikeLineParser.PLUS_ASSIGN -> "add";
                case StrikeLineParser.MINUS_ASSIGN -> "sub";
                case StrikeLineParser.STAR_ASSIGN -> "mul";
                case StrikeLineParser.SLASH_ASSIGN -> "div";
                default -> null;
            };

            if (target instanceof PrimaryExprContext p && p.primary() instanceof IdentPrimaryContext id) {
                Symbol symbol = analysis.references.get(id);
                if (compound != null) {
                    load(symbol);
                    expr(value);
                    code.invokestatic(CD_RT, compound, MT_BINARY);
                } else {
                    expr(value);
                }
                if (symbol.kind() == Symbol.Kind.STATE) {
                    code.aload(0);
                    code.swap();
                    code.loadConstant(symbol.index());
                    code.invokevirtual(CD_CONTEXT, "setState", MethodTypeDesc.of(CD_void, CD_Object, CD_int));
                } else {
                    code.astore(symbol.index() + 1);
                }
            } else if (target instanceof MemberExprContext m) {
                String name = m.ident().getText();
                expr(m.expression());
                if (compound != null) {
                    code.dup();
                    code.ldc(name);
                    code.invokestatic(CD_RT, "getMember", MT_MEMBER);
                    expr(value);
                    code.invokestatic(CD_RT, compound, MT_BINARY);
                } else {
                    expr(value);
                }
                code.ldc(name);
                code.invokestatic(CD_RT, "setMember", MethodTypeDesc.of(CD_void, CD_Object, CD_Object, CD_String));
            } else if (target instanceof IndexExprContext i) {
                expr(i.expression(0));
                expr(i.expression(1));
                if (compound != null) {
                    code.dup2();
                    code.invokestatic(CD_RT, "index", MT_BINARY);
                    expr(value);
                    code.invokestatic(CD_RT, compound, MT_BINARY);
                } else {
                    expr(value);
                }
                code.invokestatic(CD_RT, "setIndex", MethodTypeDesc.of(CD_void, CD_Object, CD_Object, CD_Object));
            } else {
                throw new IllegalStateException("Invalid assignment target reached code generation: " + target.getText());
            }
        }

        // -------------------------------------------------------------- expressions

        void expr(ExpressionContext expr) {
            switch (expr) {
                case PrimaryExprContext p -> primary(p.primary());
                case MemberExprContext m -> member(m.expression(), m.ident(), "getMember");
                case SafeMemberExprContext m -> member(m.expression(), m.ident(), "getMemberSafe");
                case PathExprContext p -> member(p.expression(), p.ident(), "getMember");
                case CallExprContext call -> call(call);
                case IndexExprContext i -> {
                    expr(i.expression(0));
                    expr(i.expression(1));
                    code.invokestatic(CD_RT, "index", MT_BINARY);
                }
                case UnaryExprContext u -> {
                    expr(u.expression());
                    code.invokestatic(CD_RT, u.op.getType() == StrikeLineParser.MINUS ? "neg" : "not", MT_UNARY);
                }
                case MultiplicativeExprContext m -> binary(m.expression(0), m.expression(1), m.op.getType());
                case AdditiveExprContext a -> binary(a.expression(0), a.expression(1), a.op.getType());
                case RelationalExprContext r -> binary(r.expression(0), r.expression(1), r.op.getType());
                case EqualityExprContext e -> binary(e.expression(0), e.expression(1), e.op.getType());
                case AndExprContext a -> shortCircuit(a.expression(0), a.expression(1), "truthy", false);
                case OrExprContext o -> shortCircuit(o.expression(0), o.expression(1), "truthy", true);
                case CoalesceExprContext q -> shortCircuit(q.expression(0), q.expression(1), "isNa", false);
                case ConditionalExprContext t -> {
                    Label otherwise = code.newLabel();
                    Label end = code.newLabel();
                    condition(t.expression(0));
                    code.ifeq(otherwise);
                    expr(t.expression(1));
                    code.goto_(end);
                    code.labelBinding(otherwise);
                    expr(t.expression(2));
                    code.labelBinding(end);
                }
                default -> throw new IllegalStateException("Unsupported expression: " + expr.getClass().getSimpleName());
            }
        }

        private void member(ExpressionContext target, IdentContext name, String method) {
            expr(target);
            code.ldc(name.getText());
            code.invokestatic(CD_RT, method, MT_MEMBER);
        }

        private void call(CallExprContext call) {
            expr(call.expression());
            List<ArgumentContext> args = call.argumentList() == null ? List.of() : call.argumentList().argument();
            List<String> names = new ArrayList<>();
            boolean named = false;
            for (ArgumentContext arg : args) {
                expr(arg.expression());
                names.add(arg.ident() == null ? "" : arg.ident().getText());
                named |= arg.ident() != null;
            }
            if (named) {
                indy(BSM_CALL_KW, "call", args.size() + 1, names);
            } else {
                indy(BSM_CALL, "call", args.size() + 1, List.of());
            }
        }

        private void binary(ExpressionContext left, ExpressionContext right, int tokenType) {
            expr(left);
            expr(right);
            String method = switch (tokenType) {
                case StrikeLineParser.STAR -> "mul";
                case StrikeLineParser.SLASH -> "div";
                case StrikeLineParser.PERCENT -> "mod";
                case StrikeLineParser.PLUS -> "add";
                case StrikeLineParser.MINUS -> "sub";
                case StrikeLineParser.LT -> "lt";
                case StrikeLineParser.LE -> "le";
                case StrikeLineParser.GT -> "gt";
                case StrikeLineParser.GE -> "ge";
                case StrikeLineParser.EQ -> "eq";
                case StrikeLineParser.NEQ -> "ne";
                default -> throw new IllegalStateException("Unknown binary operator token " + tokenType);
            };
            code.invokestatic(CD_RT, method, MT_BINARY);
        }

        /**
         * Evaluates {@code left}; keeps it as the result when {@code test(left) == keepWhen}, otherwise replaces it
         * with {@code right}. {@code and}: keep falsy left; {@code or}: keep truthy left; {@code ??}: keep non-na left.
         */
        private void shortCircuit(ExpressionContext left, ExpressionContext right, String test, boolean keepWhen) {
            Label end = code.newLabel();
            expr(left);
            code.dup();
            code.invokestatic(CD_RT, test, MT_TEST);
            if (keepWhen) {
                code.ifne(end);
            } else {
                code.ifeq(end);
            }
            code.pop();
            expr(right);
            code.labelBinding(end);
        }

        private void primary(PrimaryContext primary) {
            switch (primary) {
                case LiteralPrimaryContext l -> literal(l.literal());
                case IdentPrimaryContext id -> load(analysis.references.get(id));
                case ParenPrimaryContext p -> expr(p.expression());
                case ArrayLiteralContext a -> {
                    a.expression().forEach(this::expr);
                    indy(BSM_ARRAY, "array", a.expression().size(), List.of());
                }
                case ObjectLiteralContext o -> {
                    o.fieldInit().forEach(f -> expr(f.expression()));
                    indy(BSM_OBJECT, "object", o.fieldInit().size(),
                            o.fieldInit().stream().map(SemanticAnalyzer::fieldKey).toList());
                }
                case StructLiteralContext s -> {
                    s.fieldInit().forEach(f -> expr(f.expression()));
                    List<String> shape = new ArrayList<>();
                    shape.add(s.ident().getText());
                    s.fieldInit().forEach(f -> shape.add(SemanticAnalyzer.fieldKey(f)));
                    indy(BSM_STRUCT, "struct", s.fieldInit().size(), shape);
                }
                default -> throw new IllegalStateException("Unsupported primary: " + primary.getClass().getSimpleName());
            }
        }

        private void load(Symbol symbol) {
            switch (symbol.kind()) {
                case LOCAL, PARAMETER -> code.aload(symbol.index() + 1);
                case CONST -> contextLoad("constValue", symbol.index());
                case INPUT -> contextLoad("inputValue", symbol.index());
                case SERIES -> contextLoad("series", symbol.index());
                case STATE -> contextLoad("state", symbol.index());
                case FUNCTION -> contextLookup("function", functionMethods.get(symbol.decl()));
                default -> contextLookup("global", symbol.name());
            }
        }

        private void contextLoad(String method, int slot) {
            code.aload(0);
            code.loadConstant(slot);
            code.invokevirtual(CD_CONTEXT, method, MT_LOAD_SLOT);
        }

        private void contextLookup(String method, String name) {
            code.aload(0);
            code.ldc(name);
            code.invokevirtual(CD_CONTEXT, method, MT_FROM_STRING);
        }

        private void literal(LiteralContext literal) {
            String text = literal.getText();
            String digits = text.replace("_", "");
            switch (literal.getStart().getType()) {
                case StrikeLineParser.INT_LIT -> {
                    code.loadConstant(Long.parseLong(digits));
                    code.invokestatic(CD_Long, "valueOf", MethodTypeDesc.of(CD_Long, CD_long));
                }
                case StrikeLineParser.FLOAT_LIT -> {
                    code.loadConstant(Double.parseDouble(digits));
                    code.invokestatic(CD_Double, "valueOf", MethodTypeDesc.of(CD_Double, CD_double));
                }
                case StrikeLineParser.DECIMAL_LIT -> fromString("decimal",
                        new BigDecimal(digits.substring(0, digits.length() - 1)).toPlainString());
                case StrikeLineParser.DURATION_LIT -> {
                    code.loadConstant(Literals.durationNanos(text));
                    code.invokestatic(CD_RT, "duration", MethodTypeDesc.of(CD_Object, CD_long));
                }
                case StrikeLineParser.TIMESTAMP_LIT -> fromString("timestamp", text);
                case StrikeLineParser.STRING_LIT -> code.ldc(Literals.unquote(text));
                case StrikeLineParser.SYMBOL_LIT -> fromString("symbol", text.substring(1));
                case StrikeLineParser.TRUE -> code.getstatic(CD_Boolean, "TRUE", CD_Boolean);
                case StrikeLineParser.FALSE -> code.getstatic(CD_Boolean, "FALSE", CD_Boolean);
                case StrikeLineParser.NULL -> code.aconst_null();
                default -> throw new IllegalStateException("Unknown literal: " + text);
            }
        }

        private void fromString(String factory, String value) {
            code.ldc(value);
            code.invokestatic(CD_RT, factory, MT_FROM_STRING);
        }

        private void indy(DirectMethodHandleDesc bootstrap, String name, int operands, List<String> staticArgs) {
            MethodTypeDesc type = MethodTypeDesc.of(CD_Object, Collections.nCopies(operands, CD_Object));
            code.invokedynamic(DynamicCallSiteDesc.of(bootstrap, name, type, staticArgs.toArray(ConstantDesc[]::new)));
        }
    }

    private static DirectMethodHandleDesc bootstrap(String name, boolean withNames) {
        MethodTypeDesc type = withNames
                ? MethodTypeDesc.of(CD_CallSite, CD_MethodHandles_Lookup, CD_String, CD_MethodType, CD_String.arrayType())
                : MethodTypeDesc.of(CD_CallSite, CD_MethodHandles_Lookup, CD_String, CD_MethodType);
        return MethodHandleDesc.ofMethod(DirectMethodHandleDesc.Kind.STATIC, CD_RT, name, type);
    }
}
