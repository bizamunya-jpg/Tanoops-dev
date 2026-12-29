# TanoOps — Maintainer Notes

For whoever maintains TanoOps after version 1.0. It covers how the code is built and
organised, how the server scripts work, how to test and release, and the known issues.
What TanoOps does for its users is in [`FINAL_PROJECT.md`](../FINAL_PROJECT.md), the
[Developer Guide](DEVELOPER_GUIDE.md) and the [Lead Guide](LEAD_GUIDE.md).

---

## 1. Build, test, run

You need **JDK 21** (with `jpackage` for installers) and **Maven 3.9+**. Bash and Git
are needed for the script tests.

| Task | Command |
|---|---|
| Build and run every test | `mvn verify` |
| Run TanoOps from source | `mvn javafx:run` |
| …with the sign-in screen | Set `SIGN_IN_ENABLED = true` in `app/TanoOpsApp.java`, or start the JVM with `-Dtanoops.signin=true` (see §4) |
| Installer for this computer | `mvn -Pinstaller -Drevision=1.2.3 package`, then `src/main/packaging/build-installer.sh 1.2.3` |
| App image only (quick check) | `src/main/packaging/build-installer.sh 1.2.3 app-image` |
| Vulnerability scan | `NVD_API_KEY=… mvn -Psecurity verify` (fails on CVSS ≥ 7; suppressions in `ci/dependency-check-suppressions.xml`) |
| Check pinned dependency checksums | see §6 |

The version comes from `<revision>` in `pom.xml` (`1.0.0-SNAPSHOT`). Releases set it from
the tag with `-Drevision=…`. The jar's manifest carries it as `Implementation-Version`.

The suite runs **without a server or GitHub**:

- **`TestSshServer`** is an in-process MINA SSH/SFTP server. Use `onCommand` for fake
  commands, `onScript` for bundled scripts (it sees the script name and arguments), and
  an SFTP root folder that stands in for `/`.
- **`FakeGitHub`** is a local HTTP server with queued answers (`on(path, status, body)`).
  `requestsTo(path)` shows what was sent.
- **Script tests** run the real Bash scripts against temporary folders, using environment
  overrides (`TANOOPS_ETC`, `TANOOPS_APPS`, `TANOOPS_LOG`, `TANOOPS_ROOT_HOME`, …) and
  fake `docker`/`systemctl` programs on `PATH`.
- **`BashSyntax`** runs `bash -n` on every generated command.
- **`Posix`** skips tests that need Unix file modes, so the suite passes on Windows CI.

---

## 2. How the code is organised

```
co.tano.tanoops
├─ app/      Main (launcher), TanoOpsApp, Navigator (screens), AppContext (creates services once)
├─ ui/       one package per screen: XxxView.fxml + XxxController; dialogs; ui/common
├─ service/  the work behind screens; blocking methods run on BackgroundExecutor
├─ deploy/   pure builders: what to run on a server, as Step objects; parsers of script output
├─ ssh/      SshService, SshPool, StepRunner, SftpUploader, HostKeyStore, KeyService
├─ github/   device-flow sign-in, minimal REST client, CI workflow text
├─ security/ OS keychain, master password (Argon2)
├─ model/    validated records: AppConfig, Environment, Ports, ServerInfo, HealthReport, DeployRecord
├─ store/    LocalRegistry (~/.tanoops/apps.json)
└─ util/     Shell quoting, bundled resources
```

**Rules that keep it maintainable.** Keep to them when you change things.

1. **Controllers never touch SSH.** A controller calls a service through
   `context.executor().run(work, onDone, onError)`. The callbacks run on the JavaFX
   thread. No network work runs on the JavaFX thread.
2. **`deploy/` decides *what* to run, `ssh/` decides *how*.** A step is one of:
   - `Step.Command`: one short command line;
   - `Step.Script`: a bundled script from `resources/scripts/`, sent as
     `bash -s -- <args>` on stdin, with each argument shell-quoted;
   - `Step.Upload`: a file sent over SFTP with a given mode.

   `StepRunner` runs a step as root, or with `sudo` for other users. Because `deploy/`
   is pure, most logic is unit-tested without a server.
3. **Server logic lives in Bash scripts**, not long Java strings. Scripts must also run
   on **bash 3.2**, which macOS uses for the local tests: no associative arrays, no
   `mapfile`, no `${var,,}`.
