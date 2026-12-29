# TanoOps — Final Project Specification (Version 1.0)

**Organisation:** Tano Digital Solutions
**Type:** Internal deployment and server management tool
**Status of this document:** target design for version 1.0 (the MVP). The build order
is in `docs/MVP_PLAN.md`; coding rules are in `CLAUDE.md`.

---

## 1. Summary

TanoOps gives Tano's developers a Vercel-style experience on Tano's own servers:
**push code to a branch, and that environment updates itself** — built, started,
health-checked and rolled back automatically if it breaks.

A desktop application sets up each app's server and first deployment through a
guided wizard, and shows the live state of every app. After setup, a small watcher on
each server redeploys whenever an environment's branch changes. There is no central
TanoOps server to host, back up or secure.

---

## 2. Problem

Today every deployment at Tano is manual: SSH into the server, pull the code, write
Docker Compose and nginx configuration, set up SSL and `.env` files, then test by hand.
This is slow, depends on whoever knows each server, leaves no record of who changed
what, gives no single view of server health, and makes recovering from a bad release
slow and stressful.

---

## 3. Objectives

| # | Objective | Measured by |
|---|---|---|
| 1 | No manual server commands for any deployment, including the first | Manual commands per deploy (target: 0) |
| 2 | A push deploys to test or staging within about a minute | Time from push to live |
| 3 | Production changes only through a lead-approved pull request | Branch protection on every app |
| 4 | A new app on a new server in one guided session | Setup time, before vs after |
| 5 | One view of every app and server a person can access | Dashboard coverage |
| 6 | Broken releases detected and rolled back automatically | Recovery time; change failure rate |
| 7 | Secrets never stored in repos, logs or laptops | Secret scans, review of logs |

---

## 4. Scope

### In version 1.0

- Sign in with GitHub; personal SSH key in the OS keychain
- Server identity verification (fingerprint)
- Read-only server check, then automated server preparation
- "New app on a new server" wizard, and "Add existing app"
- Three environments per app: test, staging, production — each with its own branch,
  domains, ports, `.env` and nginx site
- nginx reverse proxy and certbot HTTPS
- Automatic deploys by the branch watcher, with health check and rollback
- Dashboard, live logs, health check on sign-in, automatic diagnosis
- Edit environment values, rollback, change branch/domains/ports
- Protect production (branch protection) and optional CI pull request
- Installers for Windows and macOS

### Not in version 1.0 (planned next)

- `server-access` repository for access requests and roles enforced on servers
- Encrypted `.env` backups (age or SOPS) in a private repository
- GitHub Action deploy mode (as an alternative to the watcher)
- Preview environments per pull request; history and alerts (Uptime Kuma/Grafana)
- Code-signed installers; physical servers; web or mobile access

### Never

- AI or language models in the product
- TanoOps committing to app repositories without the team merging a pull request
- Storing passwords, or storing `.env` files on laptops

---

## 5. Users and roles

| Role | Who | Can do |
|---|---|---|
| **Developer** | Tano developers, interns | Sign in; view apps they have server access to; deploy test and staging by pushing; edit test/staging values; view logs; roll back test/staging; open pull requests to production |
| **Lead** | Senior developers / team leads | Everything a developer can, plus: set up new servers and apps, approve and merge production pull requests (only the leads team may push or merge to the production branch), edit production values, roll back production, protect production |

**Version 1.0 limit:** roles are enforced on GitHub (branch protection decides who can
release to production) and by confirmations in the app, not yet by the servers
themselves. Server-enforced roles arrive with the `server-access` repository.

---

## 6. How it works

### 6.1 Architecture

```
┌──────────────────────┐   sign-in, repo info,        ┌──────────────────────┐
│  Developer laptop    │   branch protection          │       GitHub         │
│  TanoOps desktop app ├─────────────────────────────►│ app repos (branches) │
│  key in OS keychain  │                              │ OAuth sign-in        │
└──────────┬───────────┘                              └──────────▲───────────┘
           │ SSH with the user's own key                         │ git ls-remote / pull
           │ (setup, first deploy, dashboard, logs)              │ (read-only deploy key)
           ▼                                                     │
┌─────────────────────────────────────────────────────────────────┴───────────┐
│  The app's own GoDaddy VPS (Ubuntu)                                          │
│                                                                              │
│  nginx + certbot ──► 127.0.0.1:3000/8000  prod     /apps/<app>/prod          │
│   (80/443)       ──► 127.0.0.1:3100/8100  staging  /apps/<app>/staging       │
│                  ──► 127.0.0.1:3200/8200  test     /apps/<app>/test          │
│                                                                              │
│  tanoops-watcher (systemd, user "deploy") → /opt/tanoops/deploy.sh <env>     │
│  /var/log/tanoops/deploy.log                                                 │
└──────────────────────────────────────────────────────────────────────────────┘
```

