# TanoOps — Lead Guide

For Tano leads: the people who set up servers and apps, approve production releases,
and look after production. It covers the New app wizard, team access, production and
rollback, and recovering when something breaks. Read the
[Developer Guide](DEVELOPER_GUIDE.md) first: everything in it applies to you too.

---

## 1. What a lead does

| Task | Where |
|---|---|
| Set up a new app on a new server | Dashboard → **New app** (§3) |
| Give teammates access, and take it away | App → **Team access** (§4) |
| Make production lead-only on GitHub | App → **Protect production**, or on GitHub by hand (§5) |
| Approve production pull requests | GitHub |
| Edit production values, roll back production, change settings | App → production panel → **Change** (§6) |
| Recover from problems | **Why is it down?**, the GoDaddy console (§8) |

In version 1.0, **roles are not enforced by the servers.** Anyone whose key is on a
server can do everything on it. What protects production is GitHub branch protection
(only the **leads** team can push or merge to the production branch, and only through
an approved pull request) and the confirmations in TanoOps. So only give server access to people who need it (§4).

---

## 2. Before you start

- **A new plain GoDaddy VPS** for the app, running Ubuntu 22.04 or 24.04 with nothing
  else on it: no cPanel, Plesk or other hosting panel, and nothing else on ports 80 or
  443. Shared hosting does not work. You need its IP address and root password.
- **The domains**, with DNS A records pointing at the server's IP: a frontend and a
  backend domain for each environment, for example:

  | Environment | Frontend | Backend | Ports (frontend/backend) |
  |---|---|---|---|
  | prod | `myapp.co.zw` | `api.myapp.co.zw` | 3000 / 8000 |
  | staging | `staging.myapp.co.zw` | `api.staging.myapp.co.zw` | 3100 / 8100 |
  | test | `test.myapp.co.zw` | `api.test.myapp.co.zw` | 3200 / 8200 |

  DNS is only needed for the HTTPS step, so you can deploy first and add HTTPS later.
- **The repository** ready to deploy: `docker-compose.yml`, health path and
  `.env.example`, as described in the Developer Guide §4.
- **Admin rights on the repository on GitHub**, to add the server's deploy key.
- **The real values** for each environment's `.env`, from Tano's password manager.

Plan about an hour. Most of it is the server installing packages while you watch.

---

## 3. The New app wizard

Dashboard → **New app**. The wizard has ten pages. Each step shows ✓ or ✗ and a live
log. A failed step can be retried safely.

1. **Server.** Enter the IP address, SSH port (22) and root password. Compare the
   fingerprint TanoOps shows with the server's own. In GoDaddy's server console, run
   `ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub`. Then click **Trust and connect**.
   TanoOps uses the root password once and never saves it.
2. **Check.** A read-only check of the OS, sudo, existing software, ports 80/443, memory
   and disk. Each item is ✓ ready, + will be installed, ! worth knowing, or ✗ must be
   fixed. You cannot go on while there is a ✗.