4. **Values are validated, then quoted.** `model/` records refuse anything unsafe
   (branch names, domains, ports, app names, hosts). `Shell.quote` is used for every
   argument anyway.
5. **Secrets never enter a command line or a log.** `.env` files travel only by SFTP
   (`Step.Upload`, mode 600) and are read back by SFTP (`SftpUploader.read`).
   `LineOutputStream` masks `…KEY=`, `…TOKEN=`, `…PASSWORD=` and `…SECRET=` in all output.
   Nothing secret is written under `~/.tanoops`.
6. **Production is guarded twice.** The UI asks for the app name to be typed. The
   service checks it again where it matters (`Rollback.confirmed`,
   `AppService.addTeamKey`).
7. **Only leads release to production.** `GitHubApi.protectBranch` sets one required
   approval and push restrictions to one team (`AppService.LEADS_TEAM`, usually
   `leads`), with `enforce_admins` on so admins outside the team cannot bypass them.
   The watcher deploys whatever reaches the branch, so GitHub is the enforcement point.
8. **Changed server keys are never accepted automatically.** `HostKeyStore.trust`
   refuses to overwrite a fingerprint. Only `forget` (Settings → Known servers) clears
   one.

### Screens

| Screen | Controller | Services |
|---|---|---|
| Sign in (off in 1.0) | `ui/signin` | `SignInService`, `MasterPassword` |
| Dashboard, Add existing app | `ui/dashboard` | `AppService`, `HealthService` |
| App detail, Team access, dialogs | `ui/appdetail` | `AppService`, `DeployService`, `HealthService` |
| New app wizard (10 pages, `Page` enum) | `ui/wizard` | `ServerService`, `DeployService`, `AppService` |
| Logs | `ui/logs` | `LogService` (own SSH connection per stream) |
| Diagnosis | `ui/diagnosis` | `DiagnosisService` (DNS → network → SSH → host key → `diagnose.sh`) |
| Settings | `ui/settings` | `ServerService.publicKey`, `HostKeyStore`, `MasterPassword`, `AppService` |

`Navigator.show(Screen, target)` loads the FXML. A controller with an
`(AppContext, Navigator)` constructor gets both. A controller that shows one thing
implements `Navigator.Opens<T>` and receives it after `initialize`.

### Files on the user's computer

| File | Written by | Holds |
|---|---|---|
| `~/.tanoops/apps.json` | `LocalRegistry` (atomic write, mode 600) | Each app's configuration and server (host, port, fingerprint). Never values. |
| `~/.tanoops/known_hosts` | `HostKeyStore` | `host:port SHA256:…` per confirmed server |
| `~/.tanoops/master-password` | `MasterPassword` | Argon2id hash and parameters |
| Keychain | `Keychain`, `KeyService` | The user's ed25519 private key; the GitHub token |

---

## 3. On each server

```
/opt/tanoops/deploy.sh, tanoops-watcher.sh   root-owned, installed by DeployPlan.installTools
/etc/tanoops/app.conf                        APP_NAME, REPO, HEALTH_PATH
/etc/tanoops/<env>.conf                      BRANCH, FRONTEND_DOMAIN, BACKEND_DOMAIN, FRONTEND_PORT, BACKEND_PORT
/apps/<app>/<env>/                           checkout; .env (600, deploy)
/apps/<app>/.tanoops/                        <env>.skip, <env>.paused, deploy.lock (deploy.sh state)
/etc/nginx/sites-available/<app>-<env>.conf  one site per environment
/etc/letsencrypt/live/<app>-<env>/           certificates
/var/log/tanoops/deploy.log                  "<UTC> <env> <text>"; one RESULT line per deploy
systemd: tanoops-watcher.service             user deploy, Nice=10, CPUWeight=20, IOSchedulingClass=idle
```

Compose projects are called `<app>-<env>`. Ports bind to `127.0.0.1`, and nginx forwards
the domains to them. **One app per server.** The configuration files assume it, and so
does Add existing app.

### Scripts (`src/main/resources/scripts/`)

