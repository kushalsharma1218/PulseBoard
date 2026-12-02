# Using Pulseboard

This guide takes you from nothing to a monitored website with alerts and a public status page, on your own
machine. Commands are shown for Windows PowerShell; macOS and Linux `curl` versions are at the end.

For how it works inside, see [design/HLD.md](design/HLD.md) and [design/LLD.md](design/LLD.md).

## 1. What you need

- Docker Desktop, running, with about 6 GB of memory available.
- Free local ports: 5432, 6379, 9092, 9042, 9200, 8081 (Keycloak), 8080 (API), 9080 (metrics), 9090 and 9091
  (probe agent). If another project already uses 5432 or 6379, see [Troubleshooting](#10-troubleshooting).
- To build from source or run tests: JDK 21 and Maven.

## 2. Start everything

From the repository root:

```powershell
docker compose --profile app up -d --build
```

The first run builds the two images and downloads the infrastructure, which takes several minutes. Cassandra is
the slowest to start; the control-plane waits for it and starts by itself.

Wait until this prints `{"status":"UP"}`:

```powershell
Invoke-RestMethod http://localhost:9080/actuator/health/readiness
```

## 3. Sign in

Pulseboard uses Keycloak. The local setup has a demo user, `demo` with password `demo`. Get a token (valid for
5 minutes; run this again when calls start returning 401):

```powershell
$tok = (Invoke-RestMethod -Method Post http://localhost:8081/realms/pulseboard/protocol/openid-connect/token `
  -Body @{ grant_type = 'password'; client_id = 'pulseboard-api'; username = 'demo'; password = 'demo' }).access_token
$h = @{ Authorization = "Bearer $tok" }
```

To add more users, open the Keycloak admin console at http://localhost:8081 (local admin login `admin` / `admin`),
pick the `pulseboard` realm and add a user with a first name, last name, email and password. Each user sees only
their own monitors and pages.

## 4. Add a monitor

```powershell
$m = Invoke-RestMethod -Method Post http://localhost:8080/api/monitors -Headers $h -ContentType 'application/json' -Body (@{
  name = 'My website'
  url = 'https://example.com'
  intervalSeconds = 30          # 10 to 86400
  regions = @('us-east')        # the local stack runs one agent, us-east
  expectedStatus = 200          # optional, default 200
} | ConvertTo-Json)
$m
```

| Field | Required | Default | Notes |
|---|---|---|---|
| `name` | yes | | Shown on status pages |
| `url` | yes | | `http` or `https`, must be a public address. Private, loopback and cloud metadata addresses are rejected |
| `method` | no | `GET` | `GET`, `HEAD`, `POST` or `PUT` |
| `expectedStatus` | no | 200 | Any other status counts as down |
| `intervalSeconds` | no | 30 | 10 to 86400 |
| `regions` | no | `["us-east"]` | One check per region per interval |
| `enabled` | no | true | Set false to pause |

Manage monitors:

```powershell
Invoke-RestMethod http://localhost:8080/api/monitors -Headers $h                          # list
Invoke-RestMethod http://localhost:8080/api/monitors/$($m.id) -Headers $h                 # one
Invoke-RestMethod -Method Put http://localhost:8080/api/monitors/$($m.id) -Headers $h -ContentType 'application/json' `
  -Body (@{ name = 'My website'; url = 'https://example.com'; enabled = $false } | ConvertTo-Json)   # pause
Invoke-RestMethod -Method Delete http://localhost:8080/api/monitors/$($m.id) -Headers $h  # delete
```

On `PUT`, `name` and `url` are always required; any other field you leave out keeps its current value.

## 5. See check results

After one or two intervals:

```powershell
Invoke-RestMethod "http://localhost:8080/api/monitors/$($m.id)/history?limit=10" -Headers $h |
  Format-Table region, up, statusCode, latencyMs, error, checkedAt
```

Optional query parameters: `from` and `to` (ISO times such as `2026-12-03T10:00:00Z`) and `limit` (default 100).
History is kept for 90 days.

## 6. Incidents

An incident **opens** when a monitor fails 3 times within 2 minutes, and **resolves** when every region that
reported in the last 5 minutes is up again.

```powershell
Invoke-RestMethod http://localhost:8080/api/monitors/$($m.id)/incidents -Headers $h
```

To see one happen, create a monitor that is sure to fail, for example `expectedStatus = 500` on
`https://example.com`, with `intervalSeconds = 10`. Within about 30 seconds it shows an `OPEN` incident. Change
`expectedStatus` back to 200 and it resolves.

## 7. Public status page

