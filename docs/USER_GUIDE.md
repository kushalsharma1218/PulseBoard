# Using Pulseboard

This guide takes you from nothing to a monitored website with alerts and a public status page, on your own
machine. Commands are shown for Windows PowerShell; macOS and Linux `curl` versions are at the end.

For how it works inside, see [design/HLD.md](design/HLD.md) and [design/LLD.md](design/LLD.md).

## 1. What you need

- Docker Desktop, running, with about 6 GB of memory available.
- Free local ports: 5432, 6379, 9092, 9042, 9200, 8081 (Keycloak), 8025 (local mail inbox), 8080 (API), 9080
  (metrics), 9090 and 9091 (probe agent). If another project already uses 5432 or 6379, see [Troubleshooting](#11-troubleshooting).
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

## 3. Create an account

Anyone can sign up:

1. Open http://localhost:8081/realms/pulseboard/account and click **Sign in**, then **Register**.
2. Fill in a username, email, name and a password of at least 10 characters.
3. Keycloak sends a verification email. Locally every email lands in the Mailpit inbox at http://localhost:8025.
   Open it and click the link.

The account can now use the API. Each user only ever sees their own monitors, incidents, status pages and webhook.
Forgotten passwords can be reset from the same sign-in page.

There is also a ready-made demo user, `demo` with password `pulseboard-demo`, if you want to skip this step.

## 4. Sign in

Get a token with your username (or email) and password. It is valid for 5 minutes; run this again when calls start
returning 401:

```powershell
$tok = (Invoke-RestMethod -Method Post http://localhost:8081/realms/pulseboard/protocol/openid-connect/token `
  -Body @{ grant_type = 'password'; client_id = 'pulseboard-api'; username = 'demo'; password = 'pulseboard-demo' }).access_token
$h = @{ Authorization = "Bearer $tok" }
```

Five wrong passwords in a row lock the account for a minute, and the wait grows with further failures.

## 5. Add a monitor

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

## 6. See check results

After one or two intervals:

```powershell
Invoke-RestMethod "http://localhost:8080/api/monitors/$($m.id)/history?limit=10" -Headers $h |
  Format-Table region, up, statusCode, latencyMs, error, checkedAt
```

Optional query parameters: `from` and `to` (ISO times such as `2026-12-03T10:00:00Z`) and `limit` (default 100).
History is kept for 90 days.

## 7. Incidents

An incident **opens** when a monitor fails 3 times within 2 minutes, and **resolves** when every region that
reported in the last 5 minutes is up again.

```powershell
Invoke-RestMethod http://localhost:8080/api/monitors/$($m.id)/incidents -Headers $h
```

To see one happen, create a monitor that is sure to fail, for example `expectedStatus = 500` on
`https://example.com`, with `intervalSeconds = 10`. Within about 30 seconds it shows an `OPEN` incident. Change
`expectedStatus` back to 200 and it resolves.

## 8. Public status page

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

## 9. Alerts

### Your own webhook

Register a URL and Pulseboard POSTs to it whenever one of your monitors opens or resolves an incident. It works with
anything that accepts a JSON POST: your own endpoint, a Slack or Teams bridge, an automation tool, and so on.

```powershell
$wh = Invoke-RestMethod -Method Put http://localhost:8080/api/alert-webhook -Headers $h -ContentType 'application/json' `
  -Body (@{ url = 'https://hooks.example.com/pulseboard' } | ConvertTo-Json)
$wh.secret    # whsec_...  save this now, it is only shown once
```

The URL must be `https` and point at a public address. The response includes a signing secret, which is only
shown when the webhook is first created.

| Call | What it does |
|---|---|
| `GET /api/alert-webhook` | Shows your webhook URL (never the secret) |
| `PUT /api/alert-webhook` | Creates it, or changes the URL and keeps the secret |
| `POST /api/alert-webhook/rotate-secret` | Issues a new secret and returns it |
| `DELETE /api/alert-webhook` | Removes it; alerts not yet sent are dropped |

### What arrives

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

Checking the signature in PowerShell:

```powershell
$hmac = [System.Security.Cryptography.HMACSHA256]::new([Text.Encoding]::UTF8.GetBytes($secret))
'sha256=' + ([BitConverter]::ToString($hmac.ComputeHash([Text.Encoding]::UTF8.GetBytes($rawBody))) -replace '-', '').ToLower()
```

Failed deliveries are retried with growing waits for up to 10 attempts. Your endpoint should answer with a 2xx
within 15 seconds; redirects are not followed.

### Operator webhook

Whoever runs Pulseboard can also receive a copy of every alert, for all users, by setting these on the
`control-plane` service in `docker-compose.yml` (or in the `pulseboard-secrets` Secret on Kubernetes):

```yaml
ALERT_WEBHOOK_URL: https://hooks.example.com/pulseboard-ops
ALERT_WEBHOOK_SECRET: a-long-random-string
```

The metric `pulseboard_outbox_rows{status="failed"}` counts alerts that ran out of retries.

## 10. GraphQL and search

```powershell
$q = @{ query = '{ searchMonitors(query: "websit") { name url latestResult { up latencyMs } incidents(limit: 3) { status openedAt } } }' } | ConvertTo-Json
Invoke-RestMethod -Method Post http://localhost:8080/graphql -Headers $h -ContentType 'application/json' -Body $q |
  ConvertTo-Json -Depth 6
```

Queries: `monitors(limit, offset)`, `monitor(id)`, `searchMonitors(query, limit)`. Search tolerates typos and
partial words and only returns your monitors.

## 11. Troubleshooting

| Symptom | Fix |
|---|---|
| `port is already allocated` for 5432 or 6379 | Another project uses the port. Stop it, or create `docker-compose.override.yml` with `services: { postgres: { ports: !reset [] }, redis: { ports: !reset [] } }`; the app still reaches them inside Docker |
| Readiness stays down for minutes | `docker compose logs control-plane`. On a cold start Cassandra can take 1 to 2 minutes |
| 401 from the API | Token expired; repeat step 4 |
| 400 `url` rejected | The address is private, loopback or not http(s); only public sites can be monitored |
| Results show `no probe agent for region` | The local stack only runs `us-east` |
| Login says "Account is not fully set up" | The email is not verified yet; open the link in the Mailpit inbox at http://localhost:8025 |
| `PUT /api/alert-webhook` returns 400 | The URL is not `https`, or it points at a private or internal address |

## 12. Metrics and stopping

- Control-plane metrics: http://localhost:9080/actuator/prometheus
- Probe agent metrics: http://localhost:9091/metrics

Stop everything (add `-v` to also delete data):

```powershell
docker compose --profile app down
```

## macOS / Linux equivalents

```bash
TOK=$(curl -s -d 'grant_type=password&client_id=pulseboard-api&username=demo&password=pulseboard-demo' \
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
