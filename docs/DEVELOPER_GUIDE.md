# TanoOps — Developer Guide

For Tano developers and interns who work on an app that TanoOps deploys. It covers
installing TanoOps, getting access to an app, deploying by pushing, and what to do when
something goes wrong. Setting up servers and releasing to production are in the
[Lead Guide](LEAD_GUIDE.md).

**The short version:** push to the test or staging branch and that environment updates
itself within about a minute. If the new version is not healthy, the server puts the
previous version back by itself. TanoOps shows you what happened.

---

## 1. Install TanoOps

Download the installer from the latest release of Tano's TanoOps repository on GitHub:

| Computer | File |
|---|---|
| Windows 10 or 11 | `TanoOps-<version>-windows-x64.msi` |
| Mac with Apple silicon (M1 or later) | `TanoOps-<version>-macos-arm64.dmg` |
| Mac with an Intel processor | `TanoOps-<version>-macos-x64.dmg` |

Not sure which Mac you have? Apple menu → About This Mac: "Chip: Apple M…" is Apple
silicon, "Processor: Intel" is Intel.

The installers are **not signed** yet, so your computer warns you the first time:

- **Windows:** the installer installs for your account only (no administrator needed).
  If SmartScreen says "Windows protected your PC", click **More info → Run anyway**.
- **Mac:** open the `.dmg` and drag TanoOps to Applications. The first time,
  **right-click TanoOps → Open**, then **Open** again.

To check that a download was not changed, compare its SHA-256 with `SHA256SUMS.txt` from
the same release: `Get-FileHash .\TanoOps-<version>-windows-x64.msi` in PowerShell, or
`shasum -a 256 ~/Downloads/TanoOps-<version>-macos-*.dmg` in the Mac Terminal.

**To update**, install the newer version over the old one. Your apps and settings are
kept.

---

## 2. First start

TanoOps opens on the **Apps** dashboard. In version 1.0, GitHub sign-in is turned off, so
there is no sign-in screen.

The first time TanoOps needs it, it creates **your personal SSH key** and keeps it in your
computer's keychain (macOS Keychain or Windows Credential Manager). The private half never
leaves your computer, and TanoOps does not use the keys in your `~/.ssh` folder. If your
Mac asks whether TanoOps may use the keychain, click **Always Allow**.

---

## 3. Get access to an app

Someone else (a lead) set the app up. To see it in your TanoOps:

1. Open **Settings**, find **Your public key** and click **Copy**. Send the copied line to
   the lead, for example in Slack. It is not a secret. It starts with `ssh-ed25519` and
   ends with your name in TanoOps, such as `tanoops-user`.
2. The lead adds it to the app's server (app → **Team access**) and tells you the server's
   IP address.
3. On the dashboard, click **Add existing app**, enter the IP address (and the SSH port if
   the lead gives you one), then click **Connect and add**.
4. The first time, TanoOps shows the server's **fingerprint**. Ask the lead to read you
   the one in their TanoOps (**Settings → Known servers**). If they match, click
   **Trust and connect**. TanoOps remembers it and refuses the server if it ever changes.

The app now has a card on your dashboard. TanoOps copied only the app's settings
(repository, branches, domains, ports). It did not copy any `.env` values to your laptop.

---

## 4. Deploy by pushing

Each environment follows one branch. The branch names are on the app's screen. Often
they are `develop` for test, `staging` for staging and `main` for production.

| You do | What happens |
|---|---|
| Push to the **test** branch | Within about a minute: pull → build → health check → live |
| Push to the **staging** branch | The same, for staging |
| Push any other branch | Nothing deploys |
| Open a pull request to the **production** branch | A lead reviews it and merges it. Then production deploys the same way. Only leads can push or merge to the production branch: GitHub refuses anyone else |

You do not need TanoOps open for this. A small **watcher** on the server checks GitHub
once a minute.

**A version only goes live if it is healthy.** The server builds the new version first,
so a failed build changes nothing. Then it starts the new version and checks it for up to
60 seconds:

- the frontend at `/` must answer with a 2xx code;
- the backend at the app's **health path** (for example `/health/`) must answer with a
  2xx code.

A redirect (301 or 302) does **not** count as healthy. If either check fails, the server
puts the previous version back and records the failure in the deploy log. It does not
try that commit again: **push a fix** and the fix deploys.

### Making your app deployable

The repository needs:

- a `docker-compose.yml` that publishes the frontend on `127.0.0.1:${FRONTEND_PORT}` and
  the backend on `127.0.0.1:${BACKEND_PORT}`;
