package ai.strikeline.compiler.codegen;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.antlr.v4.runtime.ParserRuleContext;

import ai.strikeline.compiler.bytecode.Chunk;
import ai.strikeline.compiler.bytecode.Constant;
import ai.strikeline.compiler.bytecode.OpCode;
import ai.strikeline.compiler.bytecode.SlbcModule;
import ai.strikeline.compiler.parser.StrikeLineParser;
import ai.strikeline.compiler.parser.StrikeLineParser.*;
import ai.strikeline.compiler.sema.AnalysisResult;
import ai.strikeline.compiler.sema.Literals;
import ai.strikeline.compiler.sema.SemanticAnalyzer;
import ai.strikeline.compiler.sema.Symbol;
import ai.strikeline.compiler.sema.WarmupAnalyzer;

/** Lowers an analyzed parse tree to a {@link SlbcModule}. Must only run when analysis reported no errors. */
public final class CodeGenerator {

    private static final class Loop {
        final List<Integer> breaks = new ArrayList<>();
        final List<Integer> continues = new ArrayList<>();
    }

    private final AnalysisResult analysis;
    private final WarmupAnalyzer.Result warmup;
    private final String sourceName;
    private final ConstantPool pool = new ConstantPool();
    private final List<ChunkBuilder> chunks = new ArrayList<>();
    private final Map<ParserRuleContext, Integer> functionChunks = new HashMap<>();
    private final Deque<Loop> loops = new ArrayDeque<>();

    public CodeGenerator(AnalysisResult analysis, WarmupAnalyzer.Result warmup, String sourceName) {
        this.analysis = analysis;
        this.warmup = warmup;
        this.sourceName = sourceName;
    }

