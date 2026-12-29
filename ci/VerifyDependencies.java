import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dependency verification: every jar Maven resolved must have the SHA-256 recorded in
 * ci/dependency-checksums.txt. A changed or unknown jar fails the build.
 *
 * <pre>
 * mvn dependency:list -DoutputAbsoluteArtifactFilename=true -DoutputFile=target/dependencies.txt
 * java ci/VerifyDependencies.java check target/dependencies.txt ci/dependency-checksums.txt
 * java ci/VerifyDependencies.java write target/dependencies.txt ci/dependency-checksums.txt
 * </pre>
 *
 * {@code write} is for after a deliberate dependency change: it records what is resolved
 * now, and for platform jars (JavaFX: mac, mac-aarch64, win, linux) also downloads the
 * other platforms' jars from Maven Central to record theirs. Review the diff before
 * committing it.
 */
public final class VerifyDependencies {

    /** {@code group:artifact:type[:classifier]:version:scope:path[ -- module …]}. */
    private static final Pattern LINE = Pattern.compile(
            "^\\s*([^:\\s]+):([^:\\s]+):([^:\\s]+):(?:([^:\\s]+):)?([^:\\s]+):(compile|runtime|test|provided|system)"
                    + ":(.+?)(?: -- module .*)?$");
    private static final List<String> PLATFORMS = List.of("linux", "mac", "mac-aarch64", "win");
    private static final String CENTRAL = "https://repo.maven.apache.org/maven2/";

    record Artifact(String group, String artifact, String type, String classifier, String version, Path file) {

        String key() {
            return group + ":" + artifact + ":" + type + (classifier == null ? "" : ":" + classifier) + ":" + version;
        }

        Artifact withClassifier(String other) {
            return new Artifact(group, artifact, type, other, version, null);
        }

        String centralPath() {
            return group.replace('.', '/') + "/" + artifact + "/" + version + "/" + artifact + "-" + version
                    + (classifier == null ? "" : "-" + classifier) + "." + type;
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 3 || !List.of("check", "write").contains(args[0])) {
            System.err.println("Usage: VerifyDependencies check|write <dependencies.txt> <checksums.txt>");
            System.exit(2);
        }
        List<Artifact> resolved = parse(Files.readAllLines(Path.of(args[1])));
        if (resolved.isEmpty()) {
            System.err.println("No dependencies found in " + args[1]);
            System.exit(2);
        }
        Path checksums = Path.of(args[2]);
        System.exit(args[0].equals("check") ? check(resolved, checksums) : write(resolved, checksums));
    }

    static List<Artifact> parse(List<String> lines) {
        List<Artifact> artifacts = new ArrayList<>();
        for (String line : lines) {
            Matcher m = LINE.matcher(line);
            if (m.matches()) {
                artifacts.add(new Artifact(m.group(1), m.group(2), m.group(3), m.group(4), m.group(5),
                        Path.of(m.group(7).strip())));
            }
        }
        return artifacts;
    }

    static Map<String, String> read(Path checksums) throws IOException {
        Map<String, String> known = new TreeMap<>();
        if (!Files.exists(checksums)) {
            return known;
        }
        for (String line : Files.readAllLines(checksums)) {
            String l = line.strip();
            if (l.isEmpty() || l.startsWith("#")) {
                continue;
            }
            String[] p = l.split("\\s+");
            if (p.length == 2) {
                known.put(p[0], p[1]);
            }
        }
        return known;
    }

    private static int check(List<Artifact> resolved, Path checksums) throws IOException {
        Map<String, String> known = read(checksums);
        int problems = 0;
        for (Artifact a : resolved) {
            String expected = known.get(a.key());
            String actual = sha256(Files.readAllBytes(a.file()));
            if (expected == null) {
                System.err.println("UNKNOWN  " + a.key() + " " + actual + "  (not in " + checksums + ")");
                problems++;
            } else if (!expected.equals(actual)) {
                System.err.println("CHANGED  " + a.key() + " expected " + expected + " but was " + actual);
                problems++;
            }
        }
        if (problems > 0) {
            System.err.println(problems + " dependencies failed verification. If a dependency was changed on "
                    + "purpose, run the write mode and review the diff.");
            return 1;
        }
        System.out.println("All " + resolved.size() + " dependencies match " + checksums);
        return 0;
    }

    private static int write(List<Artifact> resolved, Path checksums) throws Exception {
        Map<String, String> sums = new TreeMap<>();
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20))
                .followRedirects(HttpClient.Redirect.NORMAL).build();
        for (Artifact a : resolved) {
            sums.put(a.key(), sha256(Files.readAllBytes(a.file())));
            if (a.classifier() != null && PLATFORMS.contains(a.classifier())) {
                for (String platform : PLATFORMS) {
                    Artifact other = a.withClassifier(platform);
                    if (!sums.containsKey(other.key())) {
                        sums.put(other.key(), sha256(download(http, other)));
                    }
                }
            }
        }
        StringBuilder out = new StringBuilder("""
                # SHA-256 of every dependency jar (all scopes), checked in CI by ci/VerifyDependencies.java.
                # JavaFX jars are listed for every platform TanoOps is built on.
                # Regenerate after a deliberate dependency change and review the diff:
                #   mvn dependency:list -DoutputAbsoluteArtifactFilename=true -DoutputFile=target/dependencies.txt
                #   java ci/VerifyDependencies.java write target/dependencies.txt ci/dependency-checksums.txt
                """);
        sums.forEach((key, sum) -> out.append(key).append(' ').append(sum).append('\n'));
        Files.writeString(checksums, out.toString(), StandardCharsets.UTF_8);
        System.out.println("Wrote " + sums.size() + " checksums to " + checksums);
        return 0;
    }

    private static byte[] download(HttpClient http, Artifact a) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(CENTRAL + a.centralPath()))
                .timeout(Duration.ofMinutes(2)).build();
        HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream in = response.body()) {
            if (response.statusCode() != 200) {
                throw new IOException("Maven Central answered " + response.statusCode() + " for " + a.centralPath());
            }
            return in.readAllBytes();
        }
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
