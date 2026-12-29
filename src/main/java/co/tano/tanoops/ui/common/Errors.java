package co.tano.tanoops.ui.common;

import co.tano.tanoops.github.GitHubException;
import co.tano.tanoops.security.Keychain.KeychainException;
import co.tano.tanoops.service.AppService;
import co.tano.tanoops.service.DeployService;
import co.tano.tanoops.service.ServerService;
import co.tano.tanoops.ssh.CommandTimeoutException;
import co.tano.tanoops.ssh.HostKeyException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import org.apache.sshd.common.SshException;

/**
 * Messages people can act on; never a stack trace.
 */
public final class Errors {

    private Errors() {
    }

    public static String describe(Throwable error) {
        Throwable root = rootOf(error);
        if (error instanceof IllegalArgumentException) {
            return error.getMessage();
        }
        if (error instanceof ServerService.ServerNotSuitableException
                || error instanceof DeployService.DeployFailedException
                || error instanceof DeployService.DeployKeyNeededException
                || error instanceof AppService.KeyNotAcceptedException
                || error instanceof GitHubException
                || error instanceof HostKeyException) {
            return error.getMessage();
        }
        if (error instanceof CommandTimeoutException) {
            return "The server took too long to answer. " + error.getMessage();
        }
        if (error instanceof KeychainException) {
            return "TanoOps could not use this computer's keychain: " + error.getMessage()
                    + ". Unlock the keychain (or allow access when asked) and try again.";
        }
        if (root instanceof UnknownHostException) {
            return "That server name could not be found. Check the IP address or name.";
        }
        if (root instanceof ConnectException || root instanceof NoRouteToHostException) {
            return "Could not connect to the server. Check the IP address and port, and that the server is running.";
        }
        if (root instanceof SocketTimeoutException) {
            return "The server did not answer in time. Check the IP address and your internet connection.";
        }
        if (error instanceof SshException || root instanceof SshException) {
            String m = String.valueOf(error.getMessage()).toLowerCase(Locale.ROOT);
            if (m.contains("auth") || m.contains("no more authentication methods")) {
                return "The server refused the login. Check the root password (or, for a prepared server, "
                        + "that your key was installed on it).";
            }
            return "SSH problem: " + error.getMessage();
        }
        if (error instanceof CancellationException || error instanceof InterruptedException) {
            return "Stopped.";
        }
        if (error instanceof IOException) {
            return error.getMessage();
        }
        return "Unexpected problem: " + error;
    }

    private static Throwable rootOf(Throwable error) {
        Throwable t = error;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t;
    }
}
