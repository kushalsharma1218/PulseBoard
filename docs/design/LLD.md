# Pulseboard: Low-Level Design

Companion to [HLD.md](HLD.md). Class, table, topic and key names below match the code.

## 1. Modules and packages

```mermaid
flowchart LR
    subgraph api["probe-api"]
        proto["probe.proto<br/>Probe.Check"]
        ap["net.AddressPolicy"]
    end
    subgraph agent["probe-agent"]
        ps["ProbeService"] --> hc["HttpChecker"]
        hc --> ap
        app["ProbeAgentApplication<br/>TLS / mTLS config"]
        ms["MetricsServer<br/>/metrics /healthz"]
    end
    subgraph cp["control-plane (io.pulseboard.*)"]
        monitor["monitor"] --> security["security"]
        scheduler["scheduler"] --> results["results"]
        results --> history["history"]
        results --> incident["incident"]
        incident --> alert["alert"]
        incident --> status["status"]
        monitor --> search["search"]
        graphql["graphql"] --> monitor
        graphql --> history
        graphql --> incident
        graphql --> search
        observability["observability"]
        webpkg["web"]
    end
    subgraph ui["web (React, built into META-INF/resources)"]
        pages["pages: Monitors, MonitorDetail,<br/>MonitorEditor, StatusPages,<br/>Alerts, PublicStatus"]
        apiclient["api.ts"] --> pages
        auth["auth.ts<br/>oidc-client-ts, PKCE"]
    end
    webpkg -- "serves" --> ui
    apiclient -- "REST, GraphQL" --> monitor
    scheduler -- "gRPC" --> ps
    monitor --> ap
```

| Package | Key classes | Job |
|---|---|---|
| `monitor` | `Monitor`, `MonitorController`, `MonitorRequest`, `UrlPolicy`, `@SafeUrl` | Monitor CRUD scoped to the owner; URL validation |
| `security` | `SecurityConfig` | JWT resource server; public `/status/**` and app files; Content-Security-Policy; actuator only on the management port |
| `web` | `WebController`, `WebProperties`, `ApiErrors` | Serves the browser app and `/config.json`; error bodies with field messages |
| `scheduler` | `CheckScheduler`, `FencedLock`, `ProbeClient`, `ProbeProperties` | Tick-based scheduling, Redis fencing, gRPC calls to agents |
| `results` | `ResultPublisher`, `KafkaTopics` | Publish `CheckResult` JSON to `check-results` |
| `history` | `ResultConsumer`, `ResultStore`, `CassandraSchema`, `HistoryController` | Write and read Cassandra history |
| `incident` | `IncidentTopology`, `IncidentProcessor`, `IncidentWriter`, `IncidentQueries` | Windowed detection, persistence, queries |
| `alert` | `Outbox`, `OutboxRelay`, `WebhookNotifier`, `OwnerWebhooks`, `WebhookSettingsController`, `AlertProperties` | Transactional outbox, user webhooks and delivery |
| `status` | `StatusService`, `StatusStreams`, `StatusPublisher`, `PublicStatusController`, `StatusPageController` | Public pages, SSE, cross-instance fan-out |
| `search` | `MonitorIndexer`, `SearchSync` | Elasticsearch index kept in step after commit |
| `graphql` | `MonitorGraphqlController` | Owner-scoped GraphQL resolvers |
| `observability` | `CheckMetrics`, `AlertMetrics`, `GaugeConfig` | Prometheus meters with bounded labels |

## 2. Data model

### 2.1 PostgreSQL (Flyway V1 to V6)

