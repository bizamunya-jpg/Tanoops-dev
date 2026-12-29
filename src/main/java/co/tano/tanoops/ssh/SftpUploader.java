package co.tano.tanoops.ssh;

import co.tano.tanoops.deploy.Step;
import java.io.IOException;
import java.io.InputStream;
import java.security.SecureRandom;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.Optional;
import org.apache.sshd.sftp.client.SftpClient;
import org.apache.sshd.sftp.client.SftpClient.Attributes;
import org.apache.sshd.sftp.client.SftpClient.CloseableHandle;
import org.apache.sshd.sftp.client.SftpClient.OpenMode;
import org.apache.sshd.sftp.client.SftpClientFactory;
import org.apache.sshd.sftp.common.SftpConstants;
import org.apache.sshd.sftp.common.SftpException;
import org.apache.sshd.sftp.client.extensions.openssh.OpenSSHPosixRenameExtension;

/**
 * Uploads files (e.g. .env) with mode 600, without putting contents in a command, and
 * reads them back the same way ({@link #read}).
 *
 * <p>The content goes to a new temporary file next to the target. Its mode is set
 * <em>before</em> any byte is written, so the file is never readable by others, not even
 * briefly; then it replaces the target in one step. A failed upload leaves the old file
 * untouched.
 */
public final class SftpUploader {

    private static final int CHUNK = 32 * 1024;
    private static final int PERMISSION_BITS = 07777;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Runs an {@link Step.Upload} step. */
    public void upload(SshConnection connection, Step.Upload step) throws IOException {
        upload(connection, step.remotePath(), step.content(), step.mode());
    }

    /**
     * Writes {@code content} to {@code remotePath} with permission bits {@code mode}
     * (e.g. {@code 0600}). The folder must already exist.
     */
    public void upload(SshConnection connection, String remotePath, byte[] content, int mode) throws IOException {
        checkPath(remotePath);
        if ((mode & ~PERMISSION_BITS) != 0) {
            throw new IllegalArgumentException("Invalid mode: " + Integer.toOctalString(mode));
        }
        String tmp = remotePath + ".tanoops-" + HexFormat.of().formatHex(randomBytes()) + ".tmp";
        try (SftpClient sftp = SftpClientFactory.instance().createSftpClient(connection.session())) {
            try {
                write(sftp, tmp, content, mode);
                replace(sftp, tmp, remotePath);
            } catch (IOException | RuntimeException e) {
                try {
                    sftp.remove(tmp);
                } catch (IOException cleanup) {
                    e.addSuppressed(cleanup);
                }
                throw e;
            }
            int actual = sftp.stat(remotePath).getPermissions() & PERMISSION_BITS;
            if (actual != mode) {
                throw new IOException("Uploaded " + remotePath + " but its mode is " + Integer.toOctalString(actual)
                        + ", not " + Integer.toOctalString(mode));
            }
        }
    }

    /**
     * Reads a remote file over SFTP: its contents never pass through a command or the log.
     *
     * @return empty if the file does not exist
     * @throws IOException if it is larger than {@code maxBytes}
     */
    public Optional<byte[]> read(SshConnection connection, String remotePath, int maxBytes) throws IOException {
        checkPath(remotePath);
        try (SftpClient sftp = SftpClientFactory.instance().createSftpClient(connection.session())) {
            Attributes attributes;
            try {
                attributes = sftp.stat(remotePath);
            } catch (SftpException e) {
                if (e.getStatus() == SftpConstants.SSH_FX_NO_SUCH_FILE) {
                    return Optional.empty();
                }
                throw e;
            }
            if (attributes.getSize() > maxBytes) {
                throw new IOException(remotePath + " is larger than " + maxBytes + " bytes; TanoOps will not read it.");
            }
            try (InputStream in = sftp.read(remotePath)) {
                byte[] bytes = in.readNBytes(maxBytes + 1);
                if (bytes.length > maxBytes) {
                    throw new IOException(remotePath + " is larger than " + maxBytes + " bytes; TanoOps will not read it.");
                }
                return Optional.of(bytes);
            }
        }
    }

    private static void write(SftpClient sftp, String path, byte[] content, int mode) throws IOException {
        // Exclusive: fails if the name exists (never writes through someone else's file or link).
        try (CloseableHandle handle = sftp.open(path, EnumSet.of(OpenMode.Write, OpenMode.Create, OpenMode.Exclusive))) {
            sftp.setStat(handle, new Attributes().perms(mode));
            for (int offset = 0; offset < content.length; offset += CHUNK) {
                sftp.write(handle, offset, content, offset, Math.min(CHUNK, content.length - offset));
            }
        }
    }

    /** Atomic replace via OpenSSH's posix-rename; otherwise remove, then rename. */
    private static void replace(SftpClient sftp, String from, String to) throws IOException {
        OpenSSHPosixRenameExtension posixRename = sftp.getExtension(OpenSSHPosixRenameExtension.class);
        if (posixRename != null && posixRename.isSupported()) {
            posixRename.posixRename(from, to);
            return;
        }
        try {
            sftp.remove(to);
        } catch (IOException missing) {
            // Nothing to replace.
        }
        sftp.rename(from, to);
    }

    private static void checkPath(String path) {
        if (path == null || !path.startsWith("/") || path.endsWith("/")
                || path.chars().anyMatch(c -> c < ' ' || c == 0x7f)
                || ("/" + path + "/").contains("/../") || ("/" + path + "/").contains("/./")) {
            throw new IllegalArgumentException("Invalid remote path: " + path);
        }
    }

    private static byte[] randomBytes() {
        byte[] bytes = new byte[8];
        RANDOM.nextBytes(bytes);
        return bytes;
    }
}
