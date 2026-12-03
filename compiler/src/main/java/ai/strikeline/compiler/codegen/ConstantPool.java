package ai.strikeline.compiler.codegen;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import ai.strikeline.compiler.bytecode.Constant;

/** Deduplicating constant pool. */
final class ConstantPool {

    private final Map<Constant, Integer> indexes = new LinkedHashMap<>();

    int add(Constant.Tag tag, Object value) {
        return indexes.computeIfAbsent(new Constant(tag, value), c -> indexes.size());
    }

    int name(String name) {
        return add(Constant.Tag.NAME, name);
    }

    int names(List<String> names) {
        return add(Constant.Tag.NAMES, List.copyOf(names));
    }

    List<Constant> toList() {
        return new ArrayList<>(indexes.keySet());
    }
}