- a health path on the backend that answers 2xx when the app works;
- a `.env.example` with the **names** of the variables the app needs, and no real values;
- `restart: unless-stopped` on the services, so they come back after the server restarts.

TanoOps adds these to every environment's `.env` itself: `APP_NAME`, `APP_ENV`,
`APP_DOMAIN`, `API_DOMAIN`, `FRONTEND_PORT`, `BACKEND_PORT` and `COMPOSE_PROJECT_NAME`.

---

## 5. See what is running

**Dashboard.** There is one card per app, showing whether the server is online, its CPU,
memory and disk, and each environment's health. It checks every server when it opens and
then every minute. Use **Check now** to check at once. A **Health check** panel lists
anything that needs attention, such as a full disk, a crashed container or a certificate
about to expire.

**App screen.** Click a card to open it. There is one panel per environment, showing:

- its branch, the commit that is live, and its health;
- its containers;
- its recent deploys.

**Logs.** Choose the environment and what to follow: all containers, one service, or the
**Deploy log**. The log updates live. You can type a filter (for example `error`), and
use **Pause**, **Copy** and **Clear**. Lines that look like secrets
(`…PASSWORD=`, `…TOKEN=`, `…KEY=`, `…SECRET=`) are hidden.

**Why is it down?** On the app screen or a panel, this checks one step after another:
DNS → network → SSH login → server key → Docker, nginx, containers and logs. It names
the first thing that is wrong and what to do about it. **Copy findings** gives you text
to paste to a lead.

---

## 6. Change test or staging yourself

Each environment panel has **Logs**, **Why is it down?** and a **Change** menu:

| Action | What it does |
|---|---|
| **Edit values…** | Reads that environment's `.env` from the server, lets you change it, and restarts only that environment. The values go straight to the server and are never saved on your laptop. |
| **Roll back…** | Choose a recent deploy to go back to. The watcher then leaves the environment there until the **next push** to its branch. |
| **Deploy again** | Deploys the branch's latest commit again, even one that failed before (for example after you fixed a value). |
| **Change branch, domains or ports…** | Usually a lead's job; see the Lead Guide. |

Every action touches **one environment only**. Production actions ask you to type the
app name. **Leave production to leads:** in version 1.0, TanoOps does not stop a
developer from doing them, but Tano's rule is that only leads do.

---

## 7. When something goes wrong

| You see | What it means | What to do |
|---|---|---|
| "…did not accept your key" | Your key is not on that server yet | Copy your key from Settings and ask the lead to add it (Team access) |
| "Server key changed" | The server shows a different fingerprint than before | **Stop.** Ask a lead. If the server was reinstalled, they will tell you; then forget it in **Settings → Known servers** and connect again. If not, someone may be intercepting the connection. |
| Deploy **failed**, health check | The new version did not answer 2xx in 60 s; the previous one is live again | Open **Logs** for that environment, find the error, push a fix |
| "…was not deployed: it failed before, or was rolled back" | That commit is skipped on purpose | Push a fix, or use **Deploy again** if the failure was caused by something outside the code (a value, a database) |
| Deploys **paused** | Someone edited files tracked by git directly on the server | Tell a lead. Never edit code on the server: change it in Git and push. |
| Server cannot be reached | The server is down, or your network is | Use **Why is it down?** and send the findings to a lead |

---

## 8. Rules that keep everyone safe

- **No secrets in Git.** Real values go only in TanoOps (**Edit values…**). The
  repository holds `.env.example` with names only.
- **No changes on the server by hand.** Everything goes through Git or TanoOps, so it is
  recorded in the deploy log.
- **Your key is yours.** Do not copy it to anyone else's computer. If your laptop is lost
  or stolen, tell a lead the same day, so they can remove your key from every server
  (Team access) and from Tano's GitHub.
- **Production changes go through a pull request** that a lead merges. You cannot push
  to the production branch yourself; GitHub refuses it.

---

## 9. Where things are

| What | Where |
|---|---|
| Your list of apps | `~/.tanoops/apps.json` on your computer (settings only, no secrets) |
| Servers you trust | `~/.tanoops/known_hosts` |
| Your SSH key | Your computer's keychain |
| Deploy history and failures | `/var/log/tanoops/deploy.log` on each server; in TanoOps: **Logs → Deploy log** |
| `.env` values | Only on the server: `/apps/<app>/<env>/.env` |

**Settings → Files and logs → Open folder** opens `~/.tanoops`.