    public SlbcModule generate() {
        for (FunctionDeclContext fn : analysis.functions) {
            functionChunks.put(fn, newChunk(Chunk.Kind.FUNCTION, fn.ident().getText(), params(fn.parameterList())));
        }

        List<SlbcModule.Import> imports = analysis.imports.stream().map(CodeGenerator::importEntry).toList();
        List<SlbcModule.Struct> structs = analysis.structs.stream()
                .map(s -> new SlbcModule.Struct(s.ident().getText(), s.EXPORT() != null, s.structField().stream()
                        .map(f -> new SlbcModule.Field(f.ident().getText(), f.typeRef().getText())).toList()))
                .toList();
        List<SlbcModule.Extern> externs = new ArrayList<>();
        analysis.externBlocks.forEach(block -> block.externFunction().forEach(fn -> externs.add(externEntry(block, fn))));

        UnitDeclContext unit = analysis.unit;
        List<SlbcModule.NamedChunk> header = new ArrayList<>();
        if (unit != null && unit.unitParams() != null) {
            for (UnitParamContext p : unit.unitParams().unitParam()) {
                String name = p.ident().getText();
                header.add(new SlbcModule.NamedChunk(name, exprChunk(Chunk.Kind.HEADER_PARAM, name, p.expression())));
            }
        }

        List<SlbcModule.Slot> consts = new ArrayList<>();
        for (Symbol c : analysis.consts) {
            ExpressionContext init = ((ConstDeclContext) c.decl()).expression();
            consts.add(new SlbcModule.Slot(c.name(), c.type(), exprChunk(Chunk.Kind.CONST_INIT, c.name(), init)));
        }
        List<SlbcModule.Input> inputs = new ArrayList<>();
        for (Symbol in : analysis.inputs) {
            InputDeclContext decl = (InputDeclContext) in.decl();
            int defaultChunk = exprChunk(Chunk.Kind.INPUT_DEFAULT, in.name(), decl.expression());
            Map<String, Integer> meta = new LinkedHashMap<>();
            if (decl.inputMeta() != null) {
                for (MetaEntryContext entry : decl.inputMeta().metaEntry()) {
                    String key = entry.ident().getText();
                    meta.put(key, exprChunk(Chunk.Kind.INPUT_META, in.name() + "." + key, entry.expression()));
                }
            }
            inputs.add(new SlbcModule.Input(in.name(), in.type(), defaultChunk, meta));
        }
        List<SlbcModule.Series> series = new ArrayList<>();
        for (Symbol s : analysis.series) {
            ExpressionContext init = ((SeriesDeclContext) s.decl()).expression();
            int lookback = warmup.seriesBars().getOrDefault(s.name(), WarmupAnalyzer.UNKNOWN);
            series.add(new SlbcModule.Series(s.name(), s.type(), exprChunk(Chunk.Kind.SERIES, s.name(), init), lookback));
        }
        List<SlbcModule.Slot> states = new ArrayList<>();
        for (Symbol s : analysis.states) {
            ExpressionContext init = ((StateDeclContext) s.decl()).expression();
            states.add(new SlbcModule.Slot(s.name(), s.type(), exprChunk(Chunk.Kind.STATE_INIT, s.name(), init)));
        }

        List<SlbcModule.NamedChunk> risk = new ArrayList<>();
        List<SlbcModule.Event> events = new ArrayList<>();
        if (unit != null) {
            for (UnitMemberContext member : unit.unitMember()) {
                if (member.riskBlock() != null && risk.isEmpty()) {
                    for (RiskEntryContext entry : member.riskBlock().riskEntry()) {
                        String key = entry.ident().getText();
                        risk.add(new SlbcModule.NamedChunk(key, exprChunk(Chunk.Kind.RISK, key, entry.expression())));
                    }
                } else if (member.eventHandler() != null) {
                    events.add(genEvent(member.eventHandler()));
                }
            }
        }
        for (FunctionDeclContext fn : analysis.functions) {
            genFunction(fn);
        }

        SlbcModule.UnitKind unitKind = unit == null ? SlbcModule.UnitKind.LIBRARY
                : unit.kind.getType() == StrikeLineParser.STRATEGY ? SlbcModule.UnitKind.STRATEGY
                : SlbcModule.UnitKind.INDICATOR;
        String unitName = unit != null ? Literals.unquote(unit.name.getText())
                : analysis.library != null ? Literals.unquote(analysis.library.STRING_LIT().getText()) : "";

        return new SlbcModule(SlbcModule.MAJOR_VERSION, SlbcModule.MINOR_VERSION, sourceName, unitKind, unitName,
                warmup.warmupBars(), warmup.maxWarmupBars(), pool.toList(), imports, structs, externs, header, consts,
                inputs, series, states, risk, events, chunks.stream().map(ChunkBuilder::build).toList());
    }

    // ------------------------------------------------------------------ module tables

    private static SlbcModule.Import importEntry(ImportDeclContext imp) {
        StringBuilder path = new StringBuilder(imp.importRoot().STRING_LIT() != null
                ? Literals.unquote(imp.importRoot().STRING_LIT().getText())
                : imp.importRoot().ident().getText());
        imp.importSegment().forEach(s -> path.append("::").append(s.ident().getText()));
        List<String> names = imp.importSelector() == null ? List.of()
                : imp.importSelector().ident().stream().map(IdentContext::getText).toList();
        return new SlbcModule.Import(path.toString(), names);
    }

    private static SlbcModule.Extern externEntry(ExternBlockContext block, ExternFunctionContext fn) {
        List<String> attributes = new ArrayList<>();
        block.attribute().forEach(a -> a.attributeItem().forEach(i -> attributes.add(i.getText())));
        fn.attribute().forEach(a -> a.attributeItem().forEach(i -> attributes.add(i.getText())));
        List<SlbcModule.Field> params = fn.externParam().stream()
                .map(p -> new SlbcModule.Field(p.ident().getText(), p.typeRef().getText())).toList();
        return new SlbcModule.Extern(Literals.unquote(block.abi.getText()),
                block.module == null ? null : Literals.unquote(block.module.getText()), fn.ident().getText(), params,
                fn.typeRef() == null ? null : fn.typeRef().getText(), attributes);
    }

    private static List<SlbcModule.Field> params(ParameterListContext list) {
        if (list == null) {
            return List.of();
        }
        return list.parameter().stream()
                .map(p -> new SlbcModule.Field(p.ident().getText(), p.typeRef().getText())).toList();
    }