Pick a slug (3 to 63 characters: lowercase letters, digits, `-`) and the monitors to show (up to 50; up to 20
pages per user):

```powershell
Invoke-RestMethod -Method Post http://localhost:8080/api/status-pages -Headers $h -ContentType 'application/json' `
  -Body (@{ slug = 'acme-status'; title = 'Acme Status'; monitorIds = @($m.id) } | ConvertTo-Json)
```

Anyone can now open it, no sign-in needed:

- Page data: http://localhost:8080/status/acme-status
- Live updates (Server-Sent Events): http://localhost:8080/status/acme-status/stream

The page shows each monitor's name and state (`UP`, `DEGRADED`, `DOWN`, `UNKNOWN`) and never the URL. A browser
page can follow it live with:

```js
new EventSource('/status/acme-status/stream')
  .addEventListener('status', e => render(JSON.parse(e.data)));
```

List or delete your pages: `GET /api/status-pages`, `DELETE /api/status-pages/{slug}`.

## 8. Alerts

Alerts go to one webhook that the operator sets. Add these to the `control-plane` service's `environment` in
`docker-compose.yml` (or the `pulseboard-secrets` Secret on Kubernetes) and restart it:

```yaml
ALERT_WEBHOOK_URL: https://hooks.example.com/pulseboard
ALERT_WEBHOOK_SECRET: a-long-random-string
```

```powershell
docker compose --profile app up -d control-plane
```

Each incident change is POSTed as JSON:

```json
{"type":"incident.opened","incidentId":"…","monitorId":"…","monitorName":"My website",
 "monitorUrl":"https://example.com","openedAt":"…","at":"…"}
```

`type` is `incident.opened` or `incident.resolved`. Two headers matter to the receiver:

- `Idempotency-Key`: the same value on every retry of one alert. Delivery is at-least-once, so ignore keys you
  have already handled.
- `X-Pulseboard-Signature: sha256=<hex>`: HMAC-SHA256 of the raw body with your secret. Recompute it and compare
  before trusting the request.

Failed deliveries retry with growing waits for up to 10 attempts; the metric
`pulseboard_outbox_rows{status="failed"}` counts alerts that gave up.

## 9. GraphQL and search

```powershell
$q = @{ query = '{ searchMonitors(query: "websit") { name url latestResult { up latencyMs } incidents(limit: 3) { status openedAt } } }' } | ConvertTo-Json
Invoke-RestMethod -Method Post http://localhost:8080/graphql -Headers $h -ContentType 'application/json' -Body $q |
  ConvertTo-Json -Depth 6
```

Queries: `monitors(limit, offset)`, `monitor(id)`, `searchMonitors(query, limit)`. Search tolerates typos and
partial words and only returns your monitors.

## 10. Troubleshooting

| Symptom | Fix |
|---|---|
| `port is already allocated` for 5432 or 6379 | Another project uses the port. Stop it, or create `docker-compose.override.yml` with `services: { postgres: { ports: !reset [] }, redis: { ports: !reset [] } }`; the app still reaches them inside Docker |
| Readiness stays down for minutes | `docker compose logs control-plane`. On a cold start Cassandra can take 1 to 2 minutes |
| 401 from the API | Token expired; repeat step 3 |
| 400 `url` rejected | The address is private, loopback or not http(s); only public sites can be monitored |
| Results show `no probe agent for region` | The local stack only runs `us-east` |
| Login says "Account is not fully set up" | The Keycloak user needs first name, last name and email set |

## 11. Metrics and stopping

- Control-plane metrics: http://localhost:9080/actuator/prometheus
- Probe agent metrics: http://localhost:9091/metrics

Stop everything (add `-v` to also delete data):

```powershell
docker compose --profile app down
```

## macOS / Linux equivalents

```bash
TOK=$(curl -s -d 'grant_type=password&client_id=pulseboard-api&username=demo&password=demo' \
  http://localhost:8081/realms/pulseboard/protocol/openid-connect/token | jq -r .access_token)
curl -s -H "Authorization: Bearer $TOK" -H 'Content-Type: application/json' \
  -d '{"name":"My website","url":"https://example.com","intervalSeconds":30}' http://localhost:8080/api/monitors
curl -s -H "Authorization: Bearer $TOK" "http://localhost:8080/api/monitors/<id>/history?limit=10"
curl -N http://localhost:8080/status/acme-status/stream
```

## Deploying to Kubernetes

See the Kubernetes section of the [README](../README.md#deploying-to-kubernetes): build and push both images, create the
secrets from `k8s/secret.example.yaml`, point `k8s/configmap.yaml` at your databases, then
`kubectl apply -k k8s/`.
