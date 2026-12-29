package co.tano.tanoops.ui.appdetail;

import co.tano.tanoops.app.AppContext;
import co.tano.tanoops.app.Navigator;
import co.tano.tanoops.deploy.Rollback;
import co.tano.tanoops.github.GitHubApi;
import co.tano.tanoops.model.DeployRecord;
import co.tano.tanoops.model.Environment;
import co.tano.tanoops.service.AppService;
import co.tano.tanoops.service.DeployService;
import co.tano.tanoops.service.HealthService;
import co.tano.tanoops.store.LocalRegistry;
import co.tano.tanoops.ui.common.ConfirmDialog;
import co.tano.tanoops.ui.common.Errors;
import co.tano.tanoops.ui.common.Format;
import co.tano.tanoops.ui.common.LogArea;
import co.tano.tanoops.ui.diagnosis.DiagnosisController;
import co.tano.tanoops.ui.logs.LogsController;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import javafx.fxml.FXML;
import javafx.scene.control.Button;
import javafx.scene.control.ChoiceDialog;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.TextInputDialog;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/**
 * One app: three environment panels with status, recent deploys and actions, and the
 * operations: edit values, roll back, deploy again, change settings, HTTPS, protect
 * production, add a build check, team access.
 *
 * <p>Opened with the app's name. One operation runs at a time; its output shows below
 * the panels. Production changes ask for the app name to be typed. Work goes through
 * services, never SSH from here.
 */
public class AppDetailController implements Navigator.Opens<String> {

    private final AppContext context;
    private final Navigator navigator;
    private final List<EnvironmentPanel> panels = new ArrayList<>();
    private final LogArea workLog = new LogArea();
    private LocalRegistry.Entry entry;
    private boolean busy;

    @FXML private Label title;
    @FXML private Label subtitle;
    @FXML private Label server;
    @FXML private Label message;
    @FXML private Button refreshButton;
    @FXML private Button protectButton;
    @FXML private Button ciButton;
    @FXML private Button teamButton;
    @FXML private HBox environments;
    @FXML private VBox work;
    @FXML private Label workTitle;
    @FXML private Label workStatus;
    @FXML private Hyperlink workLink;
    @FXML private VBox workLogBox;

    public AppDetailController(AppContext context, Navigator navigator) {
        this.context = context;
        this.navigator = navigator;
    }

    @FXML
    private void initialize() {
        title.setText("App");
        refreshButton.setDisable(true);
        protectButton.setDisable(true);
        ciButton.setDisable(true);
        showWork(false);
        workLink.setVisible(false);
        workLogBox.getChildren().add(workLog.view());
    }

    @Override
    public void open(String appName) {
        title.setText(appName);
        message.setText("Loading…");
        context.executor().run(() -> context.apps().app(appName)
                .orElseThrow(() -> new IOException(appName + " is not on this computer any more.")),
                this::show, error -> message.setText(Errors.describe(error)));
    }

    private void show(LocalRegistry.Entry e) {
        entry = e;
        subtitle.setText(e.app().repo() + " · health path " + e.app().healthPath());
        server.setText("Server " + e.server().host());
        protectButton.setDisable(e.app().environment("prod").isEmpty());
        ciButton.setDisable(false);
        panels.clear();
        environments.getChildren().clear();
        for (Environment env : e.app().environments()) {
            EnvironmentPanel panel = new EnvironmentPanel(env, new EnvironmentPanel.Actions(
                    () -> navigator.show(Navigator.Screen.LOGS, new LogsController.Target(e.app().name(), env.name())),
                    () -> navigator.show(Navigator.Screen.DIAGNOSIS,
                            new DiagnosisController.Target(e.app().name(), env.name())),
                    () -> editValues(env), () -> rollback(env), () -> redeploy(env), () -> changeSettings(env),
                    () -> https(env)));
            panel.setBusy(busy);
            panels.add(panel);
            environments.getChildren().add(panel.view());
        }
        context.health().latest(e.app().name()).ifPresent(this::showStatus);
        refresh();
    }

    @FXML
    private void refresh() {
        if (entry == null) {
            return;
        }
        LocalRegistry.Entry e = entry;
        refreshButton.setDisable(true);
        message.setText("Checking the server…");
        context.executor().run(() -> context.health().check(e), checked -> {
            refreshButton.setDisable(false);
            showStatus(checked);
            message.setText(checked.online() ? "Checked " + Format.time(Instant.now()) : "");
        }, error -> {
            refreshButton.setDisable(false);
            message.setText(Errors.describe(error));
        });
        context.executor().run(() -> context.health().recentDeploys(e), this::showDeploys, error -> {
            for (EnvironmentPanel p : panels) {
                p.deploysFailed("Could not read the deploys: " + Errors.describe(error));
            }
        });
    }