```mermaid
erDiagram
    monitors ||--o{ incidents : "has"
    incidents ||--o{ alert_outbox : "produces"
    owner_webhooks ||--o{ alert_outbox : "OWNER rows go to"
    status_pages ||--o{ status_page_monitors : "lists"
    monitors ||--o{ status_page_monitors : "shown on"

    monitors {
        uuid id PK
        varchar owner_id "JWT sub, indexed"
        varchar name
        varchar url "validated by UrlPolicy"
        varchar method "GET HEAD POST PUT"
        int expected_status
        int interval_seconds "10 to 86400"
        varchar regions "comma separated"
        boolean enabled
        timestamptz created_at
        text request_headers "AES-GCM sealed by HeaderVault"
        varchar request_header_names "names only, comma separated"
        varchar body_contains "optional"
        int slow_after_ms "optional"
    }
    incidents {
        uuid id PK "chosen by the stream processor"
        uuid monitor_id "indexed with opened_at"
        varchar status "OPEN or RESOLVED"
        timestamptz opened_at
        timestamptz resolved_at
    }
    alert_outbox {
        uuid id PK
        uuid incident_id "unique with type and destination"
        uuid monitor_id
        varchar type "incident.opened or incident.resolved"
        varchar destination "OPERATOR or OWNER"
        varchar owner_id "set for OWNER rows"
        text payload "JSON body"
        varchar status "PENDING SENT FAILED CANCELLED"
        int attempts
        timestamptz next_attempt_at "due time and claim lease"
        text last_error
        timestamptz sent_at
    }
    owner_webhooks {
        varchar owner_id PK "JWT sub"
        text url "https, public"
        varchar secret "whsec_ + 64 hex"
        timestamptz updated_at
    }
    status_pages {
        uuid id PK
        varchar slug UK
        varchar title
        varchar owner_id
    }
    status_page_monitors {
        uuid page_id PK
        uuid monitor_id PK
        int position
    }
```

`UNIQUE (incident_id, type, destination)` on `alert_outbox` means a replayed incident event cannot enqueue a
second alert for the same destination.

### 2.2 Cassandra

```sql
CREATE TABLE pulseboard.check_results (
    monitor_id uuid, day date, ts timestamp, region text,
    up boolean, status_code int, latency_ms bigint, error text,
    PRIMARY KEY ((monitor_id, day), ts, region)
) WITH CLUSTERING ORDER BY (ts DESC, region ASC)
  AND default_time_to_live = 7776000;   -- 90 days (pulseboard.cassandra.ttl-days)
```

Partitioning by `(monitor_id, day)` bounds partition size: one check every 10 s across 3 regions is about 26k rows
a day. A history query walks day partitions newest first and stops at the requested limit.

### 2.3 Kafka

| Topic | Key | Value | Producer | Consumers (group) |
|---|---|---|---|---|
| `check-results` (6 partitions) | monitor id | `CheckResult` JSON | `ResultPublisher` (idempotent, `acks=all`) | `history-writer`, streams app `pulseboard-incidents` |
| `incident-events` | monitor id | `IncidentEvent` JSON (`OPEN` or `RESOLVED`) | streams app | `incident-writer` |

Keying by monitor id keeps each monitor's events in order on one partition.

### 2.4 Redis

| Key / channel | Type | Purpose |
|---|---|---|
| `lock:{monitorId}:{region}:{tick}` | string with TTL (`interval` s) | Who runs this tick |
| `fence:{monitorId}:{region}` | counter | Ever-increasing fencing token |
| `committed:{monitorId}:{region}` | string | Highest token whose result was accepted |
| `pulseboard:status-updates` | pub/sub channel | Monitor id whose public state changed |

## 3. Scheduling with fencing tokens

`tick = epochSeconds / intervalSeconds`. Every instance polls every 5 s, but only the lock winner for a tick runs it.

```mermaid
sequenceDiagram
    autonumber
    participant S as CheckScheduler (any instance)
    participant R as Redis
    participant A as probe-agent (region)
    participant K as Kafka check-results

    S->>R: ACQUIRE lua: lock:{m}:{r}:{tick}, fence:{m}:{r}, ttl
    alt lock already exists
        R-->>S: -1 (someone else runs this tick)
    else free
        R-->>S: token T (INCR fence)
        S->>A: Check(url, method, expected, timeout) over mTLS
        A-->>S: up, status, latencyMs, error, region
        S->>R: COMMIT lua: committed:{m}:{r}, T
        alt T > last committed
            R-->>S: 1
            S->>K: publish CheckResult (key = monitorId)
        else T is stale (holder paused past TTL)
            R-->>S: 0
            S->>S: drop result, count pulseboard_checks_stale_total
        end
    end
```

