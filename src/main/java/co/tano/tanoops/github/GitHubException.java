package co.tano.tanoops.github;

import java.io.IOException;

/**
 * GitHub answered with an error status.
 */
public final class GitHubException extends IOException {

    private final int status;

    public GitHubException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int status() {
        return status;
    }

    /** The token is missing, expired or revoked: sign in again. */
    public boolean isUnauthorized() {
        return status == 401;
    }
}
