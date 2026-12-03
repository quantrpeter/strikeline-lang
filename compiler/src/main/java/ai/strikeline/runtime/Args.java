package ai.strikeline.runtime;

/** Binds positional and named call arguments to parameter names. */
final class Args {

    private Args() {
    }

    /** Returns values in {@code params} order; unset optional parameters are {@code null}. */
    static Object[] bind(String function, Object[] args, String[] names, int required, String... params) {
        Object[] bound = new Object[params.length];
        boolean[] set = new boolean[params.length];
        for (int i = 0; i < args.length; i++) {
            String name = names == null ? "" : names[i];
            int slot;
            if (name.isEmpty()) {
                slot = i;
                if (slot >= params.length) {
                    throw new SlRuntimeException(function + "() takes at most " + params.length + " argument(s), got "
                            + args.length);
                }
            } else {
                slot = indexOf(params, name);
                if (slot < 0) {
                    throw new SlRuntimeException(function + "() has no parameter '" + name + "' (parameters: "
                            + String.join(", ", params) + ")");
                }
                if (set[slot]) {
                    throw new SlRuntimeException(function + "() got multiple values for '" + name + "'");
                }
            }
            bound[slot] = args[i];
            set[slot] = true;
        }
        for (int i = 0; i < required; i++) {
            if (!set[i]) {
                throw new SlRuntimeException(function + "() missing required argument '" + params[i] + "'");
            }
        }
        return bound;
    }

    static void positionalOnly(String function, String[] names) {
        if (names != null) {
            for (String n : names) {
                if (!n.isEmpty()) {
                    throw new SlRuntimeException(function + "() does not accept named arguments");
                }
            }
        }
    }

    private static int indexOf(String[] params, String name) {
        for (int i = 0; i < params.length; i++) {
            if (params[i].equals(name)) {
                return i;
            }
        }
        return -1;
    }
}
