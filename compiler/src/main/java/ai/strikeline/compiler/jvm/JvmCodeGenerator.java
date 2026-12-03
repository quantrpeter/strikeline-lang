package ai.strikeline.compiler.jvm;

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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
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
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

import ai.strikeline.compiler.bytecode.Chunk;
import ai.strikeline.compiler.bytecode.Constant;
import ai.strikeline.compiler.bytecode.OpCode;
import ai.strikeline.compiler.bytecode.SlbcModule;
import ai.strikeline.compiler.bytecode.SlbcWriter;

/**
 * Translates a {@link SlbcModule} into a JVM class. Every chunk becomes a static method
 * {@code chunk$N(StrategyContext ctx, Object... params)}; the StrikeLine operand stack maps 1:1 onto the JVM
 * operand stack (all values are {@code Object}), operators call {@code ai.strikeline.runtime.Rt}, and calls and
 * literals use {@code invokedynamic} so each call site gets its own indicator state. The module tables are
 * embedded as the original {@code .slbc}, and {@code main} hands everything to the StrikeLine runtime.
 */
public final class JvmCodeGenerator {

    private static final ClassDesc CD_CONTEXT = ClassDesc.of("ai.strikeline.runtime.StrategyContext");
    private static final ClassDesc CD_RT = ClassDesc.of("ai.strikeline.runtime.Rt");
    private static final ClassDesc CD_RUNTIME = ClassDesc.of("ai.strikeline.runtime.StrikeLineRuntime");
    private static final ClassDesc CD_PRINT_STREAM = ClassDesc.of("java.io.PrintStream");
    private static final ClassDesc CD_METHOD_HANDLES = ClassDesc.of("java.lang.invoke.MethodHandles");

    private static final MethodTypeDesc MT_UNARY = MethodTypeDesc.of(CD_Object, CD_Object);
    private static final MethodTypeDesc MT_BINARY = MethodTypeDesc.of(CD_Object, CD_Object, CD_Object);
    private static final MethodTypeDesc MT_LOAD_SLOT = MethodTypeDesc.of(CD_Object, CD_int);
    private static final MethodTypeDesc MT_MEMBER = MethodTypeDesc.of(CD_Object, CD_Object, CD_String);
    private static final MethodTypeDesc MT_FROM_STRING = MethodTypeDesc.of(CD_Object, CD_String);
    private static final MethodTypeDesc MT_SLBC = MethodTypeDesc.of(CD_String);

    private static final DirectMethodHandleDesc BSM_CALL = bootstrap("bootstrapCall", false);
    private static final DirectMethodHandleDesc BSM_CALL_KW = bootstrap("bootstrapCallKw", true);
    private static final DirectMethodHandleDesc BSM_ARRAY = bootstrap("bootstrapArray", false);
    private static final DirectMethodHandleDesc BSM_OBJECT = bootstrap("bootstrapObject", true);
    private static final DirectMethodHandleDesc BSM_STRUCT = bootstrap("bootstrapStruct", true);

    /** Max chars per embedded string constant (each byte ≤ 2 bytes of modified UTF-8, limit 65535). */
    private static final int SEGMENT = 16_384;

    private final SlbcModule module;
    private final ClassDesc self;

    private JvmCodeGenerator(SlbcModule module, String className) {
        this.module = module;
        this.self = ClassDesc.of(className);
    }

    /** Generates the class file bytes for {@code className} (a binary name, e.g. {@code MA_Crossover}). */
    public static byte[] generate(SlbcModule module, String className) {
        return new JvmCodeGenerator(module, className).generate();
    }