- **One GoDaddy VPS per app or website**, running its three environments.
- **The desktop app** talks to GitHub and directly to servers over SSH.
- **The watcher** on each server checks GitHub once a minute and deploys changes.
- **Nothing is committed to app repositories** by TanoOps.

### 6.2 The life of an app

**Once per app — the wizard (lead):**

1. **Server:** enter the new VPS's IP and root password; confirm its fingerprint.
2. **Check (read-only):** Ubuntu? sudo? Docker, nginx, certbot? Any cPanel/Plesk or
   Apache on ports 80/443? Enough memory and disk? ✗ items must be fixed first.
3. **Prepare:** install the user's key; install Docker (from Docker's apt repository),
   nginx, certbot, ufw firewall, fail2ban, automatic security updates; create the
   `deploy` account; turn off password login. The root password is then discarded.
4. **App:** GitHub repo (app name taken from it), health path.
5. **Environments:** branch, frontend domain, backend domain and ports for each.
6. **Values:** one `.env` form per environment, built from the repo's `.env.example`.
7. **Deploy:** clone each environment, write its `.env`, check ports, write its nginx
   site, build and start, health-check.
8. **HTTPS:** certbot certificates for every domain.
9. **Watcher:** install and start.
10. **Done:** the app appears on the dashboard.

**Every day — automatic:**

| Developer does | What happens |
|---|---|
| Pushes to the test branch | Within ~1 minute: pull → build (low priority) → health check → live, or rollback |
| Pushes to the staging branch | Same, for staging |
| Opens a PR to the production branch | Optional CI runs; a lead reviews |
| The PR is merged | Production deploys the same way |
| Pushes any other branch | Nothing deploys |

### 6.3 Deploy and rollback (`/opt/tanoops/deploy.sh <env>`)

One script, used by both the first deploy and the watcher:

1. Record the current commit.
2. Stop if tracked files were edited by hand on the server (untracked files such as
   `.env` are ignored).
3. `git fetch`, `git checkout <branch>`, `git pull --ff-only`.
4. `docker compose up -d --build` (the build finishes before containers are swapped,
   so a failed build leaves the running version untouched).
5. Health check the containers directly: frontend `http://127.0.0.1:<port>/` and
   backend `http://127.0.0.1:<port><health path>`; only 2xx counts; retried for 60 s.
6. On failure: return to the recorded commit, rebuild, mark the bad commit so it is not
   retried, and log the failure.

The watcher checks all three branches in **one `git ls-remote` request per minute**,
runs only one deploy at a time, spreads its checks with random jitter, and runs builds
at low CPU and disk priority.

---

## 7. Features in detail

### 7.1 Sign-in and identity
- **Sign in with GitHub** (OAuth device flow): the app shows a short code and opens
  GitHub; the user approves. No TanoOps usernames or passwords exist.
- **Personal SSH key** (ed25519) created on first sign-in; private key kept in Windows
  Credential Manager or macOS Keychain.
- **Server fingerprints** confirmed on first connect, stored in `~/.tanoops/known_hosts`;
  a changed key is refused with a clear warning.
- **Optional master password** (Argon2 hash, local only) to lock the app on shared
  laptops.

### 7.2 Server check
Read-only; reports each item as ✓ ready, + will be installed, ! worth knowing, or
✗ must be fixed. Blocks on: non-Ubuntu/Debian OS, no sudo, cPanel/Plesk, ports 80/443
used by anything other than nginx. The preparation script repeats the blocking checks
itself.

### 7.3 Environments, ports and domains

| Environment | Frontend port | Backend port | Example frontend domain | Example backend domain |
|---|---|---|---|---|
| prod | 3000 | 8000 | `myapp.co.zw` | `api.myapp.co.zw` |
| staging | 3100 | 8100 | `staging.myapp.co.zw` | `api.staging.myapp.co.zw` |
| test | 3200 | 8200 | `test.myapp.co.zw` | `api.test.myapp.co.zw` |

