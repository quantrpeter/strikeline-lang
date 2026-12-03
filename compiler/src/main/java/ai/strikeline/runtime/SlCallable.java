package ai.strikeline.runtime;

/** Anything callable from StrikeLine code: built-ins, indicators and compiled {@code fn} declarations. */
@FunctionalInterface
public interface SlCallable {

    /**
     * @param site  per-call-site state (indicators keep incremental history here)
     * @param names {@code null} for positional calls, otherwise one entry per argument ({@code ""} = positional)
     */
    Object call(SiteState site, Object[] args, String[] names);
}
