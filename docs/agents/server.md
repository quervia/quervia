# Production server

Host: `root@api.quervia.de`.

Host key fingerprints (read on the server on 15.12.2026); check them before trusting the host on a new machine, e.g. `ssh-keyscan api.quervia.de | ssh-keygen -lf -`:

- ED25519 `SHA256:jTzvxp2fFTy3V9MxaFhwlv2x5FUgFtXvZlN12lLYLjI`
- ECDSA `SHA256:vfsD9ab/1qPgJHRcD2kWqONM8D0qKcWeq2KMG5iyZT4`
- RSA `SHA256:rT1hDWaL8bKb/lLv66PRzNWYc6KZ/DgMHrxkg4HDfrc`

## What agents may do

Without asking (maintainer decision, 26.11.2026) any command via `ssh`, e.g. deploy, build, check, activate and roll back data releases (`data_release.py`), measure, read logs, clean up their own test files, restart services. Still ask the maintainer first: deleting data releases, source or measurement data (`prune`), running `server_setup.sh`, restarting Docker itself, changing the update timer, anything that costs money, adding an external service.

## Command forms

In auto mode a Bash call skips the classifier only if every part matches an allow rule in `.claude/settings.json` (`ssh root@HOST *` and one exact `rsync`). Anything else goes to the classifier, which in threads often blocks production changes.

- One server call per Bash call, nothing before or after it, no ssh options (`ssh -o …` breaks the match; so do `cd … &&`, `; echo $?`, `sleep …;`, `scp`):

  ```sh
  ssh root@api.quervia.de '<remote commands>'
  ```

  Pipes, `2>&1`, loops and `cd` go inside the quotes. Local preparation (git, archive, checksums) gets its own Bash call.
- Send a file as stdin instead of `scp`: `ssh root@… 'cat > /root/x/probe.py' < <scratchpad>/probe.py`. The file must lie in your session's own scratchpad (the absolute path from your system prompt), never `/tmp` or another session's folder, or the classifier decides.
- The rules come from the folder the session started in; a `cd` into a worktree does not change them.

## Deploying `backend/` from any checkout

Deploys the committed `HEAD`, so commit first.

1. Own Bash call: `git -C <checkout> -c tar.umask=022 archive --format=tar -o <scratchpad>/backend.tar HEAD backend`
2. Own Bash call (add `-n` after `rsync` for a dry run first; `-rlpt` leaves owner and group alone on purpose):

   ```sh
   ssh root@api.quervia.de 'set -e; T=$(mktemp -d); trap "rm -rf $T" EXIT; tar -xf - -C "$T"; rsync -c -rlpt --inplace -i --delete --exclude data/ --exclude .env --exclude proxy.env --exclude "proxy.env.bak*" --exclude __pycache__ "$T/backend/" /opt/open-maps/backend/ > "$T/log"; grep -v "^\." "$T/log" || true; echo deploy-ok' < <scratchpad>/backend.tar
   ```

   It lists changed or deleted files, then `deploy-ok`; without `deploy-ok` the deploy failed. `--inplace` keeps the inode of `Caddyfile`: the proxy mounts that single file, and a replaced file would leave it on the deleted old one. It is not atomic: after a failed or interrupted deploy, run step 2 again (`-c` makes that safe).
3. Check on every deploy that the proxy mounts the live `Caddyfile` (silent if equal; `differ` means it holds a replaced, stale file):

   ```sh
   ssh root@api.quervia.de 'cd /opt/open-maps/backend && docker compose -f compose.proxy.yaml --env-file proxy.env exec -T proxy cat /etc/caddy/Caddyfile | cmp - Caddyfile && echo caddyfile-current'
   ```

   If the list in step 2 names `Caddyfile`, or the check says `differ`, the proxy has to read the file anew (`caddy reload` does not work, see `docs/hosting.md`): validate, then restart.

   ```sh
   ssh root@api.quervia.de 'cd /opt/open-maps/backend && docker compose -f compose.proxy.yaml --env-file proxy.env exec -T proxy caddy validate --config /etc/caddy/Caddyfile && docker compose -f compose.proxy.yaml --env-file proxy.env restart proxy'
   ```

   After a restart that follows `differ`, run the check again: it still says `differ` while the container keeps the old inode, then `up -d --force-recreate proxy` is needed (it recreates only the proxy).
4. Restart only the other affected services, e.g. `ssh root@api.quervia.de 'cd /opt/open-maps/backend && docker compose -f compose.yaml -p open-maps-app up -d --build gateway'`.

If a call in this form is still blocked, report the exact command and the classifier's reason instead of rephrasing it until it passes.