    /** Derives a valid Java class name from a source file name, e.g. {@code Multi-TF.sl → Multi_TF}. */
    public static String classNameFor(Path source) {
        String base = source.getFileName().toString();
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

    private byte[] generate() {
        String embedded = embeddedModule();
        String sourceFile = Path.of(module.sourceName()).getFileName().toString();
        return ClassFile.of().build(self, cb -> {
            cb.withVersion(ClassFile.JAVA_25_VERSION, 0);
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
            cb.withSuperclass(CD_Object);
            cb.with(SourceFileAttribute.of(sourceFile));

            cb.withMethodBody("main", MethodTypeDesc.of(CD_void, CD_String.arrayType()),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> {
                        code.invokestatic(CD_METHOD_HANDLES, "lookup", MethodTypeDesc.of(CD_MethodHandles_Lookup));
                        code.invokestatic(self, "$slbc", MT_SLBC);
                        code.aload(0);
                        code.invokestatic(CD_RUNTIME, "launch", MethodTypeDesc.of(CD_void, CD_MethodHandles_Lookup,
                                CD_String, CD_String.arrayType()));
                        code.return_();
                    });

            // Embedding entry point: run(args, out, err) returns the exit status instead of exiting.
            cb.withMethodBody("run", MethodTypeDesc.of(CD_int, CD_String.arrayType(), CD_PRINT_STREAM, CD_PRINT_STREAM),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> {
                        code.invokestatic(CD_METHOD_HANDLES, "lookup", MethodTypeDesc.of(CD_MethodHandles_Lookup));
                        code.invokestatic(self, "$slbc", MT_SLBC);
                        code.aload(0);
                        code.aload(1);
                        code.aload(2);
                        code.invokestatic(CD_RUNTIME, "run", MethodTypeDesc.of(CD_int, CD_MethodHandles_Lookup,
                                CD_String, CD_String.arrayType(), CD_PRINT_STREAM, CD_PRINT_STREAM));
                        code.ireturn();
                    });

            cb.withMethodBody("$slbc", MT_SLBC, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, code -> {
                code.ldc(embedded.substring(0, Math.min(SEGMENT, embedded.length())));
                for (int start = SEGMENT; start < embedded.length(); start += SEGMENT) {
                    code.ldc(embedded.substring(start, Math.min(start + SEGMENT, embedded.length())));
                    code.invokevirtual(CD_String, "concat", MethodTypeDesc.of(CD_String, CD_String));
                }
                code.areturn();
            });

            for (int i = 0; i < module.chunks().size(); i++) {
                Chunk chunk = module.chunks().get(i);
                cb.withMethodBody("chunk$" + i, chunkType(chunk),
                        ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC | ClassFile.ACC_SYNTHETIC,
                        code -> emitChunk(code, chunk));
            }
        });
    }

    private String embeddedModule() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            SlbcWriter.write(module, bytes);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toString(StandardCharsets.ISO_8859_1);
    }

    private static MethodTypeDesc chunkType(Chunk chunk) {
        ClassDesc[] params = new ClassDesc[chunk.params().size() + 1];
        params[0] = CD_CONTEXT;
        for (int i = 1; i < params.length; i++) {
            params[i] = CD_Object;
        }
        return MethodTypeDesc.of(CD_Object, params);
    }

    // ------------------------------------------------------------------ instruction translation

    private void emitChunk(CodeBuilder code, Chunk chunk) {
        // JVM slot 0 = ctx; StrikeLine local n = JVM slot n + 1. Locals start as na so every path verifies.
        for (int local = chunk.params().size(); local < chunk.maxLocals(); local++) {
            code.aconst_null();
            code.astore(local + 1);
        }
        List<Chunk.Instruction> instructions = chunk.code();
        Label[] labels = new Label[instructions.size()];
        for (int pc = 0; pc < labels.length; pc++) {
            labels[pc] = code.newLabel();
        }
        for (int pc = 0; pc < instructions.size(); pc++) {
            code.labelBinding(labels[pc]);
            emit(code, instructions.get(pc), labels);
        }
    }

