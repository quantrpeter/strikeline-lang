grammar StrikeLine;

// =====================================================================
//  StrikeLine Language (.sl) grammar
// =====================================================================

program
    : topLevelDecl* EOF
    ;

topLevelDecl
    : importDecl
    | libraryDecl
    | externBlock
    | structDecl
    | functionDecl
    | constDecl
    | unitDecl
    ;

// ---------- Modules ----------

importDecl
    : IMPORT importRoot importSegment* importSelector? SEMI
    ;

importRoot
    : STRING_LIT
    | ident
    ;

importSegment
    : COLONCOLON ident
    ;

importSelector
    : COLONCOLON LBRACE ident (COMMA ident)* COMMA? RBRACE
    ;

libraryDecl
    : LIBRARY STRING_LIT SEMI?
    ;

// ---------- Attributes: #[deterministic], #[link(library = "x")] ----------

attribute
    : HASH LBRACK attributeItem (COMMA attributeItem)* RBRACK
    ;

attributeItem
    : ident (LPAREN attributeArg (COMMA attributeArg)* RPAREN | ASSIGN literal)?
    ;

attributeArg
    : (ident ASSIGN)? literal
    ;

// ---------- FFI ----------

externBlock
    : attribute* EXTERN abi=STRING_LIT (FROM module=STRING_LIT)? LBRACE externFunction* RBRACE
    ;

externFunction
    : attribute* FN ident LPAREN (externParam (COMMA externParam)*)? RPAREN (ARROW typeRef)? SEMI
    ;

externParam
    : ident COLON typeRef
    ;

// ---------- Declarations ----------

structDecl
    : EXPORT? STRUCT ident LBRACE structField* RBRACE
    ;

structField
    : typeRef ident SEMI
    ;

functionDecl
    : attribute* EXPORT? FN ident LPAREN parameterList? RPAREN (ARROW typeRef)? block
    ;

parameterList
    : parameter (COMMA parameter)*
    ;

parameter
    : typeRef ident
    ;

constDecl
    : CONST typeRef ident ASSIGN expression SEMI
    ;

unitDecl
    : attribute* kind=(STRATEGY | INDICATOR) name=STRING_LIT unitParams? LBRACE unitMember* RBRACE
    ;

unitParams
    : LPAREN (unitParam (COMMA unitParam)* COMMA?)? RPAREN
    ;

unitParam
    : ident ASSIGN expression
    ;

unitMember
    : constDecl
    | inputDecl
    | seriesDecl
    | stateDecl
    | riskBlock
    | structDecl
    | functionDecl
    | eventHandler
    ;

inputDecl
    : INPUT typeRef ident ASSIGN expression inputMeta? SEMI
    ;

inputMeta
    : LBRACK metaEntry (COMMA metaEntry)* COMMA? RBRACK
    ;

metaEntry
    : ident COLON expression
    ;

seriesDecl
    : attribute* VAR typeRef? ident ASSIGN expression SEMI
    ;

stateDecl
    : STATE typeRef ident ASSIGN expression SEMI
    ;

riskBlock
    : RISK LBRACE riskEntry* RBRACE
    ;

riskEntry
    : ident ASSIGN expression SEMI
    ;

eventHandler
    : ident LPAREN (parameterList | argumentList)? RPAREN block
    ;

// ---------- Types ----------

typeRef
    : qualifiedName typeArguments? QUESTION?
    ;

qualifiedName
    : ident (COLONCOLON ident)*
    ;

typeArguments
    : LT typeRef (COMMA typeRef)* GT
    ;

// ---------- Statements ----------

block
    : LBRACE statement* RBRACE
    ;

statement
    : block                                                             # blockStmt
    | localVarDecl                                                      # localVarStmt
    | IF LPAREN expression RPAREN statement (ELSE statement)?           # ifStmt
    | WHILE LPAREN expression RPAREN statement                          # whileStmt
    | FOR LPAREN ident IN expression RPAREN statement                   # forInStmt
    | FOR LPAREN forInit? SEMI expression? SEMI forUpdate? RPAREN statement # forStmt
    | RETURN expression? SEMI                                           # returnStmt
    | BREAK SEMI                                                        # breakStmt
    | CONTINUE SEMI                                                     # continueStmt
    | assignment SEMI                                                   # assignStmt
    | expression SEMI                                                   # exprStmt
    | SEMI                                                              # emptyStmt
    ;

localVarDecl
    : localVarDeclNoSemi SEMI
    ;

localVarDeclNoSemi
    : (VAR typeRef? | typeRef) ident ASSIGN expression
    ;

forInit
    : localVarDeclNoSemi
    | assignment
    ;

forUpdate
    : assignment
    ;

assignment
    : expression assignOp expression
    ;

assignOp
    : ASSIGN | PLUS_ASSIGN | MINUS_ASSIGN | STAR_ASSIGN | SLASH_ASSIGN
    ;

// ---------- Expressions (earlier alternative = higher precedence) ----------

expression
    : primary                                                       # primaryExpr
    | expression DOT ident                                          # memberExpr
    | expression QDOT ident                                         # safeMemberExpr
    | expression COLONCOLON ident                                   # pathExpr
    | expression LPAREN argumentList? RPAREN                        # callExpr
    | expression LBRACK expression RBRACK                           # indexExpr
    | <assoc=right> op=(MINUS | BANG | NOT) expression              # unaryExpr
    | expression op=(STAR | SLASH | PERCENT) expression             # multiplicativeExpr
    | expression op=(PLUS | MINUS) expression                       # additiveExpr
    | expression op=(LT | LE | GT | GE) expression                  # relationalExpr
    | expression op=(EQ | NEQ) expression                           # equalityExpr
    | expression op=(AND | AMPAMP) expression                       # andExpr
    | expression op=(OR | PIPEPIPE) expression                      # orExpr
    | <assoc=right> expression QQ expression                        # coalesceExpr
    | <assoc=right> expression QUESTION expression COLON expression # conditionalExpr
    ;

