package co.tano.tanoops.security;

import com.github.javakeyring.BackendNotSupportedException;
import com.github.javakeyring.Keyring;
import com.github.javakeyring.PasswordAccessException;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Saves the GitHub token and private key in the OS keychain.
 *
 * <p>macOS Keychain, Windows Credential Manager, or the Linux Secret Service, all under
 * the service name {@value #SERVICE}. Secrets are never written to files by TanoOps.
 */
public final class Keychain {

    public static final String SERVICE = "TanoOps";

    /** Entry names. */
    public static final String GITHUB_TOKEN = "github-token";
    public static final String SSH_PRIVATE_KEY = "ssh-private-key";

    /** Where secrets are kept; the OS keychain in the app, a map in tests. */
    public interface Store {
        /** The secret, or {@code null} if there is none. */
        String get(String account) throws KeychainException;

        void put(String account, String secret) throws KeychainException;

        void delete(String account) throws KeychainException;
    }

    /** The keychain could not be used (locked, access denied, or not available). */
    public static final class KeychainException extends Exception {
        public KeychainException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final Store store;

    public Keychain(Store store) {
        this.store = store;
    }

    /** Uses the operating system's keychain. */
    public static Keychain system() {
        return new Keychain(new OsStore());
    }

    /** Keeps secrets in memory only; for tests. */
    public static Keychain inMemory() {
        return new Keychain(new MemoryStore());
    }

    public Optional<String> read(String account) throws KeychainException {
        String value = store.get(account);
        return value == null || value.isEmpty() ? Optional.empty() : Optional.of(value);
    }

    public void save(String account, String secret) throws KeychainException {
        if (secret == null || secret.isEmpty()) {
            throw new IllegalArgumentException("Empty secret for " + account);
        }
        store.put(account, secret);
    }

    public void delete(String account) throws KeychainException {
        store.delete(account);
    }

    /**
     * java-keyring reports a missing entry with the same exception as real failures; only
     * these messages (macOS, Linux Secret Service, Windows, KDE) mean "not found".
     */
    static boolean isNotFound(String message) {
        return message != null && (message.startsWith("No stored credentials match")
                || message.equalsIgnoreCase("Password not Found")
                || message.startsWith("Password is not in wallet")
                || message.equals("Error code 1168"));
    }

    private static final class OsStore implements Store {

        private Keyring keyring;

        /** Opened on first use, so a missing keychain is reported where it matters, not at start-up. */
        private Keyring keyring() throws KeychainException {
            if (keyring == null) {
                try {
                    keyring = Keyring.create();
                } catch (BackendNotSupportedException e) {
                    throw new KeychainException("No supported keychain on this computer", e);
                }
            }
            return keyring;
        }

        @Override
        public synchronized String get(String account) throws KeychainException {
            try {
                return keyring().getPassword(SERVICE, account);
            } catch (PasswordAccessException e) {
                if (isNotFound(e.getMessage())) {
                    return null;
                }
                // Locked or access denied: must not look like "no key", or a new key would
                // silently replace the user's real one.
                throw new KeychainException("Cannot read " + account + " from the keychain", e);
            }
        }

        @Override
        public synchronized void put(String account, String secret) throws KeychainException {
            try {
                keyring().setPassword(SERVICE, account, secret);
            } catch (PasswordAccessException e) {
                throw new KeychainException("Cannot save " + account + " in the keychain", e);
            }
        }

        @Override
        public synchronized void delete(String account) throws KeychainException {
            if (get(account) == null) {
                return;
            }
            try {
                keyring().deletePassword(SERVICE, account);
            } catch (PasswordAccessException e) {
                throw new KeychainException("Cannot delete " + account + " from the keychain", e);
            }
        }
    }

    private static final class MemoryStore implements Store {

        private final Map<String, String> secrets = new ConcurrentHashMap<>();

        @Override
        public String get(String account) {
            return secrets.get(account);
        }

        @Override
        public void put(String account, String secret) {
            secrets.put(account, secret);
        }

        @Override
        public void delete(String account) {
            secrets.remove(account);
        }
    }
}
