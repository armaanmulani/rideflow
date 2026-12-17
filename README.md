# Uber-Style Ride-Hailing Backend: Real-Time Driver Matching

A Spring Boot microservices backend that matches ride requests with the nearest available driver in real time. Driver positions live in **Redis** (geospatial index), ride state lives in **MySQL**, and requests flow through **Kafka** to a dedicated matching service. A database constraint guarantees that a driver can never be assigned to two active rides. The full stack is also deployed on an **Oracle Cloud VM** behind HTTPS and API-key protection.

> Educational project. It is not affiliated with or endorsed by Uber.

<p>
  <a href="https://161.118.175.215.sslip.io"><img alt="Live demo" src="https://img.shields.io/badge/Live%20demo-Oracle%20Cloud-success"></a>
  <img alt="Java 21" src="https://img.shields.io/badge/Java-21-orange">
  <img alt="Spring Boot 4.1" src="https://img.shields.io/badge/Spring%20Boot-4.1-brightgreen">
  <img alt="Kafka" src="https://img.shields.io/badge/Apache%20Kafka-event%20driven-231F20">
  <img alt="Redis 7" src="https://img.shields.io/badge/Redis-7%20GEO-DC382D">
  <img alt="MySQL 8" src="https://img.shields.io/badge/MySQL-8.0-4479A1">
  <img alt="Docker Compose" src="https://img.shields.io/badge/Docker-Compose-2496ED">
  <img alt="k6" src="https://img.shields.io/badge/Load%20tests-k6-7D64FF">
</p>

---

## Table of Contents

