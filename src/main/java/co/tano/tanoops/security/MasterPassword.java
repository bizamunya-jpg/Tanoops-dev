package co.tano.tanoops.security;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;

/**
 * Optional local lock (Argon2 hash, stored only on this laptop).
 *
 * <p>Only an Argon2id hash is stored, in {@code ~/.tanoops/master-password}, in the usual
 * {@code $argon2id$v=19$m=…,t=…,p=…$salt$hash} form. It locks the app on a shared laptop;
 * the secrets themselves stay protected by the OS keychain. Hashing takes a noticeable
 * moment on purpose, so call it off the JavaFX thread.
 */
public final class MasterPassword {

    public static final int MIN_LENGTH = 8;

    /** Argon2id cost. */
    public record Cost(int memoryKiB, int iterations, int parallelism) {
        /** 64 MiB, 3 passes: about a quarter of a second on a recent laptop. */
        public static final Cost DEFAULT = new Cost(64 * 1024, 3, 1);
    }

    private static final Pattern FORMAT = Pattern.compile(
            "\\$argon2id\\$v=19\\$m=(\\d+),t=(\\d+),p=(\\d+)\\$([A-Za-z0-9+/]+)\\$([A-Za-z0-9+/]+)");
    private static final int SALT_BYTES = 16;
    private static final int HASH_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Path file;
    private final Cost cost;

    public static MasterPassword inUserHome() {
        return new MasterPassword(Path.of(System.getProperty("user.home"), ".tanoops", "master-password"),
                Cost.DEFAULT);
    }

    public MasterPassword(Path file, Cost cost) {
        this.file = file;
        this.cost = cost;
    }

    public boolean isSet() {
        return Files.exists(file);
    }

    /** Sets or replaces the master password. */
    public void set(char[] password) throws IOException {
        if (password == null || password.length < MIN_LENGTH) {
            throw new IllegalArgumentException("The master password needs at least " + MIN_LENGTH + " characters.");
        }
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        byte[] hash = hash(password, salt, cost);
        Base64.Encoder b64 = Base64.getEncoder().withoutPadding();
        String line = "$argon2id$v=19$m=" + cost.memoryKiB() + ",t=" + cost.iterations() + ",p="
                + cost.parallelism() + "$" + b64.encodeToString(salt) + "$" + b64.encodeToString(hash) + "\n";
        write(line);
    }

    /** True if {@code password} matches. False when no master password is set. */
    public boolean verify(char[] password) throws IOException {
        if (!isSet() || password == null) {
            return false;
        }
        Matcher m = FORMAT.matcher(Files.readString(file, StandardCharsets.US_ASCII).trim());
        if (!m.matches()) {
            throw new IOException("The master password file is damaged: " + file);
        }
        Cost stored = new Cost(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                Integer.parseInt(m.group(3)));
        if (stored.memoryKiB() > 1024 * 1024 || stored.iterations() > 20 || stored.parallelism() > 16) {
            throw new IOException("The master password file has unreasonable settings: " + file);
        }
        Base64.Decoder b64 = Base64.getDecoder();
        byte[] expected = b64.decode(m.group(5));
        byte[] actual = hash(password, b64.decode(m.group(4)), stored);
        return MessageDigest.isEqual(expected, actual);
    }

    /** Removes the lock. */
    public void clear() throws IOException {
        Files.deleteIfExists(file);
    }

    private static byte[] hash(char[] password, byte[] salt, Cost cost) {
        ByteBuffer encoded = StandardCharsets.UTF_8.encode(CharBuffer.wrap(password));
        byte[] bytes = new byte[encoded.remaining()];
        encoded.get(bytes);
        Arrays.fill(encoded.array(), (byte) 0);
        try {
            Argon2BytesGenerator generator = new Argon2BytesGenerator();
            generator.init(new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                    .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                    .withMemoryAsKB(cost.memoryKiB())
                    .withIterations(cost.iterations())
                    .withParallelism(cost.parallelism())
                    .withSalt(salt)
                    .build());
            byte[] out = new byte[HASH_BYTES];
            generator.generateBytes(bytes, out);
            return out;
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private void write(String text) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, text, StandardCharsets.US_ASCII);
        if (tmp.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"));
        }
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
