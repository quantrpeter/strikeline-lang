package ai.strikeline.runtime;

/** A time series; indexing reads history ({@code 0} = current bar), arithmetic uses the current value. */
public interface SeriesRef {

    /** Value {@code offset} bars ago, or {@code null} (na) when that bar is not available. */
    Object at(int offset);

    String name();
}