    private void showStatus(HealthService.Checked checked) {
        if (checked.online()) {
            var r = checked.report();
            server.setText("Server " + entry.server().host() + " · " + Format.machine(r.machine())
                    + (r.machine().uptimeSeconds() >= 0 ? " · up " + Format.uptime(r.machine().uptimeSeconds()) : ""));
            server.getStyleClass().remove("error");
            for (EnvironmentPanel p : panels) {
                p.update(r.environment(p.environment().name()));
            }
        } else {
            server.setText("Server " + entry.server().host() + " cannot be reached: "
                    + Errors.describe(checked.error()));
            if (!server.getStyleClass().contains("error")) {
                server.getStyleClass().add("error");
            }
            for (EnvironmentPanel p : panels) {
                p.update(null);
            }
        }
    }

    private void showDeploys(Map<String, List<DeployRecord>> byEnv) {
        Instant now = Instant.now();
        for (EnvironmentPanel p : panels) {
            p.deploys(byEnv.getOrDefault(p.environment().name(), List.of()), now);
        }
    }

    // ---- Operations ------------------------------------------------------------------

    private void editValues(Environment env) {
        if (busy) {
            return;
        }
        LocalRegistry.Entry e = entry;
        setBusy(true);
        message.setText("Reading the " + Format.envName(env.name()) + " values from the server…");
        context.executor().run(() -> context.apps().values(e, env.name()), values -> {
            setBusy(false);
            message.setText("");
            ValuesDialog.show(window(), e.app().name(), env.name(), values).ifPresent(changed -> {
                if (changed.equals(values.values())) {
                    message.setText("No value was changed.");
                    return;
                }
                if (!confirmProduction(env, "Change production values", "Production restarts with the new "
                        + "values.", "Save and restart")) {
                    return;
                }
                operation("New values for " + Format.envName(env.name()),
                        () -> context.apps().saveValues(e, env.name(), changed, workLog::post),
                        r -> done(Format.envName(env.name()) + " restarted with the new values and is healthy."),
                        error -> {
                            failed(error);
                            if (error instanceof DeployService.DeployFailedException && ConfirmDialog.confirm(window(),
                                    "Put the earlier values back?", Format.envName(env.name()) + " is not healthy "
                                    + "with the new values. Put the earlier values back and restart?", "Put back")) {
                                operation("Earlier values for " + Format.envName(env.name()),
                                        () -> context.apps().saveValues(e, env.name(), values.values(),
                                                workLog::post),
                                        r -> done("The earlier values are back and " + Format.envName(env.name())
                                                + " is healthy."), this::failed);
                            }
                        });
            });
        }, error -> {
            setBusy(false);
            message.setText("Could not read the values: " + Errors.describe(error));
        });
    }

    private void rollback(Environment env) {
        if (busy) {
            return;
        }
        LocalRegistry.Entry e = entry;
        setBusy(true);
        message.setText("Reading the " + Format.envName(env.name()) + " deploys…");
        context.executor().run(() -> context.apps().rollbackChoices(e, env.name()), choices -> {
            setBusy(false);
            message.setText("");
            if (choices.isEmpty()) {
                ConfirmDialog.error(window(), "Nothing to roll back to", Format.envName(env.name())
                        + " has no earlier healthy version yet.");
                return;
            }
            RollbackDialog.show(window(), e.app().name(), env.name(), choices).ifPresent(choice -> {
                String what = "Return " + Format.envName(env.name()) + " to " + choice.shortCommit() + " ("
                        + Format.time(choice.time()) + ")?";
                boolean ok = Rollback.needsTypedConfirmation(env)
                        ? ConfirmDialog.confirmTyped(window(), "Roll back production", what, "Roll back",
                                e.app().name())
                        : ConfirmDialog.confirm(window(), "Roll back", what, "Roll back");
                if (ok) {
                    operation("Roll back " + Format.envName(env.name()) + " to " + choice.shortCommit(),
                            () -> context.apps().rollback(e, env.name(), choice.commit(), e.app().name(),
                                    workLog::post),
                            r -> done(Format.envName(env.name()) + " is back on " + r.shortCommit()
                                    + " and healthy. The next push deploys as usual."), this::failed);
                }
            });
        }, error -> {
            setBusy(false);
            message.setText("Could not read the deploys: " + Errors.describe(error));
        });
    }

