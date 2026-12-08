# Quervia backend

Everything the app and the website talk to, as one Docker Compose stack behind one gateway:

| Service | Does | Built on |
| --- | --- | --- |
| `gateway` | The API (`/status`, `/search`, `/route`, `/transit`, `/trips`, `/departures`, `/place`, `/locate`, `/tiles/…`), rate limits, no logs | Python (`server.py`) |
| `tiles` | World vector tiles | Martin, tiles from OpenFreeMap |
| `search` | Places and addresses in Germany | Photon |
| `bicycle`, `car` | Routes in Germany | GraphHopper |
| `transit` | Public transport in Germany, bike & ride, bike sharing | MOTIS |
| `realtime-fetch`, `realtime` | Delays and cancellations from gtfs.de | Python (`realtime.py`) |
| `rental-fetch` | Bike sharing (nextbike, Call a Bike) | Python (`rental.py`) |
| `edge`, `proxy` | Loopback port and HTTPS with Let's Encrypt | socat, Caddy (`compose.proxy.yaml`) |

Only `realtime-fetch`, `rental-fetch`, `traffic-fetch` and the proxy reach the internet; the gateway and everything behind it sit in an
internal network. No service writes request logs. [docs/operations-privacy.md](../docs/operations-privacy.md)
explains logs, backups and the hoster's trust boundary.

## What you need

- Debian 12/13 or Ubuntu 24.04, amd64 or arm64, with Docker Compose and Python 3.11+. `server_setup.sh` prepares a
  fresh server (Docker, firewall, automatic updates, the update timer); read it before running it as root.
- For all of Germany: 32 GB RAM and about 250 GB SSD. A first build downloads roughly 100 GB and takes a few hours.
- A domain with two names pointing to the server if you want HTTPS: one for the API, one for the website.

Germany is the only area the data builds support today. A smaller region to start with would be a welcome contribution.

## First data release

On the server, from the repository root (in `tmux`: a build outlives an SSH session only there):

```sh
python3 backend/data_release.py build --new-bicycle-graph   # prints the release id
python3 backend/data_release.py validate <ID>    # starts it next to the live stack on port 18751 and checks samples
python3 backend/data_release.py activate <ID>    # switches the stack over
curl http://127.0.0.1:18750/status
```

Car routing is optional: `build --new-car-graph --keep-active-base`, then `validate` and `activate`. The rough start
position (`/locate`) needs `python3 backend/geoip.py build` once. `rollback` switches back to the previous release,
`status` and `prune` show and clean up releases. A release is described by its `manifest.json`, whose format only `release.py` knows: `build`
writes it and the gateway reads it through that module. After the first release, `systemctl enable --now open-maps-update.timer`
keeps timetables, map data and search fresh.

## HTTPS and the website

```sh
cp backend/proxy.env.example backend/proxy.env     # fill in your names and the hash
npm --prefix web ci && npm --prefix web run build   # needs web/operator.json, see the main README
docker compose -f backend/compose.proxy.yaml --env-file backend/proxy.env up -d
```

The proxy serves the API on `OPEN_MAPS_HOST`, the website on `OPEN_MAPS_WEB_HOST` with the API under `/api/`, and gets
certificates from Let's Encrypt. Build the app with `-PquerviaEndpoint=https://<OPEN_MAPS_HOST>`.

## More

- [docs/hosting.md](../docs/hosting.md): sizing, costs, operation, live data, measuring, rate limits.
- Tests: `python3 -m unittest discover -s backend/tests`.
- The service at `api.quervia.de` is run for the Quervia app and website; please run your own for other apps.
