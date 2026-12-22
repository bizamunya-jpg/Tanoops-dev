package co.tano.tanoops.ssh;

import co.tano.tanoops.security.Keychain;
import co.tano.tanoops.security.Keychain.KeychainException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.PublicKey;
import java.util.Iterator;
import org.apache.sshd.common.NamedResource;
import org.apache.sshd.common.config.keys.FilePasswordProvider;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.config.keys.PublicKeyEntry;
import org.apache.sshd.common.config.keys.writer.openssh.OpenSSHKeyPairResourceWriter;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.apache.sshd.common.util.security.SecurityUtils;

/**
 * Creates and loads the user's ed25519 key (kept in the OS keychain).
 *
 * <p>The private key is stored in OpenSSH format in the keychain only; it is never
 * written to disk. Servers get the public half as an {@code authorized_keys} line.
 */
public final class KeyService {

    private final Keychain keychain;
    private KeyPair cached;

    public KeyService(Keychain keychain) {
        this.keychain = keychain;
    }

    /**
     * The user's key: loaded from the keychain, or created and saved on first use.
     *
     * @param comment label for a new key, e.g. {@code tanoops-<github login>}
     */
    public synchronized KeyPair loadOrCreate(String comment) throws IOException, KeychainException {
        if (cached != null) {
            return cached;
        }
        var stored = keychain.read(Keychain.SSH_PRIVATE_KEY);
        if (stored.isPresent()) {
            cached = parse(stored.get());
        } else {
            KeyPair key = generate();
            keychain.save(Keychain.SSH_PRIVATE_KEY, format(key, comment));
            cached = key;
        }
        return cached;
    }

    /** Deletes the key from the keychain, e.g. on sign-out. Servers keep the public half. */
    public synchronized void delete() throws KeychainException {
        keychain.delete(Keychain.SSH_PRIVATE_KEY);
        cached = null;
    }

    /** The line to add to a server's {@code ~/.ssh/authorized_keys}. */
    public static String authorizedKeysLine(PublicKey key, String comment) {
        if (comment.chars().anyMatch(c -> c <= ' ' || c == 0x7f)) {
            throw new IllegalArgumentException("Key comment must be one word: " + comment);
        }
        return PublicKeyEntry.toString(key) + " " + comment;
    }

    /** SHA-256 fingerprint, as {@code ssh-keygen -l} shows it. */
    public static String fingerprint(PublicKey key) {
        return KeyUtils.getFingerPrint(key);
    }

    static KeyPair generate() throws IOException {
        try {
            return KeyUtils.generateKeyPair(KeyPairProvider.SSH_ED25519, 256);
        } catch (GeneralSecurityException e) {
            throw new IOException("Cannot create an ed25519 key", e);
        }
    }

    static String format(KeyPair key, String comment) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            OpenSSHKeyPairResourceWriter.INSTANCE.writePrivateKey(key, comment, null, out);
        } catch (GeneralSecurityException e) {
            throw new IOException("Cannot encode the key", e);
        }
        return out.toString(StandardCharsets.US_ASCII);
    }

    static KeyPair parse(String openSsh) throws IOException {
        try {
            Iterable<KeyPair> keys = SecurityUtils.loadKeyPairIdentities(null,
                    NamedResource.ofName("keychain:" + Keychain.SSH_PRIVATE_KEY),
                    new ByteArrayInputStream(openSsh.getBytes(StandardCharsets.US_ASCII)),
                    FilePasswordProvider.EMPTY);
            Iterator<KeyPair> it = keys == null ? null : keys.iterator();
            if (it == null || !it.hasNext()) {
                throw new IOException("The key in the keychain is empty or unreadable");
            }
            return it.next();
        } catch (GeneralSecurityException e) {
            throw new IOException("The key in the keychain is unreadable", e);
        }
    }
}