    private void redeploy(Environment env) {
        if (busy || !confirmProduction(env, "Deploy production again", "Deploy the latest commit of " + env.branch()
                + " to production again, even if it failed before?", "Deploy")
                || (!"prod".equals(env.name()) && !ConfirmDialog.confirm(window(), "Deploy again",
                        "Deploy the latest commit of " + env.branch() + " to " + env.name()
                                + " again, even if it failed before?", "Deploy"))) {
            return;
        }
        LocalRegistry.Entry e = entry;
        operation("Deploy " + Format.envName(env.name()) + " again",
                () -> context.apps().redeploy(e, env.name(), workLog::post),
                r -> done(Format.envName(env.name()) + " runs " + r.shortCommit() + " and is healthy."),
                this::failed);
    }

    private void changeSettings(Environment env) {
        if (busy) {
            return;
        }
        LocalRegistry.Entry e = entry;
        SettingsDialog.show(window(), e.app(), env).ifPresent(changed -> {
            if (!confirmProduction(env, "Change production settings", "Production restarts with the new "
                    + "settings.", "Apply")) {
                return;
            }
            operation("New settings for " + Format.envName(env.name()),
                    () -> context.apps().changeSettings(e, changed, workLog::post), result -> {
                        show(result.entry());
                        done(Format.envName(env.name()) + " runs with the new settings and is healthy."
                                + (result.httpsProblem() == null ? "" : " HTTPS could not be set up again: "
                                        + result.httpsProblem()));
                    }, error -> {
                        failed(error);
                        // The configuration may be saved even if the deploy failed: show what is stored.
                        context.executor().run(() -> context.apps().app(e.app().name()), found -> found
                                .ifPresent(this::show), ignored -> { });
                    });
        });
    }

    private void https(Environment env) {
        if (busy) {
            return;
        }
        TextInputDialog ask = new TextInputDialog();
        ask.initOwner(window());
        ask.setTitle("Set up HTTPS");
        ask.setHeaderText("HTTPS for " + env.frontendDomain() + " and " + env.backendDomain());
        ask.setContentText("Email for expiry notices (optional):");
        ask.showAndWait().ifPresent(email -> {
            LocalRegistry.Entry e = entry;
            operation("HTTPS for " + Format.envName(env.name()),
                    () -> {
                        context.apps().enableHttps(e, env.name(), email.isBlank() ? null : email.strip(),
                                workLog::post);
                        return true;
                    }, r -> done("HTTPS is on for " + env.frontendDomain() + " and " + env.backendDomain()
                            + "; certbot renews the certificates by itself."), this::failed);
        });
    }

    /** What Protect production needs to decide: the branch's protection and the organisation's teams. */
    private record ProtectionState(Optional<GitHubApi.Protection> protection, List<GitHubApi.Team> teams) {
    }

    /**
     * Only a team of leads may push or merge to production's branch, and every change
     * needs an approved pull request. GitHub enforces it; the watcher deploys only what
     * reaches the branch.
     */
    @FXML
    private void protectProduction() {
        if (busy || entry == null) {
            return;
        }
        LocalRegistry.Entry e = entry;
        String branch = e.app().environment("prod").map(Environment::branch).orElse("");
        setBusy(true);
        message.setText("Reading the protection of " + branch + " on GitHub…");
        context.executor().run(() -> new ProtectionState(context.apps().productionProtection(e),
                context.apps().teams(e)), state -> {
            setBusy(false);
            message.setText("");
            Optional<GitHubApi.Protection> now = state.protection();
            if (now.isPresent() && now.get().requiredReviews() > 0 && now.get().restricted()
                    && now.get().pushUsers().isEmpty() && now.get().pushTeams().size() == 1) {
                ConfirmDialog.error(window(), "Production is protected", "Only the team "
                        + now.get().pushTeams().getFirst() + " can push or merge to " + branch + ", and every change "
                        + "needs " + now.get().requiredReviews() + " approving review(s).");
                return;
            }
            if (state.teams().isEmpty()) {
                ConfirmDialog.error(window(), "No team of leads", "On GitHub, create a team called "
                        + AppService.LEADS_TEAM + " in the organisation, add the leads to it and give it write "
                        + "access to " + e.app().repo() + ". Then try again.");
                return;
            }
            chooseLeadsTeam(state.teams()).ifPresent(team -> {
                if (ConfirmDialog.confirm(window(), "Protect production", "From now on, only members of the team "
                        + team.name() + " can push or merge to " + branch + " (production), and every change "
                        + "needs a pull request that someone has approved. GitHub refuses direct pushes from "
                        + "everyone else, admins included.", "Protect " + branch)) {
                    operation("Protect " + branch, () -> {
                        context.apps().protectProduction(e, team.slug());
                        return true;
                    }, r -> done("Only " + team.name() + " can now release to " + branch + ", through an approved "
                            + "pull request."), this::failed);
                }
            });
        }, error -> {
            setBusy(false);
            message.setText("Could not read the protection: " + Errors.describe(error));
        });
    }