    private int newChunk(Chunk.Kind kind, String name, List<SlbcModule.Field> params) {
        chunks.add(new ChunkBuilder(kind, name, params));
        return chunks.size() - 1;
    }

    private int exprChunk(Chunk.Kind kind, String name, ExpressionContext expr) {
        int index = newChunk(kind, name, List.of());
        ChunkBuilder c = chunks.get(index);
        genExpr(expr, c);
        c.emit(OpCode.RETURN_VALUE);
        return index;
    }

    private void genFunction(FunctionDeclContext fn) {
        ChunkBuilder c = chunks.get(functionChunks.get(fn));
        c.maxLocals(analysis.frameSizes.get(fn));
        genBlock(fn.block(), c);
        c.emit(OpCode.RETURN);
    }

    private SlbcModule.Event genEvent(EventHandlerContext event) {
        String name = event.ident().getText();
        int argChunk = -1;
        if (event.argumentList() != null) {
            argChunk = exprChunk(Chunk.Kind.EVENT_ARG, name, event.argumentList().argument(0).expression());
        }
        int index = newChunk(Chunk.Kind.EVENT, name, params(event.parameterList()));
        ChunkBuilder c = chunks.get(index);
        c.maxLocals(analysis.frameSizes.get(event));
        genBlock(event.block(), c);
        c.emit(OpCode.RETURN);
        return new SlbcModule.Event(name, index, argChunk);
    }

    // ------------------------------------------------------------------ statements

    private void genBlock(BlockContext block, ChunkBuilder c) {
        for (StatementContext stmt : block.statement()) {
            genStatement(stmt, c);
        }
    }

    private void genStatement(StatementContext stmt, ChunkBuilder c) {
        switch (stmt) {
            case BlockStmtContext b -> genBlock(b.block(), c);
            case LocalVarStmtContext l -> genLocal(l.localVarDecl().localVarDeclNoSemi(), c);
            case IfStmtContext i -> {
                genExpr(i.expression(), c);
                int jumpIfFalse = c.emit(OpCode.JUMP_IF_FALSE, -1);
                genStatement(i.statement(0), c);
                if (i.statement().size() > 1) {
                    int jumpEnd = c.emit(OpCode.JUMP, -1);
                    c.patch(jumpIfFalse, c.here());
                    genStatement(i.statement(1), c);
                    c.patch(jumpEnd, c.here());
                } else {
                    c.patch(jumpIfFalse, c.here());
                }
            }
            case WhileStmtContext w -> {
                int top = c.here();
                genExpr(w.expression(), c);
                int jumpIfFalse = c.emit(OpCode.JUMP_IF_FALSE, -1);
                Loop loop = enterLoop();
                genStatement(w.statement(), c);
                c.emit(OpCode.JUMP, top);
                int end = c.here();
                c.patch(jumpIfFalse, end);
                exitLoop(loop, c, end, top);
            }
            case ForInStmtContext f -> {
                genExpr(f.expression(), c);
                c.emit(OpCode.ITER_INIT);
                int next = c.emit(OpCode.ITER_NEXT, -1);
                c.emit(OpCode.STORE_LOCAL, analysis.declarations.get(f).index());
                Loop loop = enterLoop();
                genStatement(f.statement(), c);
                c.emit(OpCode.JUMP, next);
                int end = c.emit(OpCode.POP); // discard exhausted iterator
                c.patch(next, end);
                exitLoop(loop, c, end, next);
            }
            case ForStmtContext f -> {
                if (f.forInit() != null) {
                    if (f.forInit().localVarDeclNoSemi() != null) {
                        genLocal(f.forInit().localVarDeclNoSemi(), c);
                    } else {
                        genAssignment(f.forInit().assignment(), c);
                    }
                }
                int top = c.here();
                int jumpIfFalse = -1;
                if (f.expression() != null) {
                    genExpr(f.expression(), c);
                    jumpIfFalse = c.emit(OpCode.JUMP_IF_FALSE, -1);
                }
                Loop loop = enterLoop();
                genStatement(f.statement(), c);
                int update = c.here();
                if (f.forUpdate() != null) {
                    genAssignment(f.forUpdate().assignment(), c);
                }
                c.emit(OpCode.JUMP, top);
                int end = c.here();
                if (jumpIfFalse >= 0) {
                    c.patch(jumpIfFalse, end);
                }
                exitLoop(loop, c, end, update);
            }
            case ReturnStmtContext r -> {
                if (r.expression() != null) {
                    genExpr(r.expression(), c);
                    c.emit(OpCode.RETURN_VALUE);
                } else {
                    c.emit(OpCode.RETURN);
                }
            }
            case BreakStmtContext b -> loops.peek().breaks.add(c.emit(OpCode.JUMP, -1));
            case ContinueStmtContext k -> loops.peek().continues.add(c.emit(OpCode.JUMP, -1));
            case AssignStmtContext a -> genAssignment(a.assignment(), c);
            case ExprStmtContext e -> {
                genExpr(e.expression(), c);
                c.emit(OpCode.POP);
            }
            default -> {
            }
        }
    }

