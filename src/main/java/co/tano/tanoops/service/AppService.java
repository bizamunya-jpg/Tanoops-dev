package co.tano.tanoops.service;

import co.tano.tanoops.github.GitHubApi;
import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.ServerInfo;
import co.tano.tanoops.store.LocalRegistry;
import java.io.IOException;
import java.time.Clock;
import java.util.List;
import java.util.Optional;

/**
 * The list of apps; edit environment values; change branch/domains/ports; rollback.
 *
 * <p>So far: the apps on this laptop and the repository's {@code .env.example}. Methods
 * block; run them on the {@link BackgroundExecutor}.
 */
public final class AppService {

    public static final String ENV_EXAMPLE = ".env.example";

    /** The GitHub API with the saved sign-in, if there is one. */
    @FunctionalInterface
    public interface GitHubAccess {
        Optional<GitHubApi> api() throws IOException;
    }

    private final LocalRegistry registry;
    private final GitHubAccess github;
    private final Clock clock;

    public AppService(LocalRegistry registry, GitHubAccess github) {
        this(registry, github, Clock.systemUTC());
    }

    AppService(LocalRegistry registry, GitHubAccess github, Clock clock) {
        this.registry = registry;
        this.github = github;
        this.clock = clock;
    }

    public List<LocalRegistry.Entry> apps() throws IOException {
        return registry.list();
    }

    /** The app called {@code name} on this computer, if there is one. */
    public Optional<LocalRegistry.Entry> app(String name) throws IOException {
        return registry.find(name);
    }

    /** Remembers a set-up app (configuration and server only, never values). */
    public LocalRegistry.Entry save(AppConfig app, ServerInfo server) throws IOException {
        LocalRegistry.Entry entry = new LocalRegistry.Entry(app, server, clock.instant().toString());
        registry.put(entry);
        return entry;
    }

    /** Whether TanoOps can read from GitHub (signed in). */
    public boolean canReadGitHub() throws IOException {
        return github.api().isPresent();
    }

    /**
     * The repository's {@code .env.example}.
     *
     * @return empty if the repository has none
     * @throws DeployService.NotSignedInException without a GitHub sign-in
     */
    public Optional<String> envExample(String repo) throws IOException, InterruptedException {
        GitHubApi api = github.api().orElseThrow(DeployService.NotSignedInException::new);
        return api.fileText(repo, ENV_EXAMPLE);
    }
}