Ports bind to `127.0.0.1` only. The same port may not be used twice on a server.
Changing these is possible per app.

### 7.4 nginx and HTTPS
One site per environment at `/etc/nginx/sites-available/<app>-<env>.conf`, with a
`server` block for the frontend domain and one for the backend domain. nginx is
reloaded only if `nginx -t` passes; otherwise the previous configuration is restored.
certbot adds HTTPS and renews certificates automatically.

### 7.5 Environment values (`.env`)
- Three separate files: `/apps/<app>/<env>/.env`, mode 600, owned by `deploy`.
- Same variable names (from `.env.example`), different values; missing variables are
  flagged before deploying.
- Entered in the app, uploaded over SFTP, never shown in logs or command lines, never
  saved on the laptop. Editing reads the current file from the server.
- TanoOps adds `APP_NAME`, `APP_ENV`, `APP_DOMAIN`, `API_DOMAIN`, `FRONTEND_PORT`,
  `BACKEND_PORT` and `COMPOSE_PROJECT_NAME`.

### 7.6 Dashboard and logs
- One card per app: server online, CPU, RAM, disk; per environment: branch, commit,
  last deploy, health.
- Live logs per environment and container, plus the deploy log; secret-looking lines
  masked.
- Health check on sign-in: disk, memory, out-of-memory kills, crashed containers, SSL
  expiry, failed SSH logins, pending security updates.
- Diagnosis when something is down: DNS → network → SSH login → host key →
  container, nginx and previous-boot logs, explained in plain language.

### 7.7 Operations
- **Edit environment** — change values; restarts only that environment.
- **Rollback** — choose a recent deploy; production requires typing the app name.
- **Change branch, domains or ports** — rewrites config and nginx, restarts.
- **Protect production** — on the production branch: one required pull-request review,
  and only the leads team may push or merge (admins included).
- **Add CI** — opens a pull request with a test workflow; the team decides.
- **Add existing app** — reads an existing TanoOps server's configuration so teammates
  and new laptops can see it.

---

## 8. Screens

| Screen | Purpose |
|---|---|
| Sign in | GitHub device-flow code, status, optional master password |
| Dashboard | App cards with server and environment health; sign-in health report |
| App detail | Three environment panels: status, recent deploys, actions (logs, edit values, rollback, change settings) |
| New app wizard | The 10 pages in §6.2, with Back/Next, ✓/✗ per step, Retry, live log |
| Logs | Live container and deploy logs, filter, pause, copy |
| Diagnosis | Step-by-step findings and suggested fix |
| Settings | Account, public key (copy), known servers, master password, log location |

---

## 9. Technology

| Part | Technology |
|---|---|
| Desktop app | Java 21, JavaFX 21 (FXML views), Maven |
| SSH and SFTP | Apache MINA SSHD (`sshd-core`, `sshd-sftp`, `eddsa`) |
| GitHub | REST API with Java's HTTP client; OAuth device flow |
| Key storage | OS keychain via a Java keyring library |
| Tests | JUnit 5, in-process MINA SSH server for integration tests |
| Servers | Ubuntu 22.04/24.04 on GoDaddy VPS; Docker + Docker Compose; nginx; certbot; ufw; fail2ban; systemd |
| Watcher and deploy | Bash scripts (`tanoops-watcher.sh`, `deploy.sh`) |
| Packaging | `jpackage`: `.msi` (WiX) and `.dmg` (Intel + Apple Silicon), built in GitHub Actions |
| Supply-chain checks | Maven dependency verification, OWASP Dependency-Check, gitleaks, CycloneDX SBOM |

### Code structure

```
co.tano.tanoops
├─ app/      JavaFX entry point, screen navigation
├─ ui/       one package per screen (FXML view + controller)
├─ service/  app, deploy, server, logs, health — on a background executor
├─ ssh/      connections, keys, host keys, SFTP upload
├─ github/   device-flow sign-in, minimal REST client
├─ deploy/   builders of server steps (pure Java, unit-tested)
├─ model/    validated records: AppConfig, Environment, Ports, …
├─ store/    local registry of apps (~/.tanoops/apps.json, no secrets), settings
└─ util/     quoting, bundled scripts
```

`deploy/` decides *what* to run; `ssh/` decides *how*. Controllers never touch SSH
directly, and no network work runs on the JavaFX thread.