| Script | Run by | Does |
|---|---|---|
| `check-server.sh` | Wizard, Check page | Read-only check; prints one line per item, parsed by `ServerCheck` |
| `prepare-server.sh '<key>'` | Wizard, Prepare page | Repeats the blocking checks; installs everything; adds the key for root and deploy. Exit 2 = not suitable, nothing changed |
| `disable-password-login.sh` | After the key works | Turns off SSH password login |
| `deploy-key.sh` | Wizard, Deploy page | Creates (once) the server's read-only GitHub key and prints it |
| `setup-env.sh <env>` | First deploy | Clones the branch into `/apps/<app>/<env>` |
| `ports-free.sh <site> <ports…>` | First deploy, settings change | Fails if a port is used by anything else |
| `nginx-site.sh` | First deploy, settings change | Installs a site; reloads only if `nginx -t` passes, otherwise restores the old one |
| `deploy.sh <env> [--force\|--to <commit>\|--restart\|--check]` | The watcher and TanoOps | See below |
| `tanoops-watcher.sh [--once]` | systemd | Each minute, with up to 15 s of jitter: one `git ls-remote` for all branches, then `deploy.sh` for each moved branch, one at a time |
| `status.sh` | Dashboard, app detail | `STAT`/`ENV`/`HEALTH`/`CONTAINER`/`DEPLOY`/`ITEM` lines, parsed by `StatusCheck` |
| `diagnose.sh <env\|all>` | Diagnosis | `FIND`/`DETAIL` lines, parsed by `Diagnosis` |
| `team-keys.sh list\|add\|remove` | Team access | Keys for root and deploy. Exit 2 = bad key, 3 = would remove the last root key |

**`deploy.sh`** is the only place that deploys. It:

1. takes a lock;
2. stops (exit 3, `RESULT paused`) if tracked files were edited on the server;
3. fetches and picks the branch tip, or the `--to` commit, which must be on the branch;
4. skips (exit 4) a tip recorded in `<env>.skip` unless `--force`;
5. builds at low priority, then starts;
6. health-checks for `TANOOPS_HEALTH_SECONDS` (60) seconds, where only 2xx counts;
7. on failure, returns to the previous commit and records the bad one in `<env>.skip`;
8. ends with one `RESULT <deployed|failed|paused|rollback|restarted> <commit> <message>`
   line, both printed and logged.

The exit codes are mirrored in `DeployPlan.EXIT_*`, and the results in
`DeployRecord.Result`.

**Changing a script:** keep its usage comment and exit codes in step with the Java
constants. Add it to `ServerScriptsTest.isValidBash`, and test it locally with bash 3.2
(`/bin/bash` on a Mac). Scripts are stored with LF line endings (`.gitattributes`).

---

## 4. GitHub sign-in (off in 1.0)

`TanoOpsApp.SIGN_IN_ENABLED = false`, because Tano has no OAuth app yet. Without
sign-in:

- the wizard asks the lead to add the server's deploy key by hand
  (`DeployKeyNeededException`);
- `.env.example` is pasted instead of read;
- Protect production and Add build check fail with "Not signed in to GitHub";
- key comments are `tanoops-user`, not `tanoops-<login>`.

**To turn sign-in on:**

1. Create an OAuth app in Tano's GitHub organisation and tick **Enable Device Flow**.
   The client ID is public.
2. Put the client ID in `src/main/resources/tanoops.properties` (`github.clientId=`), or
   pass `-Dtanoops.github.clientId=…` or set `TANOOPS_GITHUB_CLIENT_ID`.
3. Set `SIGN_IN_ENABLED = true`, or pass `-Dtanoops.signin=true`.

The app requests the scopes `repo read:org`. The token and key stay in the keychain;
sign-out deletes only the token. Once sign-in is on, the master password is asked too
(see known issue 2).

---

## 5. CI and releases

- **`.github/workflows/build.yml`**: on every push and pull request, and weekly. It
  verifies dependency checksums, then runs `mvn -B --strict-checksums verify` on Ubuntu,
  macOS 15 and Windows 2022. A supply-chain job runs:
  - gitleaks (its download is checksum-checked);
  - OWASP Dependency-Check, only if the `NVD_API_KEY` repository secret is set;
  - the CycloneDX SBOM.
- **`.github/workflows/release.yml`**: on a tag `vX.Y.Z`. It builds
  `TanoOps-X.Y.Z-windows-x64.msi` (WiX), `-macos-x64.dmg` (on `macos-15-intel`) and
  `-macos-arm64.dmg`. It then publishes a GitHub Release with `SHA256SUMS.txt`, the
  SBOM, and notes from `ci/release-notes.md` (`{{VERSION}}` is replaced).

