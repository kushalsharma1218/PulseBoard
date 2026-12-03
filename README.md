# Pulseboard

Pulseboard is an uptime monitor. People sign up, add the URLs they care about, and Pulseboard checks them from
several regions on a schedule. When a site keeps failing it opens an incident, sends the owner a webhook alert,
and keeps their public status page up to date in real time.

I built it to work through the problems a real monitoring system runs into: running exactly one check per
interval across several app instances, not losing results, not paging people for a single blip, and never
sending the same alert twice.

## What it does

- Checks HTTP endpoints every 10 seconds to 24 hours, from probe agents running in different regions
- Can send an API key or token with each check (stored encrypted), require text in the response, and treat slow
  responses as failures
- Stores every result, with 90 days of history per monitor
- Opens an incident after 3 failures in 2 minutes and resolves it once all regions are healthy again
- Lets anyone create an account, with email verification, and keeps each user's data separate
- Sends signed webhook alerts to each user's own endpoint, retried until they get through
- Serves public status pages that update live in the browser
- Comes with a web app for managing monitors, alerts and status pages, plus a REST API and a GraphQL API with
  typo-tolerant search, all behind Keycloak login

## Tech stack

Java 21, Spring Boot 3, React with TypeScript and Vite, gRPC, Kafka and Kafka Streams, PostgreSQL, Cassandra, Redis, Elasticsearch, Keycloak,
Resilience4j, Micrometer with Prometheus and OpenTelemetry, Docker and Kubernetes. Tests use JUnit 5 and
Testcontainers.

## Running it

You need Docker. JDK 21 and Maven are only needed to build or run the tests outside Docker.

```bash
docker compose --profile app up -d --build
```

This starts the databases, Kafka, Keycloak, the control-plane and one probe agent. Once
`http://localhost:9080/actuator/health/readiness` says `UP`, open `http://localhost:8080`, create an account and add
your first monitor. The API is on the same address.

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
web/             the browser app (React, TypeScript, Vite), packaged into the control-plane jar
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

The web app is a React single-page app built by Maven (which downloads its own Node) and served by the
control-plane, so there is still one service to deploy. It signs people in through Keycloak with the
authorization code flow and PKCE, and reads the same API anyone else would.

More detail, with diagrams, is in the [high-level design](docs/design/HLD.md) and
[low-level design](docs/design/LLD.md).

## Configuration

The main settings are environment variables:

| Variable | Default | What it sets |
|---|---|---|
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | local Postgres | database |
| `REDIS_HOST`, `KAFKA_BOOTSTRAP`, `CASSANDRA_CONTACT_POINTS`, `ELASTICSEARCH_URI` | localhost | other services |
| `KEYCLOAK_JWKS` | local Keycloak | where login tokens are verified |
| `WEB_OIDC_AUTHORITY`, `WEB_OIDC_CLIENT_ID` | local Keycloak, `pulseboard-web` | where the web app sends people to sign in |
| `PROBE_US_EAST`, `PROBE_EU_WEST` | `localhost:9090` | probe agent address for each region |
| `PROBE_TLS_CA`, `PROBE_TLS_CERT`, `PROBE_TLS_KEY` | empty | certificates for talking to the agents |
| `ALERT_WEBHOOK_URL`, `ALERT_WEBHOOK_SECRET` | empty | optional operator copy of every alert, and its signing key |
| `MONITOR_SECRETS_KEY` | empty | 32 random bytes, base64 (`openssl rand -base64 32`); encrypts monitors' custom request headers. Without it monitors cannot have headers |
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
sign-up and password-reset emails go out. Set the `pulseboard-web` client's redirect URI and web origin to your
public address, and set `WEB_OIDC_AUTHORITY` to your Keycloak realm's public URL. Then create the secrets listed in `k8s/secret.example.yaml`, point
`k8s/configmap.yaml` at your databases, and apply:

```bash
kubectl apply -k k8s/
```

The agents run with a network policy that only lets them reach the public internet, so a monitor can't be used
to probe anything inside the cluster.
