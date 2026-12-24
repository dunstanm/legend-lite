package com.legend.error;

/**
 * The input may be valid; the FEATURE is not built. One greppable type for
 * the whole backlog (was: a mix of UnsupportedOperationException and
 * IllegalStateException "not yet implemented" — AUDIT_2026_07 §11).
 */
public class NotImplementedException extends RuntimeException {

    private final @com.legend.base.Nullable CatalogFeature feature;

    /** {@code message}, of {@code feature}: the refused rows of the parity program group by it. */
    public NotImplementedException(CatalogFeature feature, String message) {
        super(message);
        this.feature = feature;
    }

    public NotImplementedException(String message) {
        super(message);
        this.feature = null;
    }

    /** {@code message}, a construct lite does not run, over {@code cause}: what refused it, kept so a reader of the
     *  chain can tell the model's own error beneath from lite's gap (the compile check's,
     *  {@code SpecCompiler.checkEveryBody}). */
    public NotImplementedException(String message, Throwable cause) {
        super(message, cause);
        this.feature = null;
    }

    /** The feature {@code thrown} is refused for: that of the first refusal in its causes that names one, or null. */
    public static @com.legend.base.Nullable CatalogFeature featureOf(Throwable thrown) {
        for (Throwable t = thrown; t != null; t = t.getCause()) {
            if (t instanceof NotImplementedException refusal && refusal.feature != null) {
                return refusal.feature;
            }
        }
        return null;
    }
}