**To release:** make sure `main` is green, then `git tag v1.0.1 && git push origin
v1.0.1`. Check that the release has three installers, `SHA256SUMS.txt` and the SBOM.
Install one on a Mac and on Windows before telling the team.

---

## 6. Dependencies

Every jar Maven resolves must match the SHA-256 in `ci/dependency-checksums.txt`. To
check:

```
mvn dependency:list -DoutputAbsoluteArtifactFilename=true -DoutputFile=target/dependencies.txt
java ci/VerifyDependencies.java check target/dependencies.txt ci/dependency-checksums.txt
```

**To upgrade a library:**

1. Change `pom.xml`.
2. Run the same `dependency:list`, then `java ci/VerifyDependencies.java write …` to
   record the new checksums.
3. Check the new checksums against Maven Central (`.sha256`/`.sha1` files, or the
   project's signed release) before committing.

JavaFX jars are platform-specific. The file lists them for Linux, macOS (Intel and
Apple silicon) and Windows, so update all four, for example by running `write` on each
platform or in CI.

---

## 7. Known issues

| # | Issue | Effect | Suggested fix |
|---|---|---|---|
| 1 | GitHub sign-in is off (no OAuth app) | Deploy key and branch protection by hand; `.env.example` pasted | §4 |
| 2 | The master password is only asked on the sign-in screen | Setting one in Settings does not lock TanoOps while sign-in is off | Ask for it at start-up whenever it is set, not only before sign-in |
| 3 | No way to run a fix command from TanoOps | Diagnosis fixes such as `systemctl restart tanoops-watcher` or `git checkout -- .` must be typed in GoDaddy's console, because the key is only in the keychain | Add "Run this fix" actions for the common cases (restart watcher, undo hand edits, prune images) |
| 4 | No `.env` backups | A lost server loses its values; leads keep them in the password manager | Encrypted backups (age/SOPS) to a private repository, as planned |
| 5 | Roles are not enforced on servers | Any key on a server can change production | `server-access` repository and per-role accounts, as planned |
| 6 | One app per server | `/etc/tanoops/app.conf` is per server | Per-app configuration folders if Tano ever shares servers |
| 7 | Installers are unsigned | First-launch warnings on Windows and macOS | Buy code-signing certificates; sign and notarise in `release.yml` |
| 8 | `macos-15-intel` is a temporary GitHub runner | Intel `.dmg` builds stop when GitHub removes it | Build a universal app, or drop Intel Macs when Tano has none |
| 9 | Maven plugins are not checksum-pinned, only dependencies | A changed plugin would not be caught by `VerifyDependencies` | Extend the check to the plugin classpath, or use Maven's checksum policy with a local mirror |
| 10 | The checksums were first recorded from a local `~/.m2` (trust on first use) | Only as good as that first download | Cross-check them once against Maven Central |
| 11 | Dependency-Check needs the `NVD_API_KEY` secret | Without it, CI only warns | Request a free NVD key and add the secret |
| 12 | `store/Settings.java` is an empty placeholder | None | Delete it, or use it for window size and position |
| 13 | `.gitignore` lists `README.md`, and the README still says "Stage M0" and links to files that do not exist (`HOW_TO_RUN.md`, `CLAUDE.md`, `docs/MVP_PLAN.md`, …) | The repository has no committed README | Remove the line from `.gitignore`; update the README's status and links |
| 14 | Team access lists only root's keys | A key added to deploy by hand would not show | Also list deploy's `authorized_keys` and mark keys that differ |

---

## 8. Where to start when something is wrong

- **A deploy behaves strangely:** read `deploy.sh` and the server's `deploy.log`.
  `DeployScriptTest` shows every case it handles: push, rollback, skip, pause, restart.
- **The dashboard shows something wrong:** run `status.sh` on the server (from GoDaddy's
  console) and compare its lines with `StatusCheck`. `StatusScriptsTest` has examples.
- **An SSH problem:** `SshIntegrationTest`, `HostKeyTest` and `StepRunnerTest` cover
  login, host keys, timeouts and large output.
- **A UI problem:** controllers are thin; the cause is usually in the service they call,
  which has its own test.