3. **Prepare.** TanoOps installs your key, Docker (from Docker's apt repository), nginx,
   certbot, the ufw firewall (only the SSH port, 80 and 443 open), fail2ban and automatic
   security updates. It also creates the `deploy` account. It checks that your key works,
   and only then **turns off password login**. From now on, only keys can log in.
4. **App.** The GitHub repository (`owner/name`). The app name comes from it, and is
   used for folders, containers and nginx files. You also enter the **health path**.
5. **Environments.** For each of test, staging and production: the branch, frontend and
   backend domains, and ports. **Main domain** fills in the usual domains for you. Each
   port can be used only once on the server.
6. **Values.** One `.env` form per environment. With GitHub sign-in turned off (version
   1.0), click **Paste .env.example**, paste the file from the repository, then
   **Use these variables**. TanoOps marks any variable that is still missing. The values
   go straight to the server (mode 600) and are never saved on your laptop.
7. **Deploy.** One manual step comes first: TanoOps shows the **server's read-only key**.
   Click **Copy**, then **Open the repository's Deploy keys page** on GitHub. Paste the
   key there, leave "Allow write access" **off**, save, then click
   **I added it, continue**. Then, for each environment, TanoOps:
   1. saves its settings and checks its ports;
   2. clones the branch and uploads its `.env`;
   3. writes its nginx site;
   4. builds, starts and health-checks it.
8. **HTTPS.** When DNS points at the server (**Check DNS again**), click
   **Get certificates**. Let's Encrypt issues them, and certbot renews them by itself.
   The email address is optional; it is only used for expiry notices. You can skip this
   page and add HTTPS later from each panel (**Change → Set up HTTPS…**).
9. **Watcher.** TanoOps installs and starts the watcher. From now on, pushes deploy by
   themselves.
10. **Done.** The app is on your dashboard.

**Save the `.env` values in Tano's password manager now.** Version 1.0 has no backup of
them. If the server is lost, they are lost too.

**If the server was already prepared** (for example, an earlier run of the wizard stopped
after the Prepare page), tick
"This server was already prepared by TanoOps" on the Server page, and TanoOps logs in
with your key.

---

## 4. Team access

App → **Team access** lists every key that can log in to the app's server, with names
and fingerprints. Your own key is marked "(you)".

**To add a teammate:**

1. They copy their key from **Settings → Your public key** and send it to you.
2. Paste it in **Add a teammate's key** and click **Add**. Type the app name to confirm.
   The key can log in as root and as `deploy`, so it reaches production too.
3. Tell them the server's IP address and read them its fingerprint from
   **Settings → Known servers**. They then use **Add existing app** (Developer Guide §3).

**To remove someone** (they left the team, or lost their laptop), click **Remove** next
to their key, **on every app's server they had access to**. Also remove them from Tano's
GitHub organisation. Their TanoOps still lists the app, but cannot reach it. TanoOps
does not let you remove your own key, or the last key on a server, so nobody gets
locked out.

Keep the list short. The `deploy` account is in the `docker` group, which on that server
is effectively the same as root.

---

## 5. Protect production

**Only leads can push or merge to the production branch**, and every change needs an
approved pull request. The watcher deploys whatever reaches that branch, so GitHub is
where this is enforced.

**Once per organisation:** create a team called **`leads`** (organisation → **Teams →
New team**), add every lead to it, and give it **Write** access to each app's
repository (team → **Repositories → Add repository**).

**For each app,** do one of these:

- **In TanoOps:** App → **Protect production**, choose the leads team (`leads` is offered
  first) and confirm. This needs GitHub sign-in, which is turned off in version 1.0.
- **By hand on GitHub** (version 1.0): open the repository's **Settings → Branches →
  Add branch protection rule** for the production branch, then:
  1. tick **Require a pull request before merging**, with **1** required approval, and
     **Dismiss stale pull request approvals when new commits are pushed**;
  2. tick **Restrict who can push to matching branches** and add the **leads** team only;
  3. tick **Do not allow bypassing the above settings**, so admins who are not leads
     cannot push either;
  4. save.

Push restrictions need a repository that belongs to an organisation, and branch
protection on private repositories needs a paid GitHub plan. TanoOps explains it when
either is missing, or when the team has no write access to the repository.

**What this means day to day:**

- Developers open pull requests to the production branch. They cannot push or merge
  there; GitHub refuses.
- A lead merges once the pull request has an approval. Anyone with write access can
  approve, so a lead's own pull request can be approved by a developer or another lead.
- In an emergency, a repository admin can switch the rule off on GitHub, push the fix,
  then switch it back on. GitHub records who changed it.
- When a lead leaves, remove them from the `leads` team, and from Team access on every
  server (§4).

**Add build check** (App → **Add build check**) opens a pull request that adds a GitHub
Actions workflow building the containers for every pull request. Nothing changes until
the team merges it. It also needs GitHub sign-in. Until then, the team can add a workflow
by hand.

**Releasing to production:** a developer opens a pull request to the production branch,
you review it, and a lead merges it once it is approved. Within about a minute, the watcher deploys
it with the same health check and automatic rollback as test and staging.

---

## 6. Production operations

On the production panel, every action except **Set up HTTPS…** asks you to **type the
app name** first. Each one changes production only; test and staging are not touched.

| Action | What happens | Good to know |
|---|---|---|
| **Edit values…** | Reads production's `.env` from the server, saves your changes and restarts production with the same commit | If it is not healthy afterwards, the new values stay. Put the earlier ones back with **Edit values…** again. Keep the password manager in step. |
| **Roll back…** | Choose a recent deploy. Production returns to that commit and is health-checked | The watcher **leaves production there until the next push** to the production branch. Merge a fix, or use **Deploy again**, to move forward. The panel shows "Rolled back: the next push deploys again." |
| **Deploy again** | Deploys the branch's latest commit, even one that failed before | Use it after fixing a cause outside the code, such as a value or a database |
| **Change branch, domains or ports…** | Rewrites production's settings, `.env` and nginx site. If it had HTTPS, it is put back. A new branch is deployed; otherwise production restarts | Point new domains at the server first. If HTTPS cannot be put back, TanoOps says so: use **Set up HTTPS…** once DNS is right |
| **Set up HTTPS…** | Gets certificates for that environment's domains | DNS must already point at the server. It only adds certificates, so it asks for no typed confirmation |

Automatic rollback covers failed deploys: a version that is not healthy within 60
seconds never stays live. **Roll back…** is for a version that is healthy but wrong.

---

## 7. Every day

- Glance at the **dashboard** and its **Health check** panel: disk, memory,
  out-of-memory kills, crashed containers, certificate expiry, failed SSH logins,
  pending security updates, and whether the watcher runs.
- When a deploy fails, the **deploy log** (Logs → Deploy log) says why. A failed commit
  is not retried. The developer pushes a fix.
- Security updates install by themselves each night. When the dashboard says
  "A restart is needed", restart the server at a quiet time, from GoDaddy's VPS
  dashboard. Containers with `restart: unless-stopped` come back by themselves.

---

## 8. When something breaks

Start with **Why is it down?** It checks DNS → network → SSH login → server key →
Docker, nginx, containers and logs, and says what to do. Some fixes need a command on the
server as root. **TanoOps keeps your key in the keychain, so you cannot use it from a
terminal, and password login over SSH is off.** Run those commands in **GoDaddy's server
console** (VPS dashboard), logged in as root with the root password from GoDaddy. You
can reset that password there if nobody has it.

| Problem | Fix |
|---|---|
| Deploys **paused**: someone edited tracked files on the server | In the console: `sudo -u deploy git -C /apps/<app>/<env> status` to see the edits, then `sudo -u deploy git -C /apps/<app>/<env> checkout -- .` to undo them. The next push, or **Deploy again**, deploys. |
| The watcher is not running ("pushes will not deploy") | Console: `systemctl restart tanoops-watcher`, then `journalctl -u tanoops-watcher -n 50` if it stops again |
| Disk full | Console: `docker image prune -a` removes unused images, or give the VPS a bigger disk |
| Out of memory | Give the VPS more memory, or limit memory per container in `docker-compose.yml` |
| nginx configuration error | **Why is it down?** names the file and line. Fix it, then `nginx -t` and `systemctl reload nginx` |
| "Server key changed" | Only if you know the server was **reinstalled**: Settings → Known servers → **Forget**, then connect again and confirm the new fingerprint (§3, step 1). Otherwise, do not connect: someone may be intercepting the connection. |
| A teammate's laptop is lost | Team access → **Remove** their key on every server; remove them from Tano's GitHub |
| A server is lost | Set up a new VPS with the New app wizard, using the values from the password manager |

The deploy log on the server is `/var/log/tanoops/deploy.log`. Each deploy ends with a
line such as `2026-12-29T09:00:00Z test RESULT deployed <commit> healthy`. The result is
one of `deployed`, `failed`, `paused`, `rollback` or `restarted`.

---

## 9. What version 1.0 does not do yet

- **GitHub sign-in is off.** You add the deploy key and branch protection by hand, and
  paste `.env.example` (§3, §5).
- **No `.env` backups.** Keep every value in Tano's password manager.
- **Roles are not enforced on the servers.** Every key on a server can change production.
- **One app per server.** Each app has its own VPS.
- **The master password is not asked yet.** It is asked on the sign-in screen, which is
  off in version 1.0.
- **Unsigned installers.** Expect the first-launch warnings described in the Developer
  Guide.
