package ai.strikeline.compiler.sema;

import java.util.ArrayList;
import java.util.List;

import org.antlr.v4.runtime.tree.ParseTreeProperty;

import ai.strikeline.compiler.parser.StrikeLineParser.ExternBlockContext;
import ai.strikeline.compiler.parser.StrikeLineParser.FunctionDeclContext;
import ai.strikeline.compiler.parser.StrikeLineParser.ImportDeclContext;
import ai.strikeline.compiler.parser.StrikeLineParser.LibraryDeclContext;
import ai.strikeline.compiler.parser.StrikeLineParser.StructDeclContext;
import ai.strikeline.compiler.parser.StrikeLineParser.UnitDeclContext;

/** Output of {@link SemanticAnalyzer}: resolved names, slot tables and declaration lists in emission order. */
public final class AnalysisResult {

    /** Identifier reference (IdentPrimaryContext) → resolved symbol. */
    public final ParseTreeProperty<Symbol> references = new ParseTreeProperty<>();
    /** Parameter / local declaration / for-in context → declared symbol (carries the local slot). */
    public final ParseTreeProperty<Symbol> declarations = new ParseTreeProperty<>();
    /** FunctionDecl / EventHandler context → number of local slots. */
    public final ParseTreeProperty<Integer> frameSizes = new ParseTreeProperty<>();

    public final List<Symbol> consts = new ArrayList<>();
    public final List<Symbol> inputs = new ArrayList<>();
    public final List<Symbol> series = new ArrayList<>();
    public final List<Symbol> states = new ArrayList<>();

    public final List<ImportDeclContext> imports = new ArrayList<>();
    public final List<StructDeclContext> structs = new ArrayList<>();
    public final List<ExternBlockContext> externBlocks = new ArrayList<>();
    public final List<FunctionDeclContext> functions = new ArrayList<>();

    public UnitDeclContext unit;
    public LibraryDeclContext library;
    public boolean maxBarsBackDeclared;
}
