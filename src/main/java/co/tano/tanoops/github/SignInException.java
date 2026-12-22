package co.tano.tanoops.github;

/**
 * GitHub sign-in did not complete, for a reason the user can act on.
 */
public final class SignInException extends Exception {

    public enum Reason {
        /** The user pressed Cancel in GitHub. */
        DENIED,
        /** The code was not entered in time; start again. */
        EXPIRED,
        /** Cancelled in TanoOps. */
        CANCELLED,
        /** The TanoOps OAuth app is missing, wrong, or has device flow turned off. */
        MISCONFIGURED
    }

    private final Reason reason;

    public SignInException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
