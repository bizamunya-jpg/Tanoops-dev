# TanoOps pilot: results

**Status:** not started. Fill this in during the pilot (stage M7). The measures come from
[FINAL_PROJECT.md §13](../FINAL_PROJECT.md#13-success-measures).

The pilot runs TanoOps 1.0 for two real Tano apps, each on its own GoDaddy VPS with real
domains and HTTPS, and compares it with today's manual process.

---

## 1. Pilot apps

| | App 1 | App 2 |
|---|---|---|
| App name | | |
| GitHub repository | | |
| VPS (GoDaddy plan, IP) | | |
| Domains (prod / staging / test) | | |
| Lead (runs the wizard) | | |
| Developers using it | | |
| Pilot start / end | | |
| TanoOps version | | |

---

## 2. How each measure is taken

Measure the **baseline** (today's manual process) first, on the same apps or on the last
comparable ones, then the same thing with TanoOps. Write times in minutes, and note
anything that distorted a time (waiting for DNS, someone was interrupted).

| # | Measure | Before (manual) | With TanoOps | Target |
|---|---|---|---|---|
| M1 | Time to set up a new app on a new server | From first login to the new VPS until all three environments answer on their domains with HTTPS. | Stopwatch from opening **New app** until the **Done** page, all three environments healthy. Record DNS waiting separately. | set after the baseline |
| M2 | Time to redeploy | From "change merged" until the change is live, including every manual step. | From `git push` (note `date -u` when it finishes) until the `RESULT deployed` line for that commit in the deploy log (see §6). | about 1 minute |
| M3 | Manual server commands per deploy | Count the commands typed on the server for one deploy. | Count any SSH session or server command anyone needed for a deploy. | 0 |
| M4 | Failed deploys reaching users | Count releases that broke a live site during the pilot period (or the same length of time before). | Count deploys with `RESULT failed` where users saw the broken version. A failed deploy that was rolled back automatically does not count. | 0 |
| M5 | Time to recover from a bad release | From "we need to go back" until the earlier version is live. | From opening **Roll back…** until the `RESULT rollback` line. | under 2 minutes |
| M6 | Developer satisfaction | Survey (§5) before the pilot. | Same survey at the end. | improved |

---

## 3. What to try on each app

Each step is something a person does; tick it and note times and surprises. Steps 4–7 use
**test** or **staging** only, never production.

| # | Step | Expected | App 1 | App 2 |
|---|---|---|---|---|
| 1 | Set up the app with the wizard on a fresh VPS (M1) | All 10 pages ✓; app on the dashboard; HTTPS on every domain | | |
| 2 | A teammate opens TanoOps on their laptop and sees the app: they copy their key (Settings → Your public key → Copy); the lead adds it (app → Team access, typing the app name); the teammate uses Add existing app with the server's IP and confirms the fingerprint | App and status visible on the teammate's laptop; servers connect without a password; no `.env` values on their laptop | | |
| 3 | Push to the test branch (M2, M3) | Deployed within ~1 minute; nobody logs into the server | | |
| 4 | Push a commit whose health path answers 500 to test (M4) | `RESULT failed`; the earlier version keeps answering; the bad commit is not retried | | |
| 5 | Roll back staging to an earlier deploy from the app (M5) | `RESULT rollback`; the next push deploys as usual | | |
| 6 | Change one value of test with **Edit values…** | Test restarts healthy; staging and production unchanged (same commit, containers not restarted) | | |
| 7 | Stop the test backend container on the server (find its name with `docker ps`, then `docker stop <name>`) | Dashboard shows test down within a minute; **Why is it down?** names the stopped container | | |
| 8 | Change test's ports with **Change branch, domains or ports…** | Test healthy on the new ports; nginx and HTTPS still work | | |
| 9 | **Protect production**, then release through a reviewed pull request | Direct pushes to the production branch refused; merged PR deploys production | | |
| 10 | Install TanoOps from the GitHub Release on Windows and on a Mac | First-launch steps in the release notes are enough | | |

---

## 4. Results

| # | Measure | Before | App 1 | App 2 | Target | Met? |
|---|---|---|---|---|---|---|
| M1 | Setup time (min) | | | | | |
| M2 | Redeploy time (min) | | | | ~1 | |
| M3 | Manual commands per deploy | | | | 0 | |
| M4 | Failed deploys reaching users | | | | 0 | |
| M5 | Recovery time (min) | | | | < 2 | |
| M6 | Satisfaction (average, 1–5) | | | | improved | |

For M2 and M5, give the median and the slowest of all measured deploys, and how many there
were.

---

## 5. Survey (before and after)

Each developer answers 1 (strongly disagree) to 5 (strongly agree):

1. Getting my change onto the test server is quick.
2. I know whether my change is live and healthy.
3. I can find out why a server or app is down without help.
4. I am confident a broken release will not stay live.
5. Releasing to production is safe and clear.
6. I would choose this way of deploying for a new app.

And two open questions: *What slowed you down most?* *What would you change first?*

| Person | Before (1–6) | After (1–6) | Comments |
|---|---|---|---|
| | | | |

---

## 6. Reading times from the server

Every deploy ends with one line in `/var/log/tanoops/deploy.log`:

```
<UTC time> <env> RESULT <deployed|failed|paused|rollback|restarted> <commit> <message>
```

In TanoOps: app → **Logs** → **Deploy log**. On the server:

```bash
grep ' RESULT ' /var/log/tanoops/deploy.log | tail -n 20
```

Times are UTC; note push times in UTC too (`date -u`).

---

## 7. Problems found

| Date | App | What happened | Severity (blocker / annoying / minor) | Issue or fix |
|---|---|---|---|---|
| before start | both | Only the person who ran the wizard could use the app: "Add existing app" and the Settings screen (public key) were missing | blocker for step 2 | fixed before the pilot: Settings (key with Copy, known servers, master password, files), Team access on the app screen, Add existing app on the dashboard |
| | | | | |

---

## 8. Conclusion

To fill in at the end: were the targets met, what must change before TanoOps is used for
every new app, and what goes into the next version.