Lua scripts (atomic on Redis):

```lua
-- ACQUIRE  KEYS = lock, fence   ARGV = ttlMillis
if redis.call('EXISTS', KEYS[1]) == 1 then return -1 end
local t = redis.call('INCR', KEYS[2])
redis.call('SET', KEYS[1], t, 'PX', ARGV[1])
return t

-- COMMIT   KEYS = committed     ARGV = token
local c = redis.call('GET', KEYS[1])
if c and tonumber(c) >= tonumber(ARGV[1]) then return 0 end
redis.call('SET', KEYS[1], ARGV[1])
return 1
```

All jobs in one poll run in parallel on virtual threads (`invokeAll`). A region with no configured agent yields a
`down` result with "no probe agent", so a missing agent shows up as a problem instead of passing silently.

## 4. Probe agent check

```mermaid
sequenceDiagram
    autonumber
    participant CP as control-plane
    participant PS as ProbeService
    participant HC as HttpChecker
    participant DNS as Filtering DNS resolver (in HttpChecker)
    participant T as Target

    CP->>PS: Check(url, method, expected_status, timeout_ms, headers, body_contains, slow_after_ms)
    PS->>HC: check(spec)
    HC->>DNS: resolve(host)
    alt any resolved IP not public
        DNS-->>HC: UnknownHostException("blocked address")
        HC-->>PS: down, error "blocked address"
    else all public
        DNS-->>HC: addresses (the connection uses these exact IPs)
        HC->>T: HTTP request with any custom headers, hard deadline <= 30 s,<br/>up to 3 redirects (none when headers are set; each hop resolved and filtered again)
        T-->>HC: status code, then the first 1 MB of the body only if body_contains is set
        HC-->>PS: up = status == expected and not slower than slow_after_ms and body contains the text
    end
    PS-->>CP: CheckResponse + region
```

Checking inside the resolver closes the DNS-rebinding gap: the IP that was checked is the IP connected to.
`AddressPolicy.isPublic` rejects loopback, private, link-local (including 169.254.169.254), CGNAT, multicast,
reserved, unique-local IPv6, and NAT64 / 6to4 / IPv4-mapped forms of those.

Custom headers usually carry an API key or token, so:

- `HeaderVault` seals them with AES-256-GCM before they are stored, using `MONITOR_SECRETS_KEY` and the monitor id
  as associated data (a sealed value copied to another row does not open). The API returns header names only.
- `HeaderRules` (in `probe-api`) is checked by both the control plane when saving and the agent before sending: at
  most 10, valid names, no line breaks in values, and no `Host`, `Content-Length`, `Connection` or other headers
  that change how the request is sent.
- A check with headers does not follow redirects, so they cannot be passed on to another host.
- If the saved headers cannot be decrypted (for example after a key change) the control plane records a failed
  check without calling the agent, rather than checking without them.
- A watchdog cancels each check at its deadline, so a target trickling its body cannot hold an agent thread.

## 5. Incident detection (Kafka Streams)

```mermaid
flowchart LR
    src[["check-results"]] --> f["filter: up == false"]
    f --> g["groupByKey (monitorId)"]
    g --> w["SlidingWindows<br/>120 s, grace 30 s"]
    w --> c["count -> Signal FAILURES(n)"]
    src --> r["map -> Signal RESULT(r)"]
    c --> m["merge"]
    r --> m
    m --> p["IncidentProcessor<br/>state store: incident-state"]
    p --> out[["incident-events"]]
```

`IncidentProcessor` keeps one `IncidentState` per monitor: the open incident (id, openedAt) and the latest
`(up, at)` per region.

```mermaid
stateDiagram-v2
    [*] --> Healthy
    Healthy --> Open: FAILURES signal with n >= failureThreshold (3)<br/>emit OPEN (new incident id)
    Open --> Open: more failures (no new event)
    Open --> Healthy: RESULT signal and every region seen in the<br/>last staleRegionSeconds (300) is up<br/>emit RESOLVED
    Healthy --> Healthy: RESULT signal (update region state)
```

