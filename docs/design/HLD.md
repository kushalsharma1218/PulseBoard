# Pulseboard: High-Level Design

## 1. Purpose

Pulseboard watches websites and APIs. Every monitor is checked on a fixed interval (default 30 s) from one or
more regions. When a monitor keeps failing, Pulseboard opens an incident, sends an alert, and updates a
public status page live. When it recovers, the incident is resolved the same way.

| Goal | How it is met |
|---|---|
| Checks from several regions | One probe agent per region, called over gRPC |
| Exactly one check per monitor, region and interval, even with several control-plane instances | Redis locks with fencing tokens |
| No lost results | Kafka with an idempotent producer (`acks=all`) |
| Long history at low cost | Cassandra time series, 90-day TTL |
| Few false alarms | Incidents open only after N failures inside a sliding window (default 3 in 120 s) |
| Alerts never lost or doubled | Transactional outbox, retries with a circuit breaker, idempotency keys |
| Live public status | Server-Sent Events, fanned out across instances with Redis pub/sub |
| Safe for many users | Keycloak JWTs, per-owner data, SSRF protection in three layers |

Non-goals: browser (synthetic) checks, a UI frontend, per-user alert channels (one operator webhook today).

## 2. System context

```mermaid
flowchart LR
    owner["Monitor owner<br/>(REST / GraphQL client)"]
    visitor["Public visitor<br/>(status page)"]
    kc["Keycloak<br/>(identity)"]
    pb["Pulseboard"]
    targets["Monitored websites / APIs"]
    hook["Alert webhook<br/>(Slack bridge, PagerDuty, ...)"]
    prom["Prometheus / OTel collector"]

    owner -- "login" --> kc
    owner -- "JWT: manage monitors, history, incidents" --> pb
    visitor -- "GET /status/{slug}, SSE stream" --> pb
    pb -- "HTTP checks from each region" --> targets
    pb -- "signed incident alerts" --> hook
    prom -- "scrape metrics, receive traces" --> pb
```

## 3. Containers

```mermaid
flowchart TB
    subgraph clients["Clients"]
        direction LR
        api["REST / GraphQL client"]
        pub["Status page viewer"]
    end

    subgraph cp["control-plane (Spring Boot, N replicas)"]
        direction LR
        web["API layer<br/>REST, GraphQL, SSE"]
        sched["Scheduler"]
        hist["History writer"]
        streams["Incident detector<br/>(Kafka Streams)"]
        writer["Incident writer"]
        relay["Outbox relay"]
        search["Search sync"]
    end

    subgraph agents["probe agents (one Deployment per region)"]
        a1["probe-agent us-east"]
        a2["probe-agent eu-west"]
    end

    subgraph data["data stores"]
        direction LR
        pg[("PostgreSQL<br/>monitors, incidents,<br/>outbox, status pages")]
        kafka[["Kafka<br/>check-results,<br/>incident-events"]]
        cass[("Cassandra<br/>check history")]
        redis[("Redis<br/>locks, pub/sub")]
        es[("Elasticsearch<br/>monitor search")]
    end

    kc["Keycloak"]
    hook["Webhook receiver"]
    net(("Internet targets"))

    clients -- "HTTPS" --> cp
    cp -. "JWT keys (JWKS)" .-> kc
    cp -- "gRPC + mTLS" --> agents
    agents -- "HTTP checks" --> net
    cp --> data
    cp -- "signed alerts" --> hook
```

The arrows inside the control-plane are shown in the flows below.

| Container | Responsibility | Scales by |
|---|---|---|
| control-plane | API, scheduling, stream processing, alert relay | Replicas (HPA on CPU). Locks, Kafka consumer groups and `SKIP LOCKED` share the work |
| probe-agent | Runs one HTTP check per request and reports the outcome | Replicas per region |
| PostgreSQL | Source of truth for monitors, incidents, outbox and status pages | Managed instance |
| Kafka | Durable result and incident event streams (6 partitions, keyed by monitor) | Partitions |
| Cassandra | Check history, partitioned by monitor and day | Nodes |
| Redis | Scheduling locks, fencing counters, status update fan-out | Managed instance |
| Elasticsearch | Typo-tolerant search over names and URLs (a repairable copy) | Nodes |
| Keycloak | Issues the JWTs the API checks | Managed |

## 4. Main flows

### 4.1 Check pipeline

```mermaid
flowchart LR
    tick(["Every 5 s poll"]) --> due{"For each enabled monitor<br/>and region: lock<br/>for this tick?"}
    due -- "lock held elsewhere" --> skip(["Skip"])
    due -- "won, token T" --> probe["gRPC Check<br/>to region agent"]
    probe --> fence{"T newer than last<br/>committed token?"}
    fence -- "no (stalled holder)" --> drop(["Drop stale result"])
    fence -- "yes" --> kafka[["check-results"]]
    kafka --> cass[("Cassandra history")]
    kafka --> detect["Incident detector"]
```

### 4.2 Incident and alert

```mermaid
flowchart LR
    res[["check-results"]] --> win["Count failures in a<br/>120 s sliding window"]
    res --> last["Track latest result<br/>per region"]
    win -- ">= 3 failures, none open" --> open["OPEN event"]
    last -- "open, and all recent<br/>regions up" --> resolved["RESOLVED event"]
    open --> ev[["incident-events"]]
    resolved --> ev
    ev --> tx["One DB transaction:<br/>upsert incident +<br/>insert outbox row"]
    tx -- "after commit" --> pubsub["Redis pub/sub"]
    pubsub --> sse["SSE push to viewers<br/>on every instance"]
    tx --> relay["Outbox relay"] --> hook["Webhook"]
```

## 5. Key design decisions

