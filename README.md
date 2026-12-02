# Pulseboard

Uptime monitoring: checks websites and APIs every 30 s from several regions via gRPC probe agents, detects
incidents with Kafka Streams, stores history in Cassandra, alerts through a transactional outbox, and serves live
public status pages over SSE.

```
 REST/GraphQL ─┐                         ┌── Postgres (monitors, incidents, alert outbox, status pages)
 (Keycloak JWT)│   ┌──────────────┐      ├── Redis (fenced scheduling locks, SSE fan-out)
               └──▶│ control-plane│──────┼── Kafka ── Kafka Streams (incident windows) ─▶ outbox ─▶ webhook
                   └──────┬───────┘      ├── Cassandra (check history)
                          │ gRPC (mTLS)  └── Elasticsearch (monitor search)
                 ┌────────┴────────┐
          probe-agent (us-east)  probe-agent (eu-west) ...   SSRF-guarded HTTP checks
```

Modules: `probe-api` (proto + shared address policy), `probe-agent`, `control-plane`.

Documentation:
- [User guide](docs/USER_GUIDE.md): step by step, from starting the stack to alerts and status pages
- [High-level design](docs/design/HLD.md): architecture, flows, decisions, security, deployment
- [Low-level design](docs/design/LLD.md): packages, schemas, topics, Redis keys, sequence and state diagrams, API

## Run locally

Requires JDK 21, Maven, Docker.

```powershell
docker compose up -d                 # infrastructure only (Postgres, Redis, Kafka, Cassandra, ES, Keycloak)
mvn -B test                          # unit + integration tests (Testcontainers; needs Docker)
docker compose --profile app up --build   # also builds and runs control-plane + a us-east probe agent
```

Ports: API `8080`, management `9080` (metrics/health, never expose publicly), agent gRPC `9090`, agent metrics `9091`,
Keycloak `8081` (user `demo`/`demo`, client `pulseboard-api`).

## Observability

| What | Where |
|---|---|
| Control-plane metrics | `:9080/actuator/prometheus` (`pulseboard_checks_total{region,result}`, `pulseboard_check_latency_seconds`, `pulseboard_alerts_total{outcome}`, `pulseboard_outbox_rows{status}`, `pulseboard_status_subscribers`) |
| Probe-agent metrics | `:9091/metrics` (`pulseboard_probe_checks_total`, `pulseboard_probe_check_duration_seconds`), `:9091/healthz` |
| Health probes | `:9080/actuator/health/{liveness,readiness}` |
| Traces | OTLP/HTTP to `OTEL_EXPORTER_OTLP_TRACES_ENDPOINT`, sampled at `TRACING_SAMPLE_RATE` (default 0.1) |

Labels are bounded on purpose: no per-monitor or URL labels, and unknown regions collapse to `region="other"`.
Alert on `pulseboard_outbox_rows{status="failed"} > 0` (dead-lettered alerts) and `pulseboard_checks_stale_total`.

## Kubernetes

`k8s/` is a kustomize app bundle (`kubectl kustomize k8s/`). Infrastructure is assumed managed/external; edit
`k8s/configmap.yaml` for hostnames. Before applying, create the secrets described in `k8s/secret.example.yaml`
(`pulseboard-secrets`, `probe-agent-tls`, `control-plane-probe-client`) and build/push the images:

```powershell
docker build -f control-plane/Dockerfile -t pulseboard/control-plane:dev .
docker build -f probe-agent/Dockerfile   -t pulseboard/probe-agent:dev .
```

Hardening: non-root, read-only root FS, all capabilities dropped, mTLS between control-plane and agents, and a
NetworkPolicy limiting agent egress to the public internet (blocks cluster ranges and the cloud metadata IP) as a
second layer behind the in-code SSRF checks.

## Configuration (environment)

| Variable | Default | Meaning |
|---|---|---|
| `DB_URL` / `DB_USER` / `DB_PASSWORD` | local Postgres | datasource |
| `REDIS_HOST`, `KAFKA_BOOTSTRAP`, `CASSANDRA_CONTACT_POINTS`, `ELASTICSEARCH_URI` | localhost | backing services |
| `KEYCLOAK_JWKS` | local Keycloak | JWT verification keys |
| `PROBE_<REGION>` (`PROBE_US_EAST`, `PROBE_EU_WEST`) | `localhost:9090` | agent address per region |
| `PROBE_ALLOW_PLAINTEXT` | `false` | allow non-TLS gRPC (local dev only) |
| `PROBE_TLS_CA` / `PROBE_TLS_CERT` / `PROBE_TLS_KEY` | empty | control-plane mTLS client material |
| `ALERT_WEBHOOK_URL` / `ALERT_WEBHOOK_SECRET` | empty (alerting off) | single operator-configured webhook, HMAC-signed |
| `MANAGEMENT_PORT` | `9080` | actuator port |
| `TRACING_SAMPLE_RATE` | `0.1` | trace sampling probability |
| agent: `PROBE_REGION`, `PROBE_GRPC_PORT`, `PROBE_METRICS_PORT` (`-1` disables), `PROBE_TLS_CERT`, `PROBE_TLS_KEY`, `PROBE_TLS_CLIENT_CA` | | agent identity and TLS |

## Known limits

No replay endpoint for dead-lettered (`FAILED`) alerts; one global alert webhook; no GraphQL depth/cost limit; SSE
updates are triggered by incident changes only; scheduler timers are exercised via `runOnce` in tests, not wall-clock.