Ignoring regions that have not reported for 300 s stops a removed region from blocking recovery forever.

## 6. Incident persistence, outbox and status fan-out

```mermaid
sequenceDiagram
    autonumber
    participant K as Kafka incident-events
    participant W as IncidentWriter (@Transactional)
    participant DB as PostgreSQL
    participant P as StatusPublisher
    participant R as Redis pub/sub
    participant SS as StatusStreams (every instance)
    participant V as SSE viewers

    K->>W: IncidentEvent JSON
    W->>DB: BEGIN
    alt OPEN
        W->>DB: INSERT incident ... ON CONFLICT (id) DO NOTHING
    else RESOLVED
        W->>DB: upsert, set RESOLVED only if not already resolved
    end
    alt row changed (not a replay)
        W->>DB: INSERT alert_outbox: OPERATOR row if configured,<br/>OWNER row if the owner has a webhook<br/>(Propagation.MANDATORY, same tx)
        W->>P: monitorChanged(id) -> registered as afterCommit
    end
    W->>DB: COMMIT
    P->>R: PUBLISH pulseboard:status-updates monitorId
    R-->>SS: message (all instances)
    SS->>SS: pages showing this monitor -> invalidate cache, rebuild view
    SS-->>V: event: status, data: StatusPageView
```

Replays are safe: the incident id comes from the event, so a redelivered event changes no row and enqueues nothing.

## 7. Alert delivery

```mermaid
sequenceDiagram
    autonumber
    participant Rel as OutboxRelay (every 2 s, any instance)
    participant DB as PostgreSQL
    participant N as WebhookNotifier
    participant H as Webhook receiver

    Rel->>DB: UPDATE ... SET next_attempt_at = now() + lease<br/>WHERE id IN (SELECT ... PENDING AND due<br/>ORDER BY created_at LIMIT batch FOR UPDATE SKIP LOCKED)<br/>RETURNING rows
    par each claimed row on its own virtual thread (outside any transaction)
        Rel->>DB: OWNER row: read url and secret from owner_webhooks
        alt webhook removed (or operator webhook unset)
            Rel->>DB: status = CANCELLED
        end
        Rel->>N: deliver(row, target)
        N->>N: resolve host; any non-public IP -> fail with "blocked address" (OWNER rows)
        N->>H: POST payload, no redirects<br/>Idempotency-Key: row id<br/>X-Pulseboard-Signature: sha256=HMAC(target secret, body)
        alt 2xx
            Rel->>DB: status = SENT, sent_at = now()
        else circuit open (no call made)
            Rel->>DB: next_attempt_at = now() + circuitOpenSeconds (attempts unchanged)
        else error / non-2xx
            Rel->>DB: attempts + 1, backoff 5 s x 2^(n-1) up to 300 s
            Note over Rel,DB: attempts >= maxAttempts (10) -> status = FAILED
        end
    end
```

```mermaid
stateDiagram-v2
    [*] --> PENDING: enqueued in incident tx
    PENDING --> PENDING: claimed (lease) / retry with backoff / deferred by open circuit
    PENDING --> SENT: 2xx
    PENDING --> FAILED: maxAttempts reached (dead letter)
    PENDING --> CANCELLED: destination no longer configured
    SENT --> [*]
    CANCELLED --> [*]
    FAILED --> [*]
```

The Resilience4j stack is `Retry(CircuitBreaker(httpCall))`: 3 quick in-process tries per attempt (200 ms apart),
and a count-based breaker that opens after repeated failures so a dead receiver is not hammered. Breakers come
from a registry keyed by destination (`alert-webhook` for the operator, `owner:<sub>` for each user), so one
user's failing endpoint only defers their own alerts. Connect timeout is 5 s and the socket timeout 10 s, and on
top of that every attempt has a hard 15 s deadline: a watchdog aborts the request when it runs out, so a receiver
that trickles its response a byte at a time cannot hold a delivery open. The relay also waits for its batch only
until the worst case of all retries hitting that deadline, then abandons what is left; those rows are retried
when their lease expires.

