# Pulseboard

Pulseboard is an uptime monitor. People sign up, add the URLs they care about, and Pulseboard checks them from
several regions on a schedule. When a site keeps failing it opens an incident, sends the owner a webhook alert,
and keeps their public status page up to date in real time.

I built it to work through the problems a real monitoring system runs into: running exactly one check per
interval across several app instances, not losing results, not paging people for a single blip, and never
sending the same alert twice.

## What it does

- Checks HTTP endpoints every 10 seconds to 24 hours, from probe agents running in different regions
- Stores every result, with 90 days of history per monitor
- Opens an incident after 3 failures in 2 minutes and resolves it once all regions are healthy again
- Lets anyone create an account, with email verification, and keeps each user's data separate
- Sends signed webhook alerts to each user's own endpoint, retried until they get through
- Serves public status pages that update live in the browser
- Offers a REST API and a GraphQL API with typo-tolerant search, behind Keycloak login

## Tech stack

Java 21, Spring Boot 3, gRPC, Kafka and Kafka Streams, PostgreSQL, Cassandra, Redis, Elasticsearch, Keycloak,
Resilience4j, Micrometer with Prometheus and OpenTelemetry, Docker and Kubernetes. Tests use JUnit 5 and
Testcontainers.

## Running it

You need Docker. JDK 21 and Maven are only needed to build or run the tests outside Docker.

```bash
docker compose --profile app up -d --build
```

This starts the databases, Kafka, Keycloak, the control-plane and one probe agent. The API is on
`http://localhost:8080` once `http://localhost:9080/actuator/health/readiness` says `UP`.

The [user guide](docs/USER_GUIDE.md) walks through creating an account, adding a monitor, reading results, creating
a status page and setting up alerts. Sign-up emails go to a local inbox at `http://localhost:8025`.

To run the tests:

```bash
mvn test
```

## Project layout

```
probe-api/       gRPC contract and the shared check for private and internal addresses
probe-agent/     the service that runs HTTP checks in each region
control-plane/   API, scheduler, result pipeline, incident detection, alerts, status pages
k8s/             Kubernetes manifests (kustomize)
docs/            user guide and design docs
```

## How it works

The control-plane runs on any number of instances. Each one polls for due checks, and a Redis lock with a fencing
token makes sure only one of them runs a given check. The check goes to the probe agent for that region over
gRPC with mutual TLS, and the result is published to Kafka.

From Kafka, one consumer writes results to Cassandra, and a Kafka Streams job counts failures over a sliding window
to open and resolve incidents. An incident change is saved in Postgres together with its alert rows in the same
transaction, and a separate relay delivers those alerts to the monitor owner's webhook with retries and a circuit
breaker per destination. User webhooks are checked against private and internal addresses when they are saved and
again on every send. Status pages get the
change through Redis pub/sub and push it to open browsers over Server-Sent Events.

More detail, with diagrams, is in the [high-level design](docs/design/HLD.md) and
[low-level design](docs/design/LLD.md).

## Configuration

The main settings are environment variables:

| Variable | Default | What it sets |
|---|---|---|
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | local Postgres | database |
| `REDIS_HOST`, `KAFKA_BOOTSTRAP`, `CASSANDRA_CONTACT_POINTS`, `ELASTICSEARCH_URI` | localhost | other services |
| `KEYCLOAK_JWKS` | local Keycloak | where login tokens are verified |
| `PROBE_US_EAST`, `PROBE_EU_WEST` | `localhost:9090` | probe agent address for each region |
| `PROBE_TLS_CA`, `PROBE_TLS_CERT`, `PROBE_TLS_KEY` | empty | certificates for talking to the agents |
| `ALERT_WEBHOOK_URL`, `ALERT_WEBHOOK_SECRET` | empty | optional operator copy of every alert, and its signing key |
| `TRACING_SAMPLE_RATE` | `0.1` | share of requests traced |

Probe agents take `PROBE_REGION`, `PROBE_TLS_CERT`, `PROBE_TLS_KEY` and `PROBE_TLS_CLIENT_CA`.

## Monitoring

Prometheus metrics are on a separate port, `9080` for the control-plane and `9091` for each agent, so they never
go out through the public load balancer. The useful ones are check counts and latency by region, alert delivery
results, and the number of alerts that ran out of retries.

## Deploying to Kubernetes

Build and push the two images:

```bash
docker build -f control-plane/Dockerfile -t pulseboard/control-plane:dev .
docker build -f probe-agent/Dockerfile -t pulseboard/probe-agent:dev .
```

Import `keycloak/pulseboard-realm.json` into your Keycloak and change its SMTP settings to your mail provider, so
sign-up and password-reset emails go out. Then create the secrets listed in `k8s/secret.example.yaml`, point
`k8s/configmap.yaml` at your databases, and apply:

```bash
kubectl apply -k k8s/
```

The agents run with a network policy that only lets them reach the public internet, so a monitor can't be used
to probe anything inside the cluster.
