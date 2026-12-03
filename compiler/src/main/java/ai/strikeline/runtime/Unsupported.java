package ai.strikeline.runtime;

/**
 * Placeholder for a name the compiler accepts but this runtime does not implement yet (multi-symbol data,
 * options, FFI, ...). Fails with a clear message when called or when a member is read.
 */
final class Unsupported implements SlCallable {

    private final String name;
    private final String kind;

    Unsupported(String name, String kind) {
        this.name = name;
        this.kind = kind;
    }

    @Override
    public Object call(SiteState site, Object[] args, String[] names) {
        throw error(name);
    }

    SlRuntimeException member(String member) {
        return error(name + "." + member);
    }

    private SlRuntimeException error(String what) {
        return new SlRuntimeException(kind + " '" + what + "' is not supported by the JVM runtime yet");
    }

    @Override
    public String toString() {
        return "<unsupported " + name + ">";
    }
}
