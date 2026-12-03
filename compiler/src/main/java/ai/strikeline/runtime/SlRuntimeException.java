package ai.strikeline.runtime;

/** A StrikeLine runtime error, reported to the user without a Java stack trace. */
public final class SlRuntimeException extends RuntimeException {

    private String where;

    public SlRuntimeException(String message) {
        super(message);
    }

    /** Attaches the first (innermost) location, e.g. {@code onBar at bar 37}. */
    SlRuntimeException at(String location) {
        if (where == null) {
            where = location;
        }
        return this;
    }

    public String where() {
        return where;
    }
}