User webhooks go through a separate Apache HttpClient whose `DnsResolver` rejects any resolved address that
`AddressPolicy.isPublic` refuses, the same filter the probe agent uses.

Webhook body:

```json
{"type":"incident.opened","incidentId":"…","monitorId":"…","monitorName":"API",
 "monitorUrl":"https://example.com","openedAt":"2026-12-02T15:43:11Z","at":"2026-12-02T15:43:11Z"}
```

## 8. Public status pages and SSE

```mermaid
sequenceDiagram
    autonumber
    participant B as Browser
    participant C as PublicStatusController
    participant SS as StatusStreams
    participant Svc as StatusService

    B->>C: GET /status/{slug}/stream (Accept: text/event-stream)
    C->>C: validate slug format
    C->>SS: subscribe(slug)
    SS->>Svc: view(slug) (404 if no page)
    SS->>SS: caps per instance: page 500, owner 1000, total 5000, else 503
    Note over SS,B: stream closes after 10 min, EventSource reconnects
    SS-->>B: event: status (snapshot)
    loop every 15 s
        SS-->>B: comment "hb" (keeps proxies open)
    end
    Note over SS,B: on incident change -> latest-wins slot per viewer,<br/>serial drain per viewer, so a slow client only delays itself
```

`StatusService` builds the view from the page's monitors: latest Cassandra result in the last 10 minutes plus
open incidents. It is cached for 5 s per slug because the endpoint is anonymous. Monitor state is:

| State | Rule |
|---|---|
| `DOWN` | an incident is open |
| `DEGRADED` | latest result in the last 10 min is down, no incident yet |
| `UP` | latest result is up |
| `UNKNOWN` | no result in the last 10 min |

Overall state: any `DOWN` gives DOWN, otherwise any `DEGRADED` gives DEGRADED, all `UNKNOWN` gives UNKNOWN,
otherwise UP.

## 9. Search

```mermaid
sequenceDiagram
    autonumber
    participant MC as MonitorController (@Transactional)
    participant DB as PostgreSQL
    participant SY as SearchSync
    participant ES as Elasticsearch
    participant GQ as GraphQL searchMonitors

    MC->>DB: insert / update / delete monitor
    MC->>MC: publish MonitorChanged(id)
    DB-->>MC: COMMIT
    MC-->>SY: AFTER_COMMIT event
    SY->>ES: index or delete doc (failure only logged)
    GQ->>ES: bool(owner filter, multi_match name^3,url fuzziness AUTO + prefix)
    ES-->>GQ: ids
    GQ->>DB: findAllById(ids), keep only this owner's
    GQ-->>GQ: drop stale ids, keep ES ranking
```

On startup the index is rebuilt from Postgres (`reindexAll`), which repairs any drift.

## 10. Web app

The `web` Maven module runs `npm ci`, `vite build` and `vitest` through frontend-maven-plugin with a pinned Node
20, and writes the build to `META-INF/resources`, which Spring Boot serves from the control-plane jar.

| Path | Served as |
|---|---|
| `/`, `/app`, `/app/**` | `index.html`; the React router picks the screen |
| `/status/{slug}` with `Accept: text/html` | `index.html`, which renders the public page and opens the SSE stream |
| `/status/{slug}` with `Accept: application/json` | `StatusPageView` JSON, as before |
| `/config.json` | `{oidcAuthority, clientId, regions}` so the same build works in any environment |
| `/assets/**`, `/favicon.svg` | Hashed build output |

Sign-in uses the Keycloak client `pulseboard-web` (public, authorization code with PKCE S256, no password
grant). Tokens live in `sessionStorage` and are refreshed with the refresh token before they expire. Every call
sends `Authorization: Bearer`; a 401 sends the user back through sign-in. The Content-Security-Policy allows only
`'self'` scripts and styles, and network calls to the API and the Keycloak origin, so the UI draws charts with SVG
attributes rather than inline styles.