    private Loop enterLoop() {
        Loop loop = new Loop();
        loops.push(loop);
        return loop;
    }

    private void exitLoop(Loop loop, ChunkBuilder c, int breakTarget, int continueTarget) {
        loops.pop();
        loop.breaks.forEach(j -> c.patch(j, breakTarget));
        loop.continues.forEach(j -> c.patch(j, continueTarget));
    }

    private void genLocal(LocalVarDeclNoSemiContext decl, ChunkBuilder c) {
        genExpr(decl.expression(), c);
        c.emit(OpCode.STORE_LOCAL, analysis.declarations.get(decl).index());
    }

    private void genAssignment(AssignmentContext assignment, ChunkBuilder c) {
        ExpressionContext target = assignment.expression(0);
        ExpressionContext value = assignment.expression(1);
        OpCode compound = switch (assignment.assignOp().getStart().getType()) {
            case StrikeLineParser.PLUS_ASSIGN -> OpCode.ADD;
            case StrikeLineParser.MINUS_ASSIGN -> OpCode.SUB;
            case StrikeLineParser.STAR_ASSIGN -> OpCode.MUL;
            case StrikeLineParser.SLASH_ASSIGN -> OpCode.DIV;
            default -> null;
        };

        if (target instanceof PrimaryExprContext p && p.primary() instanceof IdentPrimaryContext id) {
            Symbol symbol = analysis.references.get(id);
            if (compound != null) {
                genLoad(symbol, c);
                genExpr(value, c);
                c.emit(compound);
            } else {
                genExpr(value, c);
            }
            c.emit(symbol.kind() == Symbol.Kind.STATE ? OpCode.STORE_STATE : OpCode.STORE_LOCAL, symbol.index());
        } else if (target instanceof MemberExprContext m) {
            int name = pool.name(m.ident().getText());
            genExpr(m.expression(), c);
            if (compound != null) {
                c.emit(OpCode.DUP);
                c.emit(OpCode.GET_MEMBER, name);
                genExpr(value, c);
                c.emit(compound);
            } else {
                genExpr(value, c);
            }
            c.emit(OpCode.SET_MEMBER, name);
        } else if (target instanceof IndexExprContext i) {
            genExpr(i.expression(0), c);
            genExpr(i.expression(1), c);
            if (compound != null) {
                c.emit(OpCode.DUP2);
                c.emit(OpCode.INDEX);
                genExpr(value, c);
                c.emit(compound);
            } else {
                genExpr(value, c);
            }
            c.emit(OpCode.SET_INDEX);
        } else {
            throw new IllegalStateException("Invalid assignment target reached code generation: " + target.getText());
        }
    }

    // ------------------------------------------------------------------ expressions