1. [Overview](#1-overview)
2. [Key results](#2-key-results)
3. [Live cloud demo](#3-live-cloud-demo)
4. [Architecture](#4-architecture)
5. [Ride lifecycle and matching](#5-ride-lifecycle-and-matching)
6. [Concurrency and consistency](#6-concurrency-and-consistency)
7. [Tech stack](#7-tech-stack)
8. [Repository structure](#8-repository-structure)
9. [Getting started (local)](#9-getting-started-local)
10. [API quickstart](#10-api-quickstart)
11. [Configuration](#11-configuration)
12. [Cloud deployment guide](#12-cloud-deployment-guide)
13. [Testing](#13-testing)
14. [Performance testing guide](#14-performance-testing-guide)
15. [Results](#15-results)
16. [Observations](#16-observations)
17. [Limitations](#17-limitations)
18. [Roadmap](#18-roadmap)
19. [Author](#19-author)

---

## 1. Overview

The system is split into three services with separate responsibilities:

| Service | Port | Responsibility |
|---|---:|---|
| `location-service` | 8082 | Stores driver positions in Redis and searches for nearby drivers |
| `ride-service` | 8083 | Persists ride requests and manages the ride lifecycle |
| `matching-service` | 8084 | Matches ride requests with nearby drivers using Kafka |

The services communicate in two ways: **asynchronously through Kafka** (ride and match events) and **synchronously through HTTP** (Spring Cloud OpenFeign calls from matching to the location and ride services).

**Highlights**

- Real-time geospatial driver lookup with Redis `GEOADD` and radius search
- Event-driven matching over Kafka that survives a matching-service restart
- Double assignment prevented by a database primary key, verified by a concurrent race test
- Load-tested with k6, with latency percentiles, throughput, error rates and resource usage recorded
- Full stack deployed to the cloud with Docker, Caddy HTTPS and API-key protection

This repository contains the backend services, the local infrastructure and the cloud deployment configuration. It does not include rider or driver mobile clients.

---

## 2. Key results

Load-test figures were measured locally on one machine (see [Results](#15-results) for full tables and test conditions).

| What | Result |
|---|---|
| Nearby-driver search latency (5 VUs) | p50 1.32 ms, p95 3.43 ms, p99 8.46 ms |
| Location update + nearby search (50 VUs) | about 3,413 HTTP requests/s, p99 45.26 ms |
| End-to-end match, request to accepted (25 VUs) | p50 218 ms, p95 427 ms, p99 437 ms, about 84.6 rides/s |
| HTTP errors across all load runs | 0 |
| Two rides reserving the same driver simultaneously | Exactly one succeeds (HTTP 204); the other is rejected (HTTP 409); one assignment row |
| Matching-service restart during load (2,366 rides) | All 2,366 rides completed; longest request-to-accept 24.3 s during the restart |
| Cloud deployment | All three services live on one Oracle Linux VM over HTTPS; health `UP`; requests without an API key return `401`; authenticated location updates succeed |

These are single-host local results, not production capacity claims.

---

## 3. Live cloud demo

**Base URL:** https://161.118.175.215.sslip.io

The application runs on a single Oracle Linux VM. Everything runs in Docker on a private network, and only HTTPS is reachable from the internet. The location and ride APIs require API keys, and the health endpoint is `/actuator/health`.

### What runs in the cloud

| Component | Details |
|---|---|
| `location-service`, `ride-service`, `matching-service` | Multi-stage Java 21 Docker images, built and started by one Compose stack |
| Redis | Driver geospatial data, persistent volume |
| MySQL | Rides and driver reservations, persistent volume |
| Kafka | Single node in KRaft mode, ride and matching events, persistent volume |
| Caddy | Serves HTTPS, obtains and renews the TLS certificate, and routes the public hostname to the location and ride APIs and the health endpoint |
| Host Nginx | The VM's existing web server; forwards ACME HTTP challenges to Caddy so certificates can be issued without disturbing the existing site |

The hostname uses [sslip.io](https://sslip.io), a public wildcard DNS service that resolves a hostname containing an IP address to that address, so HTTPS works without buying a domain.

### Security measures

- **HTTPS only** through Caddy, with automatically renewed certificates.
- **Separate API keys** for the location API and the ride API, sent in the `X-API-Key` header. Missing or invalid keys are rejected, and keys shorter than 32 characters are refused.
- **Internal key forwarding:** matching-service passes the location key to location-service over the private network when it looks up nearby drivers.
- **Private infrastructure:** Redis, MySQL, Kafka and the application ports are not published to the host network.
- **Secrets stay on the VM** in a git-ignored `.env` file and never in this repository.
- **Local development is unchanged:** the API-key profile applies only to the cloud deployment.

### Verification

| Check | Result |
|---|---|
| Health endpoint | Returns `UP` |
| API request without an API key | `401 Unauthorized` |
| Location update with the API key | Succeeds |

### Try it

The API keys are private. Contact the author for demo access, or deploy your own stack with the [cloud deployment guide](#12-cloud-deployment-guide). Replace `<LOCATION_API_KEY>` with the key you receive.

```bash
# Health check (no key required)
curl -s https://161.118.175.215.sslip.io/actuator/health

# Without a key: expect 401
curl -i -X POST https://161.118.175.215.sslip.io/api/v1/locations/drivers/update \
  -H 'Content-Type: application/json' \
  -d '{"driverId":"cloud-demo-driver","latitude":12.9716,"longitude":77.5946}'

# With the key: expect success
curl -i -X POST https://161.118.175.215.sslip.io/api/v1/locations/drivers/update \
  -H 'Content-Type: application/json' \
  -H 'X-API-Key: <LOCATION_API_KEY>' \
  -d '{"driverId":"cloud-demo-driver","latitude":12.9716,"longitude":77.5946}'
```

> The demo runs on a single VM and is not a production service. It may be offline or change at any time. Please use synthetic data only.

---

## 4. Architecture

### Local architecture

```mermaid
flowchart LR
    RC["Rider client"] -->|"request ride"| RS["ride-service :8083"]
    DC["Driver client"] -->|"update location"| LS["location-service :8082"]

    LS --> RD[("Redis 7<br/>GEO index")]
    RS --> DB[("MySQL 8.0")]

    RS -- "ride.requested" --> KF{{"Kafka"}}
    KF --> MS["matching-service :8084"]

    MS -- "nearby drivers (Feign)" --> LS
    MS -- "reserve driver / update ride (Feign)" --> RS
    MS -- "ride.matched / ride.match.failed" --> KF

    ZK["ZooKeeper"] --- KF
```

### Cloud architecture

```mermaid
flowchart LR
    CL["Client"] -->|"HTTPS 443"| CD["Caddy<br/>TLS and routing"]
    CA["Certificate authority"] -.->|"ACME challenge on port 80"| NG["Host Nginx"]
    NG -.->|"forwards challenges"| CD

    subgraph VM["Oracle Linux VM - private Docker network"]
        CD -->|"location API"| LS["location-service<br/>location API key"]
        CD -->|"ride API"| RS["ride-service<br/>ride API key"]
        LS --> RD[("Redis")]
        RS --> DB[("MySQL")]
        RS -- "ride.requested" --> KF{{"Kafka<br/>single node, KRaft"}}
        KF --> MS["matching-service"]
        MS -- "nearby drivers<br/>forwards location key" --> LS
        MS -- "reserve driver / update ride" --> RS
        MS -- "ride.matched / ride.match.failed" --> KF
    end
```

The local stack runs Kafka with ZooKeeper; the cloud stack runs a single-node Kafka in KRaft mode.

### Why this design

| Decision | Reason |
|---|---|
| Redis `GEOADD` and radius search for driver positions | Fast in-memory geospatial lookups for frequently updated locations |
| Kafka between ride creation and matching | The request is accepted and stored immediately; matching happens asynchronously and survives a matching-service restart (see the restart test) |
| MySQL primary key on active driver assignments | The database, not application code, guarantees one active ride per driver |
| Separate services | Location writes, ride state and matching can be scaled and changed independently |
| Feign clients for matching-to-location and matching-to-ride calls | Simple, typed synchronous calls where an immediate answer is needed |
| Reverse proxy with automatic HTTPS in front of a private Docker network | Only one authenticated HTTPS entry point is exposed; databases, Kafka and service ports stay private |
| Separate API keys per public API | A leaked key exposes only one API, and the keys can be rotated independently |

---

## 5. Ride lifecycle and matching

### Flow

1. A rider requests a ride through `ride-service`, which persists it.
2. The ride is published to the Kafka topic `ride.requested`.
3. `matching-service` consumes the event and asks `location-service` for nearby drivers.
4. Matching chooses the **closest available driver within 5 km** and asks `ride-service` to reserve that driver (see [Concurrency and consistency](#6-concurrency-and-consistency)).
5. On success the ride becomes `ACCEPTED` and `ride.matched` is published. If no driver is available, the ride is marked `NO_DRIVERS_AVAILABLE` and `ride.match.failed` is published.
6. The rider reads the result with `GET /api/v1/rides/{rideId}`. An accepted ride is then started and completed with `PUT /api/v1/rides/{rideId}/start` and `PUT /api/v1/rides/{rideId}/complete`.

Ride statuses referenced in this project include `REQUESTED`, `MATCHING`, `ACCEPTED`, `COMPLETED` and `NO_DRIVERS_AVAILABLE`.

### Kafka topics

| Topic | Meaning |
|---|---|
| `ride.requested` | A new ride needs a driver |
| `ride.matched` | A driver was assigned |
| `ride.match.failed` | No driver could be assigned |

### Matching rule

Candidates come from the geospatial search around the pickup point, and the closest available driver within 5 km is chosen. Candidate selection and fallback behavior is covered by `MatchingServiceTests`.

---

## 6. Concurrency and consistency

Two matching attempts can race for the same driver. The system prevents a double assignment like this:

- `ride-service` owns a table `active_driver_assignments`. **Matching only assigns a driver after `ride-service` has inserted a row for that driver.**
- The table's **primary key makes an active driver assignment unique**, so only one of two simultaneous inserts can succeed.
- The loser receives HTTP `409` and the winner HTTP `204`.
- When a ride finishes, the driver's reservation is released.

**Verified by**

- A direct simultaneous reservation race against the MySQL-backed ride-service: one `204`, one `409`, exactly one reservation row, and zero duplicates afterwards.
- A SQL check that reports duplicates in reservations and across active rides:

```bash
docker exec -i mysql-rideshare mysql -uroot -proot ride_db \
  < performance/verify-active-assignments.sql
```

See [Results](#15-results) for one pre-existing data issue found by this check and how it is handled.

---

## 7. Tech stack

| Area | Technologies |
|---|---|
| Language / runtime | Java 21 (tested with OpenJDK 21.0.6) |
| Application framework | Spring Boot 4.1.2; Spring Cloud 2025.1.5 for matching-service |
| HTTP APIs | Spring MVC, Bean Validation, Spring Cloud OpenFeign |
| Messaging | Apache Kafka; Spring for Apache Kafka; Jackson JSON serialization |
| Geospatial lookup | Redis 7 (`GEOADD` and radius search) through Spring Data Redis |
| Persistence | MySQL 8.0 through Spring Data JPA / Hibernate |
| Metrics | Spring Boot Actuator and Micrometer |
| Local infrastructure | Docker Compose; Redis `7-alpine`, MySQL `8.0`, Confluent Kafka and ZooKeeper `7.4.0` |
| Cloud deployment | Oracle Linux VM; multi-stage Java 21 Dockerfiles; Docker Compose stack with single-node Kafka (KRaft); Caddy (HTTPS); host Nginx (ACME challenge forwarding); sslip.io hostname |
| API protection | `X-API-Key` per public API, enabled in the cloud profile only |
| Testing / load generation | JUnit 5, Mockito, Maven Wrapper, Python standard-library integration smoke test, k6 2.4.0 |

---

## 8. Repository structure

```
.
├── docker-compose.yml                 # Local Redis, MySQL, Kafka, ZooKeeper
├── location-service/                  # Spring Boot, port 8082 (with Dockerfile)
├── ride-service/                      # Spring Boot, port 8083 (with Dockerfile)
├── matching-service/                  # Spring Boot, port 8084 (with Dockerfile)
├── deploy/
│   └── oracle/                        # Cloud Compose stack, Caddy and Nginx configuration, .env.example
├── performance/
│   ├── k6/
│   │   ├── api-geo.js                 # location update + nearby search load
│   │   └── e2e-matching.js            # request -> match -> start -> complete load
│   ├── verify-active-assignments.sql  # duplicate-assignment check
│   └── metrics-snapshot.sh            # JVM, container and Redis resource sample
├── tests/
│   └── integration/
│       └── e2e_smoke.py               # live end-to-end smoke test
└── README.md
```

---

## 9. Getting started (local)

### Requirements

- Java 21
- Docker Compose

### Start the infrastructure

From the repository root:

```bash
docker compose up -d
docker compose ps
```

Wait until Redis, MySQL and Kafka report healthy before starting the services. Kafka may take longer on its first start.

The local-development MySQL password defaults to `root`, matching the application's local defaults. Override it before startup if needed:

```bash
MYSQL_ROOT_PASSWORD='your-local-password' docker compose up -d
```

Set `MYSQL_PASSWORD` to the same value when running `ride-service`. These defaults are for local development only.

### Run the services

Run each command in its own terminal from the repository root:

```bash
cd location-service && ./mvnw spring-boot:run
```

```bash
cd ride-service && ./mvnw spring-boot:run
```

```bash
cd matching-service && ./mvnw spring-boot:run
```

No API key is needed locally.

### Stop the infrastructure

```bash
docker compose down
```

To also remove the local MySQL data volume, use `docker compose down -v`.

---

## 10. API quickstart

| Service | Method | Endpoint | Purpose | Cloud API key |
|---|---|---|---|---|
| location-service | `POST` | `/api/v1/locations/drivers/update` | Store or update a driver's position | Location key |
| ride-service | `POST` | `/api/v1/rides/request` | Request a ride | Ride key |
| ride-service | `GET` | `/api/v1/rides/{rideId}` | Read ride status and matching result | Ride key |
| ride-service | `PUT` | `/api/v1/rides/{rideId}/start` | Start an accepted ride | Ride key |
| ride-service | `PUT` | `/api/v1/rides/{rideId}/complete` | Complete a ride | Ride key |
| gateway | `GET` | `/actuator/health` | Health check | None |

Locally no key is required. In the cloud deployment, send the key in the `X-API-Key` header.

### End-to-end example (local)

```bash
# 1. Register a driver near the pickup point
curl -X POST http://localhost:8082/api/v1/locations/drivers/update \
  -H 'Content-Type: application/json' \
  -d '{"driverId":"demo-driver","latitude":12.9716,"longitude":77.5946}'

# 2. Request a ride (the response contains the ride ID)
curl -X POST http://localhost:8083/api/v1/rides/request \
  -H 'Content-Type: application/json' \
  -d '{"riderId":"demo-rider","pickupLatitude":12.9716,"pickupLongitude":77.5946,"pickupAddress":"MG Road, Bangalore","dropLatitude":12.9352,"dropLongitude":77.6245,"dropAddress":"Koramangala, Bangalore"}'

# 3. Poll the ride until its status is ACCEPTED
curl http://localhost:8083/api/v1/rides/<rideId>

# 4. Start and complete the ride
curl -X PUT http://localhost:8083/api/v1/rides/<rideId>/start
curl -X PUT http://localhost:8083/api/v1/rides/<rideId>/complete
```

### Integration smoke test

With infrastructure and all three services running:

```bash
python3 tests/integration/e2e_smoke.py
```

The test seeds a unique driver, verifies geospatial lookup, requests a ride, waits for Kafka matching, and starts and completes the ride. It prints the measured request-to-accept duration in milliseconds.

---

## 11. Configuration

The defaults target infrastructure exposed on localhost. Override them with environment variables:

| Variable | Purpose |
|---|---|
| `REDIS_HOST`, `REDIS_PORT` | Redis connection |
| `MYSQL_URL`, `MYSQL_USER`, `MYSQL_PASSWORD` | MySQL connection (ride-service) |
| `KAFKA_BOOTSTRAP_SERVERS` | Kafka brokers |
| `LOCATION_SERVICE_URL` | Location-service address used by matching-service |
| `MYSQL_ROOT_PASSWORD` | Root password for the MySQL container (Docker Compose) |

The cloud stack reads its own settings from `deploy/oracle/.env`:

| Variable | Purpose |
|---|---|
| `PUBLIC_HOST` | Public hostname, for example `<VM-public-IPv4>.sslip.io` |
| `LOCATION_API_KEY` | API key for the location API (at least 32 characters) |
| `RIDE_API_KEY` | API key for the ride API (at least 32 characters) |
| `MYSQL_ROOT_PASSWORD`, `MYSQL_PASSWORD` | Passwords for the cloud MySQL database |

> The default local credentials (`root` / `root`) are for local development only. Never reuse them anywhere shared, and never commit real keys or passwords.

---

## 12. Cloud deployment guide

This guide deploys the full stack (three services, Redis, MySQL and single-node Kafka) to an Oracle Linux VM. The configuration lives in `deploy/oracle/`.

<details>
<summary><strong>Show the step-by-step guide</strong></summary>

**Prerequisites**

- An Oracle Cloud VM. Use an Always Free eligible shape in a region with capacity; eligibility depends on your account and region, so avoid paid shapes, disks and networking resources. A small demo should have at least 1 OCPU and 6 GiB RAM if available.
- Network rules (VM firewall and Oracle Cloud security list or NSG): SSH (`22/tcp`) only from your current IP, and HTTP/HTTPS (`80/tcp`, `443/tcp`) publicly. Do **not** expose Redis (`6379`), MySQL (`3306`), Kafka (`9092`) or the service ports (`8082` to `8084`).
- Docker Engine and the Docker Compose plugin installed on the VM, and the host Nginx service running.

**1. Create the environment file**

Clone this repository on the VM and, from its root:

```bash
cp deploy/oracle/.env.example deploy/oracle/.env
chmod 600 deploy/oracle/.env
```

Edit `deploy/oracle/.env`: set `PUBLIC_HOST` to `<VM-public-IPv4>.sslip.io` (for example `203.0.113.10.sslip.io`, replacing the example IP) and set `LOCATION_API_KEY` to a new key from `openssl rand -hex 32`. Then add fresh secrets for the ride API and the database:

```bash
{
  printf 'RIDE_API_KEY=%s\n' "$(openssl rand -hex 32)"
  printf 'MYSQL_ROOT_PASSWORD=%s\n' "$(openssl rand -hex 32)"
  printf 'MYSQL_PASSWORD=%s\n' "$(openssl rand -hex 32)"
} >> deploy/oracle/.env
chmod 600 deploy/oracle/.env
```

Keep `.env` private. Never commit it or share the keys and passwords.

**2. Forward ACME challenges from Nginx to Caddy**

This lets Caddy obtain a certificate without changing the existing default site:

```bash
set -a
. deploy/oracle/.env
set +a
sed "s/YOUR_PUBLIC_HOST/${PUBLIC_HOST}/" deploy/oracle/nginx-location-service.conf.example \
  | sudo tee /etc/nginx/conf.d/rideflow-location.conf >/dev/null
sudo nginx -t && sudo systemctl reload nginx
```

**3. Open the ports**

Allow inbound HTTP (`80/tcp`) and HTTPS (`443/tcp`) in both the VM firewall and the Oracle Cloud NSG or security list.

**4. Start the stack**

```bash
docker compose --env-file deploy/oracle/.env -f deploy/oracle/docker-compose.yml up -d --build
docker compose --env-file deploy/oracle/.env -f deploy/oracle/docker-compose.yml ps
```

Caddy obtains and renews the TLS certificate for the `sslip.io` hostname. This requires the hostname to resolve to the VM's public IP, ports 80 and 443 to be reachable, and the Nginx challenge forwarding from step 2 to be active.

**5. Verify**

Load the private values into your shell and try the APIs. Add at least one nearby driver before requesting a ride.

```bash
set -a
. deploy/oracle/.env
set +a

# Health
curl "https://${PUBLIC_HOST}/actuator/health"

# Register a driver
curl -X POST "https://${PUBLIC_HOST}/api/v1/locations/drivers/update" \
  -H "Content-Type: application/json" \
  -H "X-API-Key: ${LOCATION_API_KEY}" \
  -d '{"driverId":"cloud-demo-driver","latitude":12.9716,"longitude":77.5946}'

# Request a ride
curl -X POST "https://${PUBLIC_HOST}/api/v1/rides/request" \
  -H "Content-Type: application/json" \
  -H "X-API-Key: ${RIDE_API_KEY}" \
  -d '{"riderId":"cloud-demo-rider","pickupLatitude":12.9716,"pickupLongitude":77.5946,"pickupAddress":"MG Road, Bangalore","dropLatitude":12.9352,"dropLongitude":77.6245,"dropAddress":"Koramangala, Bangalore"}'
```

The ride response contains its ID. Poll `GET /api/v1/rides/{rideId}` with the ride API key until the status is `ACCEPTED`, then start and complete the ride with the corresponding `PUT` endpoints.

**6. Use the API from another machine (optional)**

Retrieve only the two API keys over SSH with your VM's private key, and keep the output local:

```bash
ssh -i /path/to/your-vm-key <vm-user>@<VM-public-IP> \
  'grep -E "^(LOCATION_API_KEY|RIDE_API_KEY)=" <path-to-repo>/deploy/oracle/.env'
```

Never share your private SSH key or the API keys.

**7. Stop or remove the stack**

```bash
# Stop containers, keep the data volumes
docker compose --env-file deploy/oracle/.env -f deploy/oracle/docker-compose.yml down

# Stop containers and delete the data volumes
docker compose --env-file deploy/oracle/.env -f deploy/oracle/docker-compose.yml down -v
```

**Operational notes**

- The cloud profiles reject missing or invalid API keys and refuse keys shorter than 32 characters.
- This single-node deployment is a public demo, not a highly available production setup. Use synthetic coordinates, monitor your Oracle quotas, and back up the persistent volumes if the data matters.

</details>

---

## 13. Testing

Focused Java tests and packaging checks:

```bash
(cd ride-service && ./mvnw -q -Dtest=RideServiceLifecycleTests,RideRequestValidationTests test)
(cd matching-service && ./mvnw -q -Dtest=MatchingServiceTests test)
(cd location-service && ./mvnw -q -Dtest=DriverLocationRequestValidationTests test)
```

| Test or check | Result |
|---|---|
| Ride lifecycle and request validation tests | Passed |
| Matching candidate selection and fallback tests | Passed |
| Location request validation tests | Passed |
| Package each Spring Boot service (`./mvnw -q -DskipTests package`) | Passed |
| Python integration smoke: location lookup, Kafka matching, ride completion | Passed |
| Simultaneous MySQL assignment race | One `204`, one `409`, one assignment row |
| 25 / 50 / 100-VU end-to-end and 50 / 100-VU geo k6 runs | All checks passed; 0 HTTP errors |
| Matching-service restart during tagged load | All 2,366 tagged rides completed; none left matching |
| Cloud deployment checks | Health `UP`; unauthenticated request returns `401`; authenticated location update succeeds |

The Java tests cover ride lifecycle transitions, driver reservation conflicts and release, match-timer recording, candidate fallback and request validation. The Python smoke test is a live integration test and needs Redis, MySQL, Kafka and all three services running.

---

## 14. Performance testing guide

Install [k6](https://grafana.com/docs/k6/latest/set-up/install-k6/). Warm the services first, then collect API and geospatial performance:

```bash
k6 run --summary-trend-stats 'avg,min,med,max,p(50),p(95),p(99)' performance/k6/api-geo.js
```

Collect end-to-end match latency under concurrent ride load. The script seeds a driver pool, requests rides, polls for matching, and completes accepted rides:

```bash
VUS=10 DRIVER_COUNT=10 DURATION=1m \
  k6 run --summary-trend-stats 'avg,min,med,max,p(50),p(95),p(99)' \
  performance/k6/e2e-matching.js
```

Use `VUS=30 DRIVER_COUNT=5` for a contention run.

Check driver-assignment uniqueness after a run:

```bash
docker exec -i mysql-rideshare mysql -uroot -proot ride_db \
  < performance/verify-active-assignments.sql
```

Sample JVM heap, process CPU, container CPU and memory, and Redis memory:

```bash
bash performance/metrics-snapshot.sh
```

Actuator metrics are available at `/actuator/metrics` on each service. Useful series include `http.server.requests`, `jvm.memory.used`, `process.cpu.usage` and ride-service's `rides.match.duration` timer:

```bash
curl 'http://localhost:8083/actuator/metrics/rides.match.duration'
```

**Recording results:** note the date, commit SHA, OS, CPU and RAM, JDK, Docker and k6 versions, VUs, duration, warm-up and all metric outputs. Do not compare runs with different load profiles or machine conditions.

---

## 15. Results

All results in this section were measured against the **local** setup (services, infrastructure and k6 on one machine). The cloud deployment has not been load tested. VU means a k6 virtual user; displayed values are rounded for readability, and full-precision values are in the raw k6 output.

### Test environment

| Item | Value |
|---|---|
| OS | Linux 7.0.0-44 |
| CPU | Intel Core i7-1255U (10 cores / 12 threads) |
| RAM | 14 GiB |
| JDK | Java 21.0.6 |
| Docker | 29.10.1 |
| Load generator | k6 2.4.0 |
| Topology | Single machine: services, infrastructure containers and k6 share the host |
| Dates | 2026-12-16 and 2026-12-17 |

### Initial local API and geo baseline

Measured on 2026-12-16 against the running location service: 5 VUs for 10 seconds, no warm-up. The workload ran driver-location updates and nearby searches.

| Measure | Result |
|---|---:|
| Requests | 29,524 total (2,952.3 requests/s) |
| Iterations | 14,762 |
| HTTP errors | 0 of 29,524 (0%) |
| Redis memory (`used_memory`) | 1,113,208 bytes |

| Latency | p50 | p95 | p99 |
|---|---:|---:|---:|
| All HTTP requests | 1.24 ms | 3.27 ms | 8.03 ms |
| Nearby search | 1.32 ms | 3.43 ms | 8.46 ms |

Infrastructure snapshot (CPU / memory): Kafka 1.65% / 512.9 MiB, MySQL 1.38% / 320.2 MiB, ZooKeeper 0.14% / 107 MiB, Redis 1.29% / 5.4 MiB.

This is a short local baseline, not a production capacity claim.

### End-to-end and concurrency smoke results

Measured on 2026-12-17 against local Redis, MySQL and Kafka. This is a one-run smoke measurement, not a load-test percentile; the integration test polls every 200 ms.

| Measure | Result |
|---|---:|
| Request-to-accepted wall time | 447.98 ms |
| `rides.match.duration` timer sample | 156.46 ms |
| Concurrent reservation race for one driver | 1 HTTP 204, 1 HTTP 409, 1 assignment row |
| Active duplicate-driver count after the race | 0 |

The timer sample is the server-side duration from ride creation to driver assignment. The wall time also includes API calls and polling.

| Resource sample | Result |
|---|---|
| JVM heap used (ride / location / matching) | 70 / 49 / 36 MiB |
| Process CPU usage (ride / location / matching) | 0.09% / 0.00% / 0.00% |
| Redis used memory | 1,167,608 bytes |
| Container CPU / memory: Kafka | 2.18% / 524.1 MiB |
| Container CPU / memory: MySQL | 1.31% / 318.9 MiB |
| Container CPU / memory: Redis | 5.78% / 6.9 MiB |
| Container CPU / memory: ZooKeeper | 0.43% / 104.6 MiB |

Container CPU is a point-in-time `docker stats` sample and varies with background activity.

### Higher-concurrency stress results

Measured on 2026-12-17 with k6 2.4.0, 30-second runs, in the same environment. Each end-to-end iteration requests a ride, polls until matching, then starts and completes it. Five seeded drivers are reused after completion. All k6 checks passed in every run, with 0 HTTP errors.

**End-to-end matching**

| VUs | Drivers | Rides completed | Rides/s | Match p50 | Match p95 | Match p99 |
|---:|---:|---:|---:|---:|---:|---:|
| 25 | 5 | 2,564 | 84.6 | 218 ms | 427 ms | 437 ms |
| 50 | 5 | 2,690 | 87.8 | 620 ms | 826 ms | 837 ms |
| 100 | 5 | 2,505 | 80.5 | 1,230 ms | 1,860 ms | 2,070 ms |

HTTP request duration across all calls in those runs:

| VUs | HTTP requests | p50 | p95 | p99 |
|---:|---:|---:|---:|---:|
| 25 | 13,548 | 6.63 ms | 12.70 ms | 18.17 ms |
| 50 | 17,763 | 5.38 ms | 12.16 ms | 21.06 ms |
| 100 | 24,401 | 4.79 ms | 12.81 ms | 24.93 ms |

**Location update + nearby search** (one update and one search per iteration)

| VUs | Iterations | HTTP requests/s | Geo p50 | Geo p95 | Geo p99 |
|---:|---:|---:|---:|---:|---:|
| 50 | 51,215 | 3,413 | 9.49 ms | 36.68 ms | 45.26 ms |
| 100 | 49,818 | 3,317 | 30.72 ms | 66.46 ms | 85.83 ms |

HTTP request duration across all calls in those runs:

| VUs | HTTP requests | p50 | p95 | p99 |
|---:|---:|---:|---:|---:|
| 50 | 102,430 | 9.73 ms | 36.85 ms | 45.75 ms |
| 100 | 99,636 | 31.80 ms | 67.62 ms | 86.43 ms |

"Match" is the k6 custom ride-match trend; "Geo" is the nearby-search trend. Under the tested profiles, end-to-end p99 was below 500 ms at 25 VUs and above it at 50 VUs. Geo-search p99 was below 50 ms at 50 VUs and above it at 100 VUs, and aggregate throughput declined slightly at 100 VUs. These are discrete local test points, not a fully searched saturation boundary or a production-capacity claim.

**Point-in-time resource samples during end-to-end load**

| Load | Kafka CPU / memory | MySQL CPU / memory | Redis CPU / memory | ZooKeeper CPU / memory | Ride JVM heap |
|---|---:|---:|---:|---:|---:|
| 50 VUs | 27.71% / 647.6 MiB | 82.99% / 305.4 MiB | 1.56% / 6.2 MiB | 0.12% / 100.4 MiB | 79 MiB |
| 100 VUs | 11.47% / 662 MiB | 118.43% / 307.4 MiB | 1.77% / 5.9 MiB | 0.11% / 100.7 MiB | 106 MiB |

CPU and memory are instantaneous `docker stats` samples during active load, not averages. Container CPU can exceed 100% when a container uses multiple cores.

### Contention and uniqueness results

A direct simultaneous reservation race against the MySQL-backed ride-service attempted to reserve one driver for two rides. It returned one HTTP `204` and one HTTP `409`, with exactly one reservation row, and the reservation duplicate count afterwards was `0`.

The 50-VU and 100-VU end-to-end runs (5 drivers each) reported zero HTTP errors and passed their ride request, accepted, start and complete checks, and the recent k6 rides were persisted as `COMPLETED`.

**Data note:** the SQL check also found one **pre-existing** duplicate active-ride driver group in the database: three older `ACCEPTED` rides assigned to `driver:1`, two of which had no corresponding active reservation rows. Reservation uniqueness is enforced and the new test traffic completed, but the full rides table did not have a clean zero-duplicate active-ride count at that time. Those older records were left unchanged.

### Matching-service restart under load

A 45-second end-to-end test at 20 VUs with 10 drivers, with only matching-service restarted during the run; Kafka, ride-service and location-service stayed up. The k6 run used `RUN_ID=restarttest20261217-0050` and extended matching polling to 120 attempts so in-flight rides could finish after recovery.

| Measure | Result |
|---|---:|
| Ride requests / accepted / completed | 2,366 / 2,366 / 2,366 |
| HTTP request errors / failed checks | 0% / 0 of 9,464 |
| Request-to-accept p50 / p95 / p99 | 219 / 434 / 453 ms |
| Longest request-to-accept during the restart | 24.3 s |
| Test rides still `REQUESTED` or `MATCHING` afterwards | 0 |

The restart caused a temporary matching delay (24.3 s maximum), but all 2,366 tagged rides reached `COMPLETED` after the consumer recovered, and no lost ride-matching events were observed. This is a single local recovery test, not a guarantee under all failures. Query the run by its ID:

```bash
RUN_ID=restarttest20261217-0050
docker exec mysql-rideshare mysql -uroot -proot ride_db --batch \
  -e "SELECT status, COUNT(*) FROM rides WHERE rider_id LIKE 'k6-${RUN_ID}-rider-%' GROUP BY status;"
```

---

## 16. Observations

These are interpretations of the numbers above. They are hypotheses to test, not proven causes.

- **End-to-end throughput plateaued while latency grew.** From 25 to 100 VUs, throughput stayed between about 80 and 88 rides/s while median match latency rose from 218 ms to 1,230 ms. Extra virtual users mostly added queueing. Two candidates are the five-driver pool (each ride needs a free driver) and MySQL, whose sampled CPU rose to 83% at 50 VUs and 118% at 100 VUs. Re-running at a fixed VU count with different `DRIVER_COUNT` values (for example 5, 10, 20 and 50) would separate the two.
- **Client-measured latency includes polling.** The k6 end-to-end figures include the client's polling interval. The server-side `rides.match.duration` timer (156.46 ms in the single smoke sample, against 447.98 ms wall time) is a better measure of matching itself.
- **Geo-search latency rose between 50 and 100 VUs.** p99 went from about 45 ms to about 86 ms while throughput dipped slightly. Because k6, three JVMs and the infrastructure containers share one machine, the load generator may be part of the limit, so check per-process CPU during these runs before attributing it to Redis or the service.
- **Memory stayed small.** Redis used about 1.1 to 1.2 MB, and JVM heap stayed between 36 and 106 MiB in the sampled runs.

---

## 17. Limitations

- **Benchmarks are local.** All load-test measurements are single-machine runs where k6, services and infrastructure share one host, so they show relative behavior rather than production capacity. The cloud deployment has not been load tested.
- **The cloud demo is a single VM** with no redundancy and no availability guarantee. Its hostname is tied to the VM's IP address.
- **Access control is limited to static API keys** on the cloud deployment. There is no per-user authentication or authorization.
- **Local and cloud differ:** the local stack uses Kafka with ZooKeeper and default development credentials, while the cloud stack uses single-node Kafka in KRaft mode.
- **Matching uses a fixed 5 km radius** and distance from the geospatial index, not road-network ETA.
- **End-to-end results use a small driver pool** (5 or 10 drivers) and short 30 to 45 second runs.
- **Tests:** the Java tests documented here are a focused subset, and there is no CI pipeline yet.

---

## 18. Roadmap

- [ ] GitHub Actions CI for unit tests and the packaging check, plus automated image builds
- [ ] Integration tests with Testcontainers instead of a manually started stack
- [ ] Load test and monitor the cloud deployment, and report network-inclusive latency
- [ ] Prometheus and Grafana dashboards for the Actuator metrics
- [ ] Percentile histograms for `rides.match.duration`
- [ ] Larger driver-pool experiments to find the real end-to-end bottleneck
- [ ] Per-user authentication and authorization, and API key rotation
- [ ] Rate limiting at the public edge
- [ ] Driver location expiry and availability tracking
- [ ] Idempotency keys for ride requests and a dead-letter topic for failed events
- [ ] Road-network ETA in matching

---

## 19. Author

**Armaan Mulani**
Computer Science undergraduate at VIT Bhopal, focused on backend engineering, distributed systems and full-stack development.

I built this project to understand how real-time systems fit together: geospatial lookups in Redis, event-driven matching over Kafka, consistency enforced by the database rather than by application code, and performance claims backed by repeatable load tests. I then deployed the full stack to a cloud VM to practise containerization, HTTPS, reverse proxying and securing a public endpoint.

**Technologies used:** Java 21, Spring Boot, Apache Kafka, Redis, MySQL, Docker, Caddy, Nginx, k6.

**Other projects:** [NettyGate](https://github.com/armaanmulani/nettygate), a Netty-based Layer-7 gateway and load balancer with Redis rate limiting and a Kafka-driven control plane.

**Contact**

- GitHub: [armaanmulani](https://github.com/armaanmulani)
- LinkedIn: [armaanmulani](https://linkedin.com/in/armaanmulani)
- Email: armaan.mulani@outlook.com

Feedback, questions and suggestions are welcome. Please open an issue on this repository.
