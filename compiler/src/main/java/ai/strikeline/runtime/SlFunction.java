package ai.strikeline.runtime;

/** A compiled {@code fn} declaration. */
final class SlFunction implements SlCallable {

    private final StrategyContext context;
    private final int chunk;
    private final String name;
    private final String[] params;

    SlFunction(StrategyContext context, int chunk, String name, String[] params) {
        this.context = context;
        this.chunk = chunk;
        this.name = name;
        this.params = params;
    }

    @Override
    public Object call(SiteState site, Object[] args, String[] names) {
        return context.invokeChunk(chunk, Args.bind(name, args, names, params.length, params));
    }

    @Override
    public String toString() {
        return "<fn " + name + ">";
    }
}
