package co.tano.tanoops.github;

import co.tano.tanoops.model.AppConfig;
import co.tano.tanoops.model.Environment;
import java.util.List;

/**
 * The GitHub Actions workflow TanoOps offers to add (as a pull request: the team decides).
 *
 * <p>It builds the app's containers for every pull request and every push to the test and
 * staging branches, so a broken build shows on GitHub before it reaches a server.
 */
public final class CiWorkflow {

    public static final String PATH = ".github/workflows/tanoops-build.yml";
    public static final String BRANCH = "tanoops/add-build-check";
    public static final String TITLE = "Add a build check (TanoOps)";

    private CiWorkflow() {
    }

    public static String yaml(AppConfig app) {
        List<String> pushBranches = app.environments().stream()
                .filter(e -> !"prod".equals(e.name()))
                .map(Environment::branch)
                .distinct()
                .map(b -> "\"" + b + "\"")
                .toList();
        String push = pushBranches.isEmpty() ? "" : """
                  push:
                    branches: [ %s ]
                """.formatted(String.join(", ", pushBranches));
        return """
                # Added by TanoOps. Builds the containers of %s for every pull request and every
                # push to the test and staging branches. Change or remove it as the team prefers.
                name: Build
                on:
                  pull_request:
                %sjobs:
                  build:
                    runs-on: ubuntu-latest
                    steps:
                      - uses: actions/checkout@v4
                      - name: Prepare .env from .env.example
                        run: if [ -f .env.example ]; then cp .env.example .env; else touch .env; fi
                      - name: Build the containers
                        run: docker compose build
                """.formatted(app.name(), push);
    }

    /** The pull request's description. */
    public static String description(AppConfig app) {
        return "TanoOps suggests this check: GitHub builds the containers of " + app.name() + " for every pull "
                + "request, so a build that would fail on the server is seen first.\n\n"
                + "Nothing else changes. Merge it if the team wants it; close it if not.";
    }

    /** The branch pull requests go into: production's. */
    public static String baseBranch(AppConfig app) {
        return app.environment("prod").or(() -> app.environments().stream().findFirst())
                .map(Environment::branch).orElseThrow();
    }
}