primary
    : literal                                                       # literalPrimary
    | ident LBRACE fieldInit (COMMA fieldInit)* COMMA? RBRACE       # structLiteral
    | ident                                                         # identPrimary
    | LPAREN expression RPAREN                                      # parenPrimary
    | LBRACK (expression (COMMA expression)* COMMA?)? RBRACK        # arrayLiteral
    | LBRACE (fieldInit (COMMA fieldInit)* COMMA?)? RBRACE          # objectLiteral
    ;

argumentList
    : argument (COMMA argument)* COMMA?
    ;

argument
    : (ident COLON)? expression
    ;

fieldInit
    : (ident | STRING_LIT) COLON expression
    ;

literal
    : INT_LIT
    | FLOAT_LIT
    | DECIMAL_LIT
    | DURATION_LIT
    | TIMESTAMP_LIT
    | STRING_LIT
    | SYMBOL_LIT
    | TRUE
    | FALSE
    | NULL
    ;

// Soft keywords usable as identifiers (e.g. `onContractRoll(Symbol from, Symbol to)`).
ident
    : IDENT
    | FROM
    | LIBRARY
    | INDICATOR
    | RISK
    ;

// =====================================================================
//  Lexer
// =====================================================================

IMPORT    : 'import';
LIBRARY   : 'library';
EXTERN    : 'extern';
FROM      : 'from';
STRUCT    : 'struct';
FN        : 'fn';
EXPORT    : 'export';
STRATEGY  : 'strategy';
INDICATOR : 'indicator';
CONST     : 'const';
INPUT     : 'input';
VAR       : 'var';
STATE     : 'state';
RISK      : 'risk';
IF        : 'if';
ELSE      : 'else';
WHILE     : 'while';
FOR       : 'for';
IN        : 'in';
RETURN    : 'return';
BREAK     : 'break';
CONTINUE  : 'continue';
TRUE      : 'true';
FALSE     : 'false';
NULL      : 'null';
AND       : 'and';
OR        : 'or';
NOT       : 'not';

COLONCOLON   : '::';
ARROW        : '->';
QDOT         : '?.';
QQ           : '??';
EQ           : '==';
NEQ          : '!=';
LE           : '<=';
GE           : '>=';
AMPAMP       : '&&';
PIPEPIPE     : '||';
PLUS_ASSIGN  : '+=';
MINUS_ASSIGN : '-=';
STAR_ASSIGN  : '*=';
SLASH_ASSIGN : '/=';
LT           : '<';
GT           : '>';
ASSIGN       : '=';
PLUS         : '+';
MINUS        : '-';
STAR         : '*';
SLASH        : '/';
PERCENT      : '%';
BANG         : '!';
QUESTION     : '?';
COLON        : ':';
SEMI         : ';';
COMMA        : ',';
DOT          : '.';
LPAREN       : '(';
RPAREN       : ')';
LBRACE       : '{';
RBRACE       : '}';
LBRACK       : '[';
RBRACK       : ']';
HASH         : '#';

// 2026-12-03 / 2026-12-03T14:30:00Z / 2026-12-03T09:30:00-05:00
TIMESTAMP_LIT
    : D4 '-' D2 '-' D2 ('T' D2 ':' D2 (':' D2 ('.' [0-9]+)?)? ('Z' | [+-] D2 ':' D2)?)?
    ;

// 500ms, 30s, 5m, 1h, 1w (integral `Nd` is lexed as DECIMAL_LIT; see README)
DURATION_LIT
    : DIGITS ('ns' | 'us' | 'ms' | 's' | 'm' | 'h' | 'w')
    ;

// Fixed-point decimal: 185.42d, 50_000d
DECIMAL_LIT
    : DIGITS ('.' DIGITS)? 'd'
    ;

FLOAT_LIT
    : DIGITS '.' DIGITS EXPONENT?
    | DIGITS EXPONENT
    ;

INT_LIT
    : DIGITS
    ;

STRING_LIT
    : '"' (~["\\\r\n] | '\\' .)* '"'
    ;

// @AAPL, @BRK.B, @ESZ26, @EUR/USD, @BTC/USDT, @BTC-PERP, @^VIX
SYMBOL_LIT
    : '@' '^'? SYM_CHAR+ ('.' [A-Z] [A-Z0-9]*)? ([/\-] SYM_CHAR+)*
    ;

IDENT
    : [a-zA-Z_] [a-zA-Z_0-9]*
    ;

LINE_COMMENT  : '//' ~[\r\n]* -> channel(HIDDEN);
BLOCK_COMMENT : '/*' .*? '*/' -> channel(HIDDEN);
WS            : [ \t\r\n\u000C]+ -> channel(HIDDEN);

ERROR_CHAR : . ;

fragment DIGITS   : [0-9] ('_'? [0-9])*;
fragment EXPONENT : [eE] [+-]? [0-9]+;
fragment D2       : [0-9] [0-9];
fragment D4       : [0-9] [0-9] [0-9] [0-9];
fragment SYM_CHAR : [A-Za-z0-9_];
