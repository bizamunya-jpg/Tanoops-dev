package co.tano.tanoops.deploy;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Team access: the SSH keys that may log in to a server as root and deploy
 * ({@code team-keys.sh}). A teammate copies their public key from Settings; the person who
 * set up the server adds it here, and the teammate then uses Add existing app.
 */
public final class TeamKeys {

    public static final String SCRIPT = "team-keys.sh";
    /** {@code team-keys.sh}: the key line is not a valid ed25519 public key. */
    public static final int EXIT_BAD_KEY = 2;
    /** {@code team-keys.sh remove}: it would leave root with no key at all. */
    public static final int EXIT_LAST_KEY = 3;

    private static final String PREFIX = "KEY ";
    private static final Pattern ED25519 = Pattern.compile("ssh-ed25519 ([A-Za-z0-9+/]+=*) ([A-Za-z0-9._@-]+)");
    /** Any authorized_keys line: optional options, then type, key and comment. */
    private static final Pattern ANY = Pattern.compile(
            "(?:.*\\s)?((?:ssh|ecdsa|sk)-[A-Za-z0-9@.-]+) ([A-Za-z0-9+/]+=*)(?: (.*))?");
    private static final byte[] ED25519_HEADER = {0, 0, 0, 11, 's', 's', 'h', '-', 'e', 'd', '2', '5', '5', '1', '9',
            0, 0, 0, 32};

    /**
     * One key the server accepts.
     *
     * @param line        the whole {@code authorized_keys} line, as the server has it
     * @param comment     who it is, e.g. {@code tanoops-alice}; empty if the line has none
     * @param fingerprint {@code SHA256:...} as {@code ssh-keygen -l} shows it
     */
    public record Key(String line, String type, String comment, String fingerprint) {
    }

    private TeamKeys() {
    }

    /** Prints the keys root accepts. */
    public static Step.Script list() {
        return new Step.Script("Read who can log in", SCRIPT, List.of("list"), true);
    }

    /** Lets {@code keyLine} log in as root and deploy. */
    public static Step.Script add(String keyLine) {
        String line = normalize(keyLine)
                .orElseThrow(() -> new IllegalArgumentException("That is not a TanoOps public key. Ask your teammate "
                        + "to copy it from TanoOps → Settings → Your public key (it starts with ssh-ed25519)."));
        return new Step.Script("Add " + comment(line) + " to the server", SCRIPT, List.of("add", line), true);
    }

    /** Removes the line (exactly as {@link #list} reported it) for root and deploy. */
    public static Step.Script remove(Key key) {
        return new Step.Script("Remove " + (key.comment().isEmpty() ? key.fingerprint() : key.comment())
                + " from the server", SCRIPT, List.of("remove", key.line()), true);
    }

    /**
     * The key line in the form servers store, or empty if it is not a single valid
     * ed25519 public key line ({@code ssh-ed25519 <key> <comment>}).
     */
    public static Optional<String> normalize(String keyLine) {
        if (keyLine == null) {
            return Optional.empty();
        }
        String line = keyLine.strip().replaceAll("[ \\t]+", " ");
        Matcher m = ED25519.matcher(line);
        if (!m.matches()) {
            return Optional.empty();
        }
        byte[] blob;
        try {
            blob = Base64.getDecoder().decode(m.group(1));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
        if (blob.length != ED25519_HEADER.length + 32
                || !Arrays.equals(Arrays.copyOf(blob, ED25519_HEADER.length), ED25519_HEADER)) {
            return Optional.empty();
        }
        return Optional.of(line);
    }

    /** The keys from {@code team-keys.sh list}'s output. */
    public static List<Key> parse(List<String> lines) {
        List<Key> keys = new ArrayList<>();
        for (String l : lines) {
            if (!l.startsWith(PREFIX)) {
                continue;
            }
            String line = l.substring(PREFIX.length()).strip();
            Matcher m = ANY.matcher(line);
            if (m.matches()) {
                keys.add(new Key(line, m.group(1), m.group(3) == null ? "" : m.group(3).strip(),
                        fingerprint(m.group(2))));
            }
        }
        return keys;
    }

    /** Whether two key lines are the same key, whatever their comments or options. */
    public static boolean sameKey(String a, String b) {
        Optional<String> ka = keyPart(a);
        return ka.isPresent() && ka.equals(keyPart(b));
    }

    private static Optional<String> keyPart(String line) {
        if (line == null) {
            return Optional.empty();
        }
        Matcher m = ANY.matcher(line.strip());
        return m.matches() ? Optional.of(m.group(1) + " " + m.group(2)) : Optional.empty();
    }

    /** {@code SHA256:} and the unpadded base64 of the key blob's SHA-256, like ssh-keygen. */
    static String fingerprint(String base64Blob) {
        try {
            byte[] blob = Base64.getDecoder().decode(base64Blob);
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(blob);
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(hash);
        } catch (IllegalArgumentException e) {
            return "SHA256:?";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String comment(String line) {
        return line.split(" ", 3)[2]; // normalized lines always have a comment
    }
}