| Decision | Why | Trade-off |
|---|---|---|
| Separate probe agents behind gRPC | Real regional vantage points; agents hold no data and can run anywhere | Needs mTLS and certificate management |
| Fencing tokens on top of a TTL lock | A TTL lock alone lets a paused holder write after expiry; the token rejects it | One extra Redis round trip per check |
| Kafka between scheduler and consumers | Decouples checking from storage and detection; replayable | More infrastructure to run |
| Kafka Streams sliding window | Exact "N failures in T seconds" with fault-tolerant local state | One streams app id per cluster; state on local disk |
| Transactional outbox | Incident change and alert are committed atomically; delivery happens later and is retried | At-least-once, so receivers dedupe on `Idempotency-Key` |
| Postgres as search source of truth | Elasticsearch can lag or fail; results are re-checked against Postgres | Search can briefly miss a just-written monitor |
| SSE, not WebSockets | One-way updates, plain HTTP, simple proxies | Needs long proxy timeouts (set on the Ingress) |
| Separate management port | Metrics and health never reach the public Ingress | One more port to configure |

## 6. Security

```mermaid
flowchart TB
    url["Monitor URL from user"] --> l1{"Layer 1: on create/update<br/>UrlPolicy: scheme, host,<br/>resolved IPs public?"}
    l1 -- "no" --> rej1(["400 rejected"])
    l1 -- "yes" --> l2{"Layer 2: in the agent<br/>DNS resolver re-checks every<br/>IP at connect time"}
    l2 -- "private / loopback /<br/>metadata / NAT64 to private" --> rej2(["down: blocked address"])
    l2 -- "public" --> l3{"Layer 3: Kubernetes<br/>NetworkPolicy egress"}
    l3 -- "cluster or metadata range" --> rej3(["connection dropped"])
    l3 -- "public internet" --> ok(["check runs"])
```

- **Authentication.** Keycloak JWTs are checked on every API call. Monitors, history, incidents and status-page
  management are scoped to the token subject, and other owners' IDs behave as not found.
- **Public surface.** Only `/status/{slug}` and its SSE stream are anonymous. They are cached for 5 s, capped
  at 500 viewers per page per instance, and never include monitor URLs or IDs.
- **Service to service.** Control-plane to agent traffic uses mTLS. Plaintext needs an explicit dev-only flag.
- **Alerts.** The webhook URL is set by the operator, never by users. Bodies are HMAC-SHA256 signed.
- **Pods.** Containers run as non-root on a read-only root filesystem with all capabilities dropped, under the
  restricted Pod Security standard.

## 7. Reliability and failure modes

| Failure | Behaviour |
|---|---|
| A control-plane replica dies mid-check | Its lock expires; the next tick runs normally. A late result from it is rejected by the fencing check |
| A region's agent is down | That region reports `down` ("no probe agent" or a connection error), so a real outage is not hidden |
| Kafka unavailable | Publishing fails after 8 s and the check is logged as lost; the scheduler keeps running |
| Elasticsearch down | Monitor writes still succeed; the index is repaired by the startup reindex |
| Webhook receiver down | Retries with backoff (5 s doubling, up to 5 min); the circuit breaker defers calls; after 10 attempts the row is marked `FAILED` |
| Relay crashes after sending | The lease expires and the alert is sent again; receivers dedupe by `Idempotency-Key` |
| Redis pub/sub message lost | That update is missed; viewers get the next change, and the page stays correct on reload |

## 8. Deployment

```mermaid
flowchart TB
    user(("Internet")) --> ing["Ingress (TLS)<br/>pulseboard.example.com"]
    subgraph ns["namespace: pulseboard"]
        ing --> svc["Service control-plane :80"]
        svc --> cp1["control-plane pod"]
        svc --> cp2["control-plane pod"]
        cp1 & cp2 -- "mTLS :9090" --> pa1["probe-agent-us-east x2"]
        cp1 & cp2 -- "mTLS :9090" --> pa2["probe-agent-eu-west x2"]
    end
    obs["observability ns<br/>Prometheus, OTel"] -. ":9080 /actuator/prometheus" .-> cp1
    obs -. ":9091 /metrics" .-> pa1
    cp1 --> infra[("Managed Postgres, Kafka,<br/>Cassandra, Redis, ES, Keycloak")]
    pa1 & pa2 -- "egress: public internet only" --> net(("Targets"))
```

Manifests live in `k8s/` (kustomize). The control-plane runs 2 to 6 replicas with an HPA at 70 % CPU and a PDB
of `minAvailable: 1`.

## 9. Observability

| Signal | Source |
|---|---|
| `pulseboard_checks_total{region,result}`, `pulseboard_check_latency_seconds` | control-plane `:9080/actuator/prometheus` |
| `pulseboard_checks_stale_total` | fencing rejections (should stay near 0) |
| `pulseboard_alerts_total{outcome}`, `pulseboard_outbox_rows{status}` | alert pipeline health; page on `status="failed" > 0` |
| `pulseboard_status_subscribers` | live SSE connections |
| `pulseboard_probe_checks_total`, `pulseboard_probe_check_duration_seconds` | each agent `:9091/metrics` |
| Traces | OTLP over HTTP, sampled at 10 % by default |

Labels are bounded: there are no per-monitor or URL labels, and unknown regions are reported as `other`.

## 10. Known limits

- One global alert webhook; no per-user channels.
- No API to replay `FAILED` (dead-lettered) alerts.
- No GraphQL query depth or cost limit.
- SSE pushes on incident changes only, not on every check.

See [LLD.md](LLD.md) for components, schemas and sequences, and [../USER_GUIDE.md](../USER_GUIDE.md) for how
to use it.
