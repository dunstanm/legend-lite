package com.legend.error;

/**
 * The input may be valid; the FEATURE is not built. One greppable type for
 * the whole backlog (was: a mix of UnsupportedOperationException and
 * IllegalStateException "not yet implemented" — AUDIT_2026_07 §11).
 */
public class NotImplementedException extends RuntimeException {

    public NotImplementedException(String message) {
        super(message);
    }

    /** {@code message}, a construct lite does not run, over {@code cause}: what refused it, kept so a reader of the
     *  chain can tell the model's own error beneath from lite's gap (the compile check's,
     *  {@code SpecCompiler.checkEveryBody}). */
    public NotImplementedException(String message, Throwable cause) {
        super(message, cause);
    }
}