    private void emit(CodeBuilder code, Chunk.Instruction ins, Label[] labels) {
        int k = ins.operand();
        switch (ins.op()) {
            case NOP -> code.nop();
            case PUSH_CONST -> pushConstant(code, module.constants().get(k));
            case PUSH_NULL -> code.aconst_null();
            case PUSH_TRUE -> code.getstatic(CD_Boolean, "TRUE", CD_Boolean);
            case PUSH_FALSE -> code.getstatic(CD_Boolean, "FALSE", CD_Boolean);

            case LOAD_LOCAL -> code.aload(k + 1);
            case STORE_LOCAL -> code.astore(k + 1);
            case LOAD_CONST -> contextLoad(code, "constValue", k);
            case LOAD_INPUT -> contextLoad(code, "inputValue", k);
            case LOAD_SERIES -> contextLoad(code, "series", k);
            case LOAD_STATE -> contextLoad(code, "state", k);
            case LOAD_FUNC -> contextLoad(code, "function", k);
            case STORE_STATE -> {
                code.aload(0);
                code.swap();
                code.loadConstant(k);
                code.invokevirtual(CD_CONTEXT, "setState", MethodTypeDesc.of(CD_void, CD_Object, CD_int));
            }
            case LOAD_GLOBAL -> {
                code.aload(0);
                code.ldc(name(k));
                code.invokevirtual(CD_CONTEXT, "global", MT_FROM_STRING);
            }

            case GET_MEMBER -> member(code, "getMember", k);
            case GET_MEMBER_SAFE -> member(code, "getMemberSafe", k);
            case SET_MEMBER -> {
                code.ldc(name(k));
                code.invokestatic(CD_RT, "setMember", MethodTypeDesc.of(CD_void, CD_Object, CD_Object, CD_String));
            }
            case INDEX -> code.invokestatic(CD_RT, "index", MT_BINARY);
            case SET_INDEX -> code.invokestatic(CD_RT, "setIndex",
                    MethodTypeDesc.of(CD_void, CD_Object, CD_Object, CD_Object));

            case CALL -> indy(code, BSM_CALL, "call", k + 1);
            case CALL_KW -> {
                List<String> names = module.constants().get(k).names();
                indy(code, BSM_CALL_KW, "call", names.size() + 1, names);
            }
            case NEW_ARRAY -> indy(code, BSM_ARRAY, "array", k);
            case NEW_OBJECT -> {
                List<String> keys = module.constants().get(k).names();
                indy(code, BSM_OBJECT, "object", keys.size(), keys);
            }
            case NEW_STRUCT -> {
                List<String> shape = module.constants().get(k).names();
                indy(code, BSM_STRUCT, "struct", shape.size() - 1, shape);
            }

            case ADD -> binary(code, "add");
            case SUB -> binary(code, "sub");
            case MUL -> binary(code, "mul");
            case DIV -> binary(code, "div");
            case MOD -> binary(code, "mod");
            case EQ -> binary(code, "eq");
            case NE -> binary(code, "ne");
            case LT -> binary(code, "lt");
            case LE -> binary(code, "le");
            case GT -> binary(code, "gt");
            case GE -> binary(code, "ge");
            case NEG -> code.invokestatic(CD_RT, "neg", MT_UNARY);
            case NOT -> code.invokestatic(CD_RT, "not", MT_UNARY);

            case JUMP -> code.goto_(target(labels, k));
            case JUMP_IF_FALSE -> {
                truthy(code);
                code.ifeq(target(labels, k));
            }
            case JUMP_IF_FALSE_OR_POP, JUMP_IF_TRUE_OR_POP -> {
                code.dup();
                truthy(code);
                if (ins.op() == OpCode.JUMP_IF_FALSE_OR_POP) {
                    code.ifeq(target(labels, k));
                } else {
                    code.ifne(target(labels, k));
                }
                code.pop();
            }
            case JUMP_IF_NOT_NULL_OR_POP -> {
                code.dup();
                code.ifnonnull(target(labels, k));
                code.pop();
            }
            case ITER_INIT -> code.invokestatic(CD_RT, "iter", MT_UNARY);
            case ITER_NEXT -> {
                code.dup();
                code.invokestatic(CD_RT, "hasNext", MethodTypeDesc.of(CD_boolean, CD_Object));
                code.ifeq(target(labels, k));
                code.dup();
                code.invokestatic(CD_RT, "next", MT_UNARY);
            }

            case POP -> code.pop();
            case DUP -> code.dup();
            case DUP2 -> code.dup2();
            case RETURN -> {
                code.aconst_null();
                code.areturn();
            }
            case RETURN_VALUE -> code.areturn();
        }
    }