    /** Which team holds the leads; the one called "leads" is offered first. */
    private Optional<GitHubApi.Team> chooseLeadsTeam(List<GitHubApi.Team> teams) {
        Map<String, GitHubApi.Team> byLabel = new LinkedHashMap<>();
        for (GitHubApi.Team t : teams) {
            byLabel.put(t.name().equals(t.slug()) ? t.slug() : t.name() + " (" + t.slug() + ")", t);
        }
        String preferred = byLabel.entrySet().stream()
                .filter(en -> en.getValue().slug().equals(AppService.LEADS_TEAM))
                .map(Map.Entry::getKey).findFirst()
                .orElse(byLabel.keySet().iterator().next());
        ChoiceDialog<String> ask = new ChoiceDialog<>(preferred, byLabel.keySet());
        ask.initOwner(window());
        ask.setTitle("Protect production");
        ask.setHeaderText("Which team are the leads?");
        ask.setContentText("Only this team may release to production:");
        return ask.showAndWait().map(byLabel::get);
    }

    @FXML
    private void addCi() {
        if (busy || entry == null || !ConfirmDialog.confirm(window(), "Add a build check", "TanoOps opens a pull "
                + "request that adds a GitHub Actions workflow building the containers for every pull request. "
                + "Nothing changes until the team merges it.", "Open the pull request")) {
            return;
        }
        LocalRegistry.Entry e = entry;
        operation("Add a build check", () -> context.apps().addCi(e), url -> {
            done("The pull request is open. Merge it on GitHub if the team wants the check.");
            workLink.setText(url);
            workLink.setOnAction(ev -> context.hostServices().showDocument(url));
            workLink.setVisible(true);
        }, this::failed);
    }

    @FXML
    private void teamAccess() {
        if (!busy && entry != null) {
            TeamDialog.show(window(), context, entry);
        }
    }

    /** Runs {@code work} in the background with its output in the work area; one at a time. */
    private <T> void operation(String what, Callable<T> work, Consumer<T> onDone, Consumer<Throwable> onError) {
        setBusy(true);
        workLog.clear();
        workLink.setVisible(false);
        workTitle.setText(what);
        workStatus.setText("Working…");
        workStatus.getStyleClass().removeAll("error", "check-ok");
        showWork(true);
        context.executor().run(work, result -> {
            setBusy(false);
            onDone.accept(result);
            refresh();
        }, error -> {
            setBusy(false);
            onError.accept(error);
            refresh();
        });
    }

    private void done(String text) {
        workStatus.setText(text);
        workStatus.getStyleClass().removeAll("error", "check-ok");
        workStatus.getStyleClass().add("check-ok");
    }

    private void failed(Throwable error) {
        workStatus.setText(Errors.describe(error));
        workStatus.getStyleClass().removeAll("error", "check-ok");
        workStatus.getStyleClass().add("error");
    }

    /** For production: type the app name. Other environments need no extra confirmation here. */
    private boolean confirmProduction(Environment env, String title, String message, String action) {
        return !"prod".equals(env.name())
                || ConfirmDialog.confirmTyped(window(), title, message, action, entry.app().name());
    }

    private void setBusy(boolean value) {
        busy = value;
        for (EnvironmentPanel p : panels) {
            p.setBusy(value);
        }
        protectButton.setDisable(value || entry == null || entry.app().environment("prod").isEmpty());
        ciButton.setDisable(value || entry == null);
        teamButton.setDisable(value || entry == null);
    }

    @FXML
    private void hideWork() {
        showWork(false);
    }

    private void showWork(boolean visible) {
        work.setVisible(visible);
        work.setManaged(visible);
    }

    private Window window() {
        return title.getScene().getWindow();
    }

    @FXML
    private void diagnose() {
        if (entry != null) {
            navigator.show(Navigator.Screen.DIAGNOSIS, new DiagnosisController.Target(entry.app().name(), null));
        }
    }

    @FXML
    private void back() {
        navigator.show(Navigator.Screen.DASHBOARD);
    }
}