    private void genExpr(ExpressionContext expr, ChunkBuilder c) {
        switch (expr) {
            case PrimaryExprContext p -> genPrimary(p.primary(), c);
            case MemberExprContext m -> {
                genExpr(m.expression(), c);
                c.emit(OpCode.GET_MEMBER, pool.name(m.ident().getText()));
            }
            case SafeMemberExprContext m -> {
                genExpr(m.expression(), c);
                c.emit(OpCode.GET_MEMBER_SAFE, pool.name(m.ident().getText()));
            }
            case PathExprContext p -> {
                genExpr(p.expression(), c);
                c.emit(OpCode.GET_MEMBER, pool.name(p.ident().getText()));
            }
            case CallExprContext call -> genCall(call, c);
            case IndexExprContext i -> {
                genExpr(i.expression(0), c);
                genExpr(i.expression(1), c);
                c.emit(OpCode.INDEX);
            }
            case UnaryExprContext u -> {
                genExpr(u.expression(), c);
                c.emit(u.op.getType() == StrikeLineParser.MINUS ? OpCode.NEG : OpCode.NOT);
            }
            case MultiplicativeExprContext m -> binary(m.expression(0), m.expression(1), m.op.getType(), c);
            case AdditiveExprContext a -> binary(a.expression(0), a.expression(1), a.op.getType(), c);
            case RelationalExprContext r -> binary(r.expression(0), r.expression(1), r.op.getType(), c);
            case EqualityExprContext e -> binary(e.expression(0), e.expression(1), e.op.getType(), c);
            case AndExprContext a -> shortCircuit(a.expression(0), a.expression(1), OpCode.JUMP_IF_FALSE_OR_POP, c);
            case OrExprContext o -> shortCircuit(o.expression(0), o.expression(1), OpCode.JUMP_IF_TRUE_OR_POP, c);
            case CoalesceExprContext q -> shortCircuit(q.expression(0), q.expression(1), OpCode.JUMP_IF_NOT_NULL_OR_POP, c);
            case ConditionalExprContext t -> {
                genExpr(t.expression(0), c);
                int jumpIfFalse = c.emit(OpCode.JUMP_IF_FALSE, -1);
                genExpr(t.expression(1), c);
                int jumpEnd = c.emit(OpCode.JUMP, -1);
                c.patch(jumpIfFalse, c.here());
                genExpr(t.expression(2), c);
                c.patch(jumpEnd, c.here());
            }
            default -> throw new IllegalStateException("Unsupported expression: " + expr.getClass().getSimpleName());
        }
    }

    private void genCall(CallExprContext call, ChunkBuilder c) {
        genExpr(call.expression(), c);
        List<ArgumentContext> args = call.argumentList() == null ? List.of() : call.argumentList().argument();
        boolean named = false;
        List<String> names = new ArrayList<>();
        for (ArgumentContext arg : args) {
            genExpr(arg.expression(), c);
            names.add(arg.ident() == null ? "" : arg.ident().getText());
            named |= arg.ident() != null;
        }
        if (named) {
            c.emit(OpCode.CALL_KW, pool.names(names));
        } else {
            c.emit(OpCode.CALL, args.size());
        }
    }

    private void binary(ExpressionContext left, ExpressionContext right, int tokenType, ChunkBuilder c) {
        genExpr(left, c);
        genExpr(right, c);
        c.emit(switch (tokenType) {
            case StrikeLineParser.STAR -> OpCode.MUL;
            case StrikeLineParser.SLASH -> OpCode.DIV;
            case StrikeLineParser.PERCENT -> OpCode.MOD;
            case StrikeLineParser.PLUS -> OpCode.ADD;
            case StrikeLineParser.MINUS -> OpCode.SUB;
            case StrikeLineParser.LT -> OpCode.LT;
            case StrikeLineParser.LE -> OpCode.LE;
            case StrikeLineParser.GT -> OpCode.GT;
            case StrikeLineParser.GE -> OpCode.GE;
            case StrikeLineParser.EQ -> OpCode.EQ;
            case StrikeLineParser.NEQ -> OpCode.NE;
            default -> throw new IllegalStateException("Unknown binary operator token " + tokenType);
        });
    }

    private void shortCircuit(ExpressionContext left, ExpressionContext right, OpCode jump, ChunkBuilder c) {
        genExpr(left, c);
        int j = c.emit(jump, -1);
        genExpr(right, c);
        c.patch(j, c.here());
    }