    private void pushConstant(CodeBuilder code, Constant c) {
        switch (c.tag()) {
            case INT -> {
                code.loadConstant((Long) c.value());
                code.invokestatic(CD_Long, "valueOf", MethodTypeDesc.of(CD_Long, CD_long));
            }
            case FLOAT -> {
                code.loadConstant((Double) c.value());
                code.invokestatic(CD_Double, "valueOf", MethodTypeDesc.of(CD_Double, CD_double));
            }
            case STRING -> code.ldc((String) c.value());
            case DECIMAL -> fromString(code, "decimal", (String) c.value());
            case SYMBOL -> fromString(code, "symbol", (String) c.value());
            case TIMESTAMP -> fromString(code, "timestamp", (String) c.value());
            case DURATION -> {
                code.loadConstant((Long) c.value());
                code.invokestatic(CD_RT, "duration", MethodTypeDesc.of(CD_Object, CD_long));
            }
            case NAME, NAMES, STRUCT_SHAPE -> throw new IllegalStateException("Cannot push constant of tag " + c.tag());
        }
    }

    private static void fromString(CodeBuilder code, String factory, String text) {
        code.ldc(text);
        code.invokestatic(CD_RT, factory, MT_FROM_STRING);
    }

    private static void contextLoad(CodeBuilder code, String method, int slot) {
        code.aload(0);
        code.loadConstant(slot);
        code.invokevirtual(CD_CONTEXT, method, MT_LOAD_SLOT);
    }

    private void member(CodeBuilder code, String method, int nameConstant) {
        code.ldc(name(nameConstant));
        code.invokestatic(CD_RT, method, MT_MEMBER);
    }

    private static void binary(CodeBuilder code, String method) {
        code.invokestatic(CD_RT, method, MT_BINARY);
    }

    private static void truthy(CodeBuilder code) {
        code.invokestatic(CD_RT, "truthy", MethodTypeDesc.of(CD_boolean, CD_Object));
    }

    private static void indy(CodeBuilder code, DirectMethodHandleDesc bootstrap, String name, int operands) {
        indy(code, bootstrap, name, operands, List.of());
    }

    private static void indy(CodeBuilder code, DirectMethodHandleDesc bootstrap, String name, int operands,
                             List<String> staticArgs) {
        MethodTypeDesc type = MethodTypeDesc.of(CD_Object, Collections.nCopies(operands, CD_Object));
        code.invokedynamic(DynamicCallSiteDesc.of(bootstrap, name, type,
                staticArgs.toArray(ConstantDesc[]::new)));
    }

    private String name(int constant) {
        return (String) module.constants().get(constant).value();
    }

    private static Label target(Label[] labels, int pc) {
        if (pc < 0 || pc >= labels.length) {
            throw new IllegalStateException("Jump target " + pc + " outside chunk of " + labels.length + " instructions");
        }
        return labels[pc];
    }

    private static DirectMethodHandleDesc bootstrap(String name, boolean withNames) {
        MethodTypeDesc type = withNames
                ? MethodTypeDesc.of(CD_CallSite, CD_MethodHandles_Lookup, CD_String, CD_MethodType, CD_String.arrayType())
                : MethodTypeDesc.of(CD_CallSite, CD_MethodHandles_Lookup, CD_String, CD_MethodType);
        return MethodHandleDesc.ofMethod(DirectMethodHandleDesc.Kind.STATIC, CD_RT, name, type);
    }
}
