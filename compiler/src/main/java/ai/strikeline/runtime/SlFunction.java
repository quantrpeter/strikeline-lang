package ai.strikeline.runtime;

/** A compiled {@code fn} declaration, backed by a generated static method. */
final class SlFunction implements SlCallable {

    private final StrategyContext context;
    private final String method;
    private final String name;
    private final String[] params;

    SlFunction(StrategyContext context, String method, String name, String[] params) {
        this.context = context;
        this.method = method;
        this.name = name;
        this.params = params;
    }

    @Override
    public Object call(SiteState site, Object[] args, String[] names) {
        return context.invoke(method, Args.bind(name, args, names, params.length, params));
    }

    @Override
    public String toString() {
        return "<fn " + name + ">";
    }
}
