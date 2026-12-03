# Pulseboard: High-Level Design

## 1. Overview

Pulseboard watches websites and APIs for anyone who signs up. Each monitor is checked on a fixed interval, 30 seconds by default, from one
or more regions. If a monitor keeps failing, Pulseboard opens an incident, sends an alert to the owner's webhook
and updates the public status page right away. When the monitor recovers, the incident is resolved the same way.

Most of the design comes from a few requirements:

- A check should run exactly once per interval and region, no matter how many control-plane instances are up.
- A check result, once taken, should not be lost on its way to storage or to incident detection.
- One slow or failed response should not page anyone. Three failures in two minutes should.
- An alert should never be dropped, and the receiver should be able to tell when it has seen one before.
- A user-supplied URL, whether a monitor or a webhook, must never let someone reach internal networks.

## 2. System context

```mermaid
flowchart LR
    owner["Monitor owner<br/>(REST / GraphQL client)"]
    ops["Operator<br/>(optional copy of all alerts)"]
    visitor["Public visitor<br/>(status page)"]
    kc["Keycloak<br/>(identity)"]
    pb["Pulseboard"]
    targets["Monitored websites / APIs"]
    hook["Owner's alert webhook<br/>(Slack bridge, PagerDuty, ...)"]
    prom["Prometheus / OTel collector"]

    owner -- "sign up, verify email, login" --> kc
    owner -- "JWT: manage monitors, history, incidents" --> pb
    visitor -- "GET /status/{slug}, SSE stream" --> pb
    pb -- "HTTP checks from each region" --> targets
    pb -- "signed incident alerts" --> hook
    pb -. "signed copy" .-> ops
    prom -- "scrape metrics, receive traces" --> pb
```

## 3. Components

```mermaid
flowchart TB
    subgraph clients["Clients"]
        ui["Web app (browser)"]
        api["REST / GraphQL client"]
        pub["Status page viewer"]
    end

    subgraph cp["control-plane (Spring Boot, N replicas)"]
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

**web app** is a React single-page app packaged inside the control-plane jar. People sign in through Keycloak
(authorization code flow with PKCE) and the app calls the same REST and GraphQL API as any other client. The
public status page is part of it too: a browser opening `/status/{slug}` gets the page, while scripts asking for
JSON get the data.

**control-plane** is a single Spring Boot service that serves the web app and holds the API, the scheduler, the Kafka consumers, the
Kafka Streams job and the alert relay. Any number of copies can run side by side. They share the work through
Redis locks, Kafka consumer groups and `SELECT ... FOR UPDATE SKIP LOCKED`, so adding replicas adds capacity
without any coordination code.

**probe-agent** does one thing: given a URL, it makes the HTTP request and reports what happened. It keeps no
state, so it can run in any region or cloud.

**PostgreSQL** is the source of truth for monitors, incidents, pending alerts and status pages. **Kafka** carries
check results and incident events, keyed by monitor so each monitor's events stay in order. **Cassandra** holds the
check history, which is the only data set that grows quickly. **Redis** holds the scheduling locks and passes
status updates between instances. **Elasticsearch** powers search and can be rebuilt from Postgres at any time.
**Keycloak** handles sign-up, email verification, login and password resets.

## 4. Main flows

### 4.1 Running a check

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

Time is cut into ticks of one interval each. Every instance tries to take the lock for the current tick, and only
the winner calls the agent. The lock comes with a fencing token, a number that only goes up. Before publishing,
the winner checks its token is still the newest. That covers the case where an instance pauses (a long GC, for
example), its lock expires, another instance runs the next tick, and the first one wakes up and tries to publish
an old result.

### 4.2 Incidents and alerts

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

The incident and its alerts are written in the same database transaction, so there is never an incident without
its alerts or an alert without an incident. There is one alert row per destination: the monitor owner's webhook,
if they registered one, and the operator's webhook, if one is configured. The webhook call happens later, outside the transaction, and is retried
until it succeeds.

## 5. Design decisions

**Probe agents as a separate service.** Checks need to come from different regions to tell a regional outage from
a global one. Putting the HTTP client in its own small service makes that a deployment choice. The cost is
certificate management for mutual TLS between the control-plane and the agents.

**Fencing tokens on top of the lock.** A lock with an expiry alone isn't enough: a process that stalls past the
expiry still believes it holds the lock. The token turns that into a check Redis can answer atomically. It costs one
extra Redis call per check.

**Kafka between checking and everything else.** The scheduler only has to get a result into Kafka. Storage, incident
detection and anything added later read from the topic at their own pace, and can replay it.

**Kafka Streams for detection.** "Three failures in two minutes" is a sliding window, and Kafka Streams provides that
along with fault-tolerant state. The state lives on local disk, so each instance needs a writable volume.

**Transactional outbox for alerts.** Calling the webhook inside the incident transaction would either hold a
database transaction open across a network call or risk an alert for a change that rolled back. The outbox
avoids both. Delivery is at-least-once, so each alert carries an `Idempotency-Key` the receiver can use to drop
repeats.

**Users bring their own webhook.** Alerts are only useful if they reach the person who owns the monitor, so each
user registers one URL and gets a signing secret for it. The URL and secret are looked up when the alert is sent,
not when it is queued, so a changed URL takes effect for alerts still waiting. Each destination has its own
circuit breaker and claimed alerts are sent in parallel, so one user's slow or broken endpoint never delays
anyone else's alerts.

**Postgres stays the source of truth for search.** Search hits from Elasticsearch are re-read from Postgres before
being returned, which filters out anything deleted or not owned by the caller. If Elasticsearch is down, saving
a monitor still works, and the index is rebuilt on startup.

**Server-Sent Events for status pages.** Updates only go one way, from server to browser. SSE is plain HTTP, works
through ordinary proxies and reconnects on its own.

**Metrics on a separate port.** Health checks and Prometheus metrics are served on port 9080, which the Ingress
never routes. They don't need authentication because they aren't reachable from outside.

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

The biggest risk in an uptime monitor is server-side request forgery: a user adds `http://169.254.169.254/` or an
internal hostname and reads the response through the check results. Pulseboard blocks this three times over. The
URL is checked when the monitor is saved. The agent checks every resolved IP again at connect time, which also
stops DNS rebinding. On Kubernetes, a network policy only lets the agents reach the public internet.