The monitor list loads everything with one GraphQL query (`monitors { latestResult incidents(limit: 1) }`) and the
last 30 checks per monitor from `/history` for the check strip. It refreshes every 30 seconds.

## 11. API reference

| Method and path | Auth | Notes |
|---|---|---|
| `POST /api/monitors` | JWT | Body `MonitorRequest`; 400 on unsafe URL |
| `GET /api/monitors`, `GET/PUT/DELETE /api/monitors/{id}` | JWT | Others' ids give 404 |
| `GET /api/monitors/{id}/history?from=&to=&limit=` | JWT | Newest first, from Cassandra |
| `GET /api/monitors/{id}/incidents` | JWT | Latest 100 |
| `POST/GET /api/status-pages`, `DELETE /api/status-pages/{slug}` | JWT | Max 20 pages per owner, 50 monitors per page |
| `GET/PUT/DELETE /api/alert-webhook` | JWT | One webhook per user; `PUT` returns the secret only when it creates the webhook (201) |
| `POST /api/alert-webhook/rotate-secret` | JWT | Returns the new secret |
| `GET /status/{slug}` | public | Cached 5 s |
| `GET /status/{slug}/stream` | public | SSE |
| `POST /graphql` | JWT | `monitors`, `monitor(id)`, `searchMonitors(query)`; `latestResult`, `incidents` fields |
| `:9080/actuator/health/{liveness,readiness}`, `:9080/actuator/prometheus` | management port | Not routed by the Ingress |

`MonitorRequest`: `name` (required, up to 200 chars), `url` (http or https, public), `method` (GET, HEAD, POST, PUT),
`expectedStatus` (100 to 599, default 200), `intervalSeconds` (10 to 86400, default 30), `regions`
(default `["us-east"]`), `enabled` (default true), `headers` (up to 10 `{name, value}`; on update a header with
no value keeps its saved value, an empty list removes them all), `bodyContains` (up to 500 chars, not with HEAD;
empty removes it), `slowAfterMs` (0 to 10000; 0 removes it). On update, fields left out keep their value. The
response has `headerNames` but never header values.

## 12. Configuration reference

| Property | Default | Meaning |
|---|---|---|
| `pulseboard.scheduler.poll-millis` | 5000 | Scheduler poll interval |
| `pulseboard.probes.endpoints.<region>` | `localhost:9090` | Agent address per region |
| `pulseboard.probes.allow-plaintext` | false | Dev only |
| `pulseboard.incidents.failure-threshold` / `window-seconds` / `stale-region-seconds` | 3 / 120 / 300 | Detection tuning |
| `pulseboard.alerts.webhook-url` / `webhook-secret` | empty | Operator copy of every alert; empty turns it off |
| `pulseboard.alerts.allow-private-webhooks` | false | Lets user webhooks use http and private addresses (local development only) |
| `pulseboard.alerts.max-attempts` | 10 | Before dead-lettering |
| `pulseboard.alerts.delivery-timeout-seconds` | 15 | Hard limit on one HTTP attempt |
| `pulseboard.status.cache-seconds` | 5 | Public view cache |
| `pulseboard.status.max-subscribers-per-page` / `-per-owner` / `-total` | 500 / 1000 / 5000 | SSE caps per instance |
| `pulseboard.status.max-stream-minutes` | 10 | A stream is closed after this; clients reconnect |
| `pulseboard.status.max-pages-per-owner` | 20 | Status pages per owner |
| `pulseboard.cassandra.ttl-days` | 90 | History retention |
| `pulseboard.kafka.partitions` | 6 | `check-results` partitions |
| `management.server.port` | 9080 | Actuator port |
| `pulseboard.web.oidc-authority` | `http://localhost:8081/realms/pulseboard` | Keycloak realm URL as browsers reach it |
| `pulseboard.web.client-id` | `pulseboard-web` | Keycloak client the web app signs in with |
| `pulseboard.monitors.secrets-key` | empty | 32 bytes, base64. Encrypts custom request headers; empty means monitors cannot have them |