    private void genPrimary(PrimaryContext primary, ChunkBuilder c) {
        switch (primary) {
            case LiteralPrimaryContext l -> genLiteral(l.literal(), c);
            case IdentPrimaryContext id -> genLoad(analysis.references.get(id), c);
            case ParenPrimaryContext p -> genExpr(p.expression(), c);
            case ArrayLiteralContext a -> {
                a.expression().forEach(e -> genExpr(e, c));
                c.emit(OpCode.NEW_ARRAY, a.expression().size());
            }
            case ObjectLiteralContext o -> {
                o.fieldInit().forEach(f -> genExpr(f.expression(), c));
                c.emit(OpCode.NEW_OBJECT, pool.names(o.fieldInit().stream().map(SemanticAnalyzer::fieldKey).toList()));
            }
            case StructLiteralContext s -> {
                s.fieldInit().forEach(f -> genExpr(f.expression(), c));
                List<String> shape = new ArrayList<>();
                shape.add(s.ident().getText());
                s.fieldInit().forEach(f -> shape.add(SemanticAnalyzer.fieldKey(f)));
                c.emit(OpCode.NEW_STRUCT, pool.add(Constant.Tag.STRUCT_SHAPE, List.copyOf(shape)));
            }
            default -> throw new IllegalStateException("Unsupported primary: " + primary.getClass().getSimpleName());
        }
    }

    private void genLoad(Symbol symbol, ChunkBuilder c) {
        switch (symbol.kind()) {
            case LOCAL, PARAMETER -> c.emit(OpCode.LOAD_LOCAL, symbol.index());
            case CONST -> c.emit(OpCode.LOAD_CONST, symbol.index());
            case INPUT -> c.emit(OpCode.LOAD_INPUT, symbol.index());
            case SERIES -> c.emit(OpCode.LOAD_SERIES, symbol.index());
            case STATE -> c.emit(OpCode.LOAD_STATE, symbol.index());
            case FUNCTION -> c.emit(OpCode.LOAD_FUNC, functionChunks.get(symbol.decl()));
            default -> c.emit(OpCode.LOAD_GLOBAL, pool.name(symbol.name()));
        }
    }

    private void genLiteral(LiteralContext literal, ChunkBuilder c) {
        String text = literal.getText();
        String digits = text.replace("_", "");
        switch (literal.getStart().getType()) {
            case StrikeLineParser.INT_LIT -> c.emit(OpCode.PUSH_CONST, pool.add(Constant.Tag.INT, Long.parseLong(digits)));
            case StrikeLineParser.FLOAT_LIT -> c.emit(OpCode.PUSH_CONST, pool.add(Constant.Tag.FLOAT, Double.parseDouble(digits)));
            case StrikeLineParser.DECIMAL_LIT -> c.emit(OpCode.PUSH_CONST, pool.add(Constant.Tag.DECIMAL,
                    new BigDecimal(digits.substring(0, digits.length() - 1)).toPlainString()));
            case StrikeLineParser.DURATION_LIT -> c.emit(OpCode.PUSH_CONST, pool.add(Constant.Tag.DURATION,
                    Literals.durationNanos(text)));
            case StrikeLineParser.TIMESTAMP_LIT -> c.emit(OpCode.PUSH_CONST, pool.add(Constant.Tag.TIMESTAMP, text));
            case StrikeLineParser.STRING_LIT -> c.emit(OpCode.PUSH_CONST, pool.add(Constant.Tag.STRING, Literals.unquote(text)));
            case StrikeLineParser.SYMBOL_LIT -> c.emit(OpCode.PUSH_CONST, pool.add(Constant.Tag.SYMBOL, text.substring(1)));
            case StrikeLineParser.TRUE -> c.emit(OpCode.PUSH_TRUE);
            case StrikeLineParser.FALSE -> c.emit(OpCode.PUSH_FALSE);
            case StrikeLineParser.NULL -> c.emit(OpCode.PUSH_NULL);
            default -> throw new IllegalStateException("Unknown literal: " + text);
        }
    }
}