User webhooks are the other place a user picks a URL, and these calls come from the control-plane itself, which
can reach the databases. They get the same treatment: a webhook must be `https` and public when it is saved, the
HTTP client checks every resolved IP inside its DNS resolver before connecting, redirects are never followed and
the response body is never read.

Custom request headers on monitors usually hold someone's API key, so they are encrypted before they are stored,
never returned by the API, and never sent along a redirect.

Everything else:

- Anyone can register, but an account only works after its email is verified. Passwords need at least 10
  characters, and repeated wrong passwords lock the account for a growing period.
- Every API call needs a Keycloak token. Monitors, history, incidents and status pages belong to the user in the
  token, and other users' IDs return 404.
- The web app's files are public, but every piece of data it shows comes from the API with the signed-in user's
  token. A Content-Security-Policy only lets pages run the app's own scripts and talk to the API and Keycloak, and
  pages cannot be framed by other sites.
- Only the status pages and their live streams are public. They show monitor names and states, never URLs or
  IDs, and responses are cached for 5 seconds.
- Live viewers are limited per instance: 500 per page, 1,000 per page owner and 5,000 in total. Streams close after
  10 minutes and browsers reconnect by themselves. The Ingress limits connections and requests per client IP.
- The control-plane and the agents talk over mutual TLS.
- Every alert is signed with HMAC-SHA256 using the destination's own secret. A user's secret is generated by
  Pulseboard and only shown when it is created or rotated.
- Containers run as a non-root user on a read-only filesystem with all Linux capabilities dropped.

## 7. When things fail

- **A control-plane instance dies mid-check.** Its lock expires and the next tick runs as usual. If it comes back
  and tries to publish, the fencing check throws the result away.
- **A region's agent is down.** Checks for that region come back as down instead of being skipped, so the problem
  is visible.
- **Kafka is unreachable.** Publishing gives up after 8 seconds and the result is logged as lost. The scheduler keeps
  going.
- **Elasticsearch is down.** Saving monitors still works. The index is rebuilt from Postgres on the next start.
- **A webhook receiver is down.** Delivery is retried with a growing wait, from 5 seconds up to 5 minutes. A circuit
  breaker for that destination stops hammering it, while other users' alerts keep flowing. After 10 attempts the alert is marked failed and counted
  in the metrics.
- **The relay crashes right after sending.** The alert is sent again when its lease runs out, and the receiver
  uses the idempotency key to ignore the repeat.
- **A pub/sub message is lost.** That one live update is missed. The next change brings the page up to date, and a
  reload always shows the current state.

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

The manifests in `k8s/` deploy the two services. The databases, Kafka and Keycloak are expected to be managed
services. The control-plane scales between 2 and 6 replicas on CPU, and a disruption budget keeps at least one
running during node maintenance.

## 9. Monitoring

| Metric | What it tells you |
|---|---|
| `pulseboard_checks_total{region,result}` | Checks run, by region and up or down |
| `pulseboard_check_latency_seconds` | Response time of monitored sites, by region |
| `pulseboard_checks_stale_total` | Results thrown away by the fencing check; should stay near zero |
| `pulseboard_alerts_total{outcome}` | Alerts sent, retried, deferred or given up |
| `pulseboard_outbox_rows{status="failed"}` | Alerts that ran out of retries; worth paging on |
| `pulseboard_status_subscribers` | Open live status page connections |
| `pulseboard_probe_checks_total` | Checks handled by each agent |

Labels never include monitor IDs or URLs, which keeps the number of time series small however many monitors
exist. Traces go to an OpenTelemetry collector, with 10 % of requests sampled by default.

The [low-level design](LLD.md) has the schemas, message formats and step-by-step sequences, and the
[user guide](../USER_GUIDE.md) shows how to use it.