### On each server

```
/apps/<app>/{test,staging,prod}/      code checkout + .env per environment
/opt/tanoops/                         deploy.sh, watcher and helper scripts (root-owned)
/etc/tanoops/                         app and environment configuration
/etc/nginx/sites-available/<app>-<env>.conf
/var/log/tanoops/deploy.log
systemd: tanoops-watcher.service (user deploy, low priority)
```

---

## 10. Security

| Area | Measure |
|---|---|
| Identity | GitHub sign-in; no TanoOps passwords |
| Server access | Personal SSH keys; password login disabled; root password used once |
| Server trust | Fingerprint check on first connect; changed keys refused |
| Secrets | `.env` mode 600 on the server only; uploaded over SFTP; never in command lines, logs or laptops |
| Least privilege | App work runs as `deploy`, not root; ports bound to 127.0.0.1 |
| Input | All values validated, then shell-quoted |
| Server hardening | ufw (22/80/443 only), fail2ban, automatic security updates |
| Production | Branch protection: required review, pushes and merges limited to the leads team; confirmation in the app |
| Supply chain | Dependency verification and scanning; installers built in CI; checksums |
| Known v1.0 gaps | No encrypted `.env` backups; roles not yet enforced on servers; unsigned installers |

The `deploy` account belongs to the `docker` group, which is effectively root on that
server — access to it must stay limited to the people who need it.

---

## 11. Quality and testing

| Level | What |
|---|---|
| Unit | Validation, quoting, every generated command (`bash -n`), port scheme, nginx config text, server-check parsing, secret masking, log batching |
| Integration | In-process SSH/SFTP server: password and key login, exit codes, large output, uploads with 0600, host-key change refused, timeouts |
| Scripts | Watcher and `deploy.sh` against a local Git repo: deploy on push, rollback, no retry of bad commits, pause on hand edits, other branches ignored; nginx install and restore against real nginx |
| Scale | 50 servers × 3 environments checking at once: every change deployed, round under 4 s, ~50 GitHub requests per minute |
| End to end | Fresh VPS → wizard → three environments live → push redeploys → broken health rolls back |
| CI | Build and test on Linux, macOS and Windows for every push to the TanoOps repo |

---

## 12. Delivery

- **Installers:** GitHub Releases in Tano's private TanoOps repository, with SHA-256
  checksums. Unsigned in 1.0 — first launch: Windows "More info → Run anyway", macOS
  right-click → Open.
- **Pilot:** two real Tano apps, each on its own GoDaddy VPS, with real domains and HTTPS.
- **Documentation:** developer guide (install, sign in, deploy), lead guide (wizard,
  production, rollback), maintainer notes (architecture, scripts), known issues.

---

## 13. Success measures

Collected during the pilot and compared with today's manual process:

| Measure | Before | Target |
|---|---|---|
| Time to set up a new app on a new server | measure | set after baseline |
| Time to redeploy | measure | ~1 minute after push |
| Manual server commands per deploy | measure | 0 |
| Failed deploys reaching users | measure | 0 (rolled back automatically) |
| Time to recover from a bad release | measure | under 2 minutes |
| Developer satisfaction (survey) | measure | improved |

---

## 14. Risks

| Risk | Mitigation |
|---|---|
| Server lost with its `.env` files | Keep copies in Tano's password manager until encrypted backups ship |
| Production change by someone with server access | Branch protection on GitHub; confirmations; server-enforced roles next |
| Test or staging builds slow production on the shared server | Low-priority builds; option to give an important app's production its own server |
| GoDaddy plan is shared hosting or has a control panel | Server check blocks it; use a plain VPS |
| GitHub outage | Running apps unaffected; deploys wait |
| Laptop lost | Remove the person from Tano's GitHub; rotate their server key |
| Maintenance after the attachment | Standard tools, small codebase, handover documentation |

---

## 15. Glossary

| Term | Meaning |
|---|---|
| Environment | One running copy of an app: test, staging or production |
| Watcher | The background service on each server that notices branch changes |
| `deploy.sh` | The script that deploys one environment and rolls back on failure |
| Health path | The URL an app answers with 2xx when it is working, e.g. `/health/` |
| Wizard | The guided flow that sets up a new app on a new server |
| Lead | A person allowed to release to production and set up servers |
| Branch protection | GitHub setting that requires an approved pull request before merging and limits who may push or merge |
