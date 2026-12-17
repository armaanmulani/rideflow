<!--
=====================================================================
HOW TO USE THIS FILE
1. Rename it to README.md in your repository root.
2. Search for "UPDATE" (Ctrl+F). Each UPDATE comment marks a detail I could
   not verify from the material you sent (API payloads, exact paths, the
   commit SHA, how result events are consumed). Confirm or fill each one,
   then delete the comment. They are invisible on GitHub.
3. All benchmark numbers in this file were copied from your own README.
   Do not change them unless you re-run the tests.
=====================================================================
-->

# Uber-Style Ride-Hailing Backend: Real-Time Driver Matching

A Spring Boot microservices backend that matches ride requests with the nearest available driver in real time. Driver positions live in **Redis** (geospatial index), ride state lives in **MySQL**, and requests flow through **Kafka** to a dedicated matching service. A database constraint guarantees that a driver can never be assigned to two active rides.

> Educational project. It is not affiliated with or endorsed by Uber.

<p>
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
3. [Architecture](#3-architecture)
4. [Ride lifecycle and matching](#4-ride-lifecycle-and-matching)
5. [Concurrency and consistency](#5-concurrency-and-consistency)
6. [Tech stack](#6-tech-stack)
7. [Repository structure](#7-repository-structure)
8. [Getting started](#8-getting-started)
   - [Optional Oracle Cloud full-stack demo](#optional-oracle-cloud-full-stack-demo)
9. [API quickstart](#9-api-quickstart)
10. [Configuration](#10-configuration)
11. [Testing](#11-testing)
12. [Performance testing guide](#12-performance-testing-guide)
13. [Results](#13-results)
14. [Observations](#14-observations)
15. [Limitations](#15-limitations)
16. [Roadmap](#16-roadmap)
17. [Author](#17-author)

---

## 1. Overview

The system is split into three services with separate responsibilities:

| Service | Port | Responsibility |
|---|---:|---|
| `location-service` | 8082 | Stores driver positions in Redis and searches for nearby drivers |
| `ride-service` | 8083 | Persists ride requests and manages the ride lifecycle |
| `matching-service` | 8084 | Matches ride requests with nearby drivers using Kafka |

The services communicate in two ways: **asynchronously through Kafka** (ride and match events) and **synchronously through HTTP** (Spring Cloud OpenFeign calls from matching to location and ride services).

This repository contains the backend services and local infrastructure only. It does not include rider or driver mobile clients.

<!-- UPDATE: add one or two sentences on why you built it (for example, learning event-driven design and concurrency control) if you want a personal note here. -->

---

## 2. Key results

Measured locally on one machine (see [Results](#13-results) for the full tables and test conditions).

| What | Result |
|---|---|
| Nearby-driver search latency (5 VUs) | p50 1.32 ms, p95 3.43 ms, p99 8.46 ms |
| Location update + nearby search (50 VUs) | about 3,413 HTTP req/s, p99 45.26 ms |
| End-to-end match, request to accepted (25 VUs) | p50 218 ms, p95 427 ms, p99 437 ms, about 84.6 rides/s |
| Errors across all load runs listed below | 0 HTTP errors |
| Simultaneous reservation of one driver by two rides | exactly one succeeds (HTTP 204), one is rejected (HTTP 409), one assignment row |
| Matching-service restart during load (2,366 rides) | all 2,366 rides completed; longest request-to-accept 24.3 s during the restart |

These are single-host local results, not production capacity claims.

---

## 3. Architecture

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

<!-- UPDATE: confirm the arrows. In particular, state whether ride-service consumes ride.matched and ride.match.failed, or whether matching-service updates the ride through a Feign call, and adjust the diagram and section 4 to match your code. -->

### Why this design

| Decision | Reason |
|---|---|
| Redis `GEOADD` and radius search for driver positions | Fast in-memory geospatial lookups for frequently updated locations |
| Kafka between ride creation and matching | The request is accepted and stored immediately; matching happens asynchronously and survives a matching-service restart (see the restart test) |
| MySQL primary key on active driver assignments | The database, not application code, guarantees one active ride per driver |
| Separate services | Location writes, ride state and matching can be scaled and changed independently |
| Feign clients for matching-to-location and matching-to-ride calls | Simple, typed synchronous calls where an immediate answer is needed |

---

## 4. Ride lifecycle and matching

### Flow

1. A rider requests a ride through `ride-service`, which persists it.
2. The ride is published to the Kafka topic `ride.requested`.
3. `matching-service` consumes the event and asks `location-service` for nearby drivers.
4. Matching chooses the **closest available driver within 5 km** and asks `ride-service` to reserve that driver (see [Concurrency](#5-concurrency-and-consistency)).
5. On success the ride becomes `ACCEPTED` and `ride.matched` is published. If there is no available driver, the ride is marked `NO_DRIVERS_AVAILABLE` and `ride.match.failed` is published.
6. The rider can read the result with `GET /api/v1/rides/{rideId}`. An accepted ride is then started and completed through `PUT /api/v1/rides/{rideId}/start` and `PUT /api/v1/rides/{rideId}/complete`.

<!-- UPDATE: list the full set of ride statuses in your enum (the results mention REQUESTED, MATCHING, ACCEPTED, COMPLETED and NO_DRIVERS_AVAILABLE; add STARTED or any others if they exist). -->

### Kafka topics

| Topic | Meaning |
|---|---|
| `ride.requested` | A new ride needs a driver |
| `ride.matched` | A driver was assigned |
| `ride.match.failed` | No driver could be assigned |

### Matching rule

Candidates come from the geospatial search around the pickup point; the closest available driver within 5 km is chosen. Candidate selection and fallback behavior is covered by `MatchingServiceTests`.

---

## 5. Concurrency and consistency

Two matching attempts can race for the same driver. The system prevents a double assignment like this:

- `ride-service` owns a table `active_driver_assignments`. **Matching only assigns a driver after `ride-service` has inserted a row for that driver.**
- The table's **primary key makes an active driver assignment unique**, so only one of two simultaneous inserts can succeed.
- The loser receives HTTP `409` and the winner HTTP `204`.
- When a ride finishes, the driver's reservation is released.

**Verified by**

- A direct simultaneous reservation race against the MySQL-backed ride-service: one `204`, one `409`, exactly one reservation row, zero duplicates afterwards.
- A SQL check that reports duplicates in reservations and across active rides:

```bash
docker exec -i mysql-rideshare mysql -uroot -proot ride_db \
  < performance/verify-active-assignments.sql
```

See [Results](#13-results) for one pre-existing data issue found by this check and how it is handled.

---

## 6. Tech stack

| Area | Technologies |
|---|---|
| Language / runtime | Java 21 (tested with OpenJDK 21.0.6) |
| Application framework | Spring Boot 4.1.2; Spring Cloud 2025.1.5 for matching-service |
| HTTP APIs | Spring MVC, Bean Validation, Spring Cloud OpenFeign |
| Messaging | Apache Kafka with ZooKeeper; Spring for Apache Kafka; Jackson JSON serialization |
| Geospatial lookup | Redis 7 (`GEOADD` and radius search) through Spring Data Redis |
| Persistence | MySQL 8.0 through Spring Data JPA / Hibernate |
| Metrics | Spring Boot Actuator and Micrometer |
| Infrastructure | Docker Compose; Redis `7-alpine`, MySQL `8.0`, Confluent Kafka and ZooKeeper `7.4.0` |
| Testing / load generation | JUnit 5, Mockito, Maven Wrapper, Python standard-library integration smoke test, k6 2.4.0 |

---

## 7. Repository structure

<!-- UPDATE: replace with the real output of tree -L 2 (excluding target/ and .git) if it differs. -->

```
.
├── docker-compose.yml                 # Redis, MySQL, Kafka, ZooKeeper
├── location-service/                  # Spring Boot, port 8082
├── ride-service/                      # Spring Boot, port 8083
├── matching-service/                  # Spring Boot, port 8084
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

## 8. Getting started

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

### Optional Oracle Cloud full-stack demo

The Oracle Cloud deployment runs all three Spring services with Redis, MySQL and Kafka on one Oracle Linux VM. Caddy provides HTTPS, while the existing host Nginx forwards ACME HTTP challenges to Caddy; databases, Kafka and service ports remain private. The public location and ride APIs require separate `X-API-Key` values; the local development profile is unchanged. Deployment files are in `deploy/oracle/`.

**Live demo:** [`https://161.118.175.215.sslip.io`](https://161.118.175.215.sslip.io) (health endpoint: `/actuator/health`; location and ride API endpoints require their private API keys).

#### What the cloud demo adds

- **Full application flow in the cloud:** deploys `location-service`, `ride-service`, and `matching-service` together, so ride requests are matched and updated end-to-end rather than only testing location lookup.
- **Cloud-managed service wiring:** Redis stores driver geospatial data, MySQL persists rides and driver reservations, and single-node Kafka in KRaft mode carries ride and matching events. Services communicate over a private Docker network.
- **Container builds for all services:** each Spring Boot service has a multi-stage Java 21 Dockerfile; Compose builds and starts the complete stack.
- **Public HTTPS API routing:** Caddy obtains and renews the TLS certificate; the VM's existing Nginx forwards ACME HTTP challenges to Caddy. The public hostname routes the location and ride APIs and exposes the health endpoint.
- **Separate API-key protection:** location and ride APIs use different keys; matching forwards the location key internally when it looks up nearby drivers. The cloud security profile does not change local development behavior.
- **Private data and infrastructure:** Redis, MySQL, Kafka, and the application ports are not published publicly. Redis, MySQL, and Kafka data use persistent volumes.
- **Cloud deployment configuration:** `deploy/oracle/` contains the Compose stack, Caddy and Nginx routing configuration, and an environment-variable template. Real keys and database passwords belong only in the VM's ignored `.env` file.

Use an Oracle Cloud VM with an Always Free eligible shape in a region with capacity. Oracle free-tier availability and eligibility depend on your account and region; avoid paid shapes, disks or networking resources. A small demo should have at least 1 OCPU and 6 GiB RAM if available. Configure the VM's network security list/NSG to allow SSH (`22/tcp`) only from your current IP and HTTP/HTTPS (`80/tcp`, `443/tcp`) publicly. Do not expose Redis (`6379`) or location-service (`8082`).

Install Docker Engine and the Docker Compose plugin on the VM, and ensure the host Nginx service is running. Clone this repository, then from its root:

```bash
cp deploy/oracle/.env.example deploy/oracle/.env
chmod 600 deploy/oracle/.env
```

Edit `deploy/oracle/.env`: set `PUBLIC_HOST` to `<VM-public-IPv4>.sslip.io` (for example `203.0.113.10.sslip.io`, replacing the example IP) and set `LOCATION_API_KEY` to a new key generated by `openssl rand -hex 32`. Add fresh secrets for ride API access and the dedicated MySQL database:

```bash
{
  printf 'RIDE_API_KEY=%s\n' "$(openssl rand -hex 32)"
  printf 'MYSQL_ROOT_PASSWORD=%s\n' "$(openssl rand -hex 32)"
  printf 'MYSQL_PASSWORD=%s\n' "$(openssl rand -hex 32)"
} >> deploy/oracle/.env
chmod 600 deploy/oracle/.env
```

Keep `.env` private and never commit or paste the API keys or database passwords into chat.

Configure Nginx to route the hostname's ACME challenge requests to Caddy, without changing the existing default site:

```bash
set -a
. deploy/oracle/.env
set +a
sed "s/YOUR_PUBLIC_HOST/${PUBLIC_HOST}/" deploy/oracle/nginx-location-service.conf.example \
  | sudo tee /etc/nginx/conf.d/rideflow-location.conf >/dev/null
sudo nginx -t && sudo systemctl reload nginx
```

Allow inbound HTTPS (`443/tcp`) in the VM firewall and Oracle Cloud NSG/security list. Then start the deployment. The Compose stack builds and runs the three application images plus Redis, MySQL and single-node Kafka in KRaft mode:

```bash
docker compose --env-file deploy/oracle/.env -f deploy/oracle/docker-compose.yml up -d --build
docker compose --env-file deploy/oracle/.env -f deploy/oracle/docker-compose.yml ps
```

Caddy will obtain and renew an HTTPS certificate for the `sslip.io` hostname. This requires the hostname to resolve to the VM's public IP, inbound ports 80 and 443 to be reachable, and the Nginx challenge proxy above to be active. Load the private values from `.env` into your shell to try the APIs:

```bash
set -a
. deploy/oracle/.env
set +a
curl "https://${PUBLIC_HOST}/actuator/health"
curl -X POST "https://${PUBLIC_HOST}/api/v1/locations/drivers/update" \
  -H "Content-Type: application/json" \
  -H "X-API-Key: ${LOCATION_API_KEY}" \
  -d '{"driverId":"cloud-demo-driver","latitude":12.9716,"longitude":77.5946}'
curl -X POST "https://${PUBLIC_HOST}/api/v1/rides/request" \
  -H "Content-Type: application/json" \
  -H "X-API-Key: ${RIDE_API_KEY}" \
  -d '{"riderId":"cloud-demo-rider","pickupLatitude":12.9716,"pickupLongitude":77.5946,"pickupAddress":"MG Road, Bangalore","dropLatitude":12.9352,"dropLongitude":77.6245,"dropAddress":"Koramangala, Bangalore"}'
```

Add at least one nearby driver with the location update call before requesting a ride. The ride response contains its ID; poll `GET /api/v1/rides/{rideId}` with the ride API key until its status is `ACCEPTED`, then start and complete it using the corresponding `PUT` endpoints. The cloud profiles reject missing or invalid API keys and refuse keys shorter than 32 characters. Matching receives the location API key through its private Feign client configuration. MySQL, Kafka, Redis and service ports are not published to the host network. This single-node deployment is a public demo, not a highly available production setup: use synthetic coordinates, monitor Oracle quotas, and back up the persistent data volumes if they matter. To use the API from another machine, retrieve only the two API keys over SSH using your VM's private key, then keep the output local:

```bash
ssh -i /path/to/your-vm-key opc@161.118.175.215 \
  'grep -E "^(LOCATION_API_KEY|RIDE_API_KEY)=" ~/rideflow-deploy/deploy/oracle/.env'
```

Do not paste these values into chat or commit them. Never share private SSH keys or API secrets.

### Stop the infrastructure

```bash
docker compose down
```

To also remove the local MySQL data volume, use `docker compose down -v`.

---

## 9. API quickstart

| Service | Method | Endpoint | Purpose |
|---|---|---|---|
| location-service | `POST` | `/api/v1/locations/drivers/update` | Store or update a driver's position |
| ride-service | `POST` | `/api/v1/rides/request` | Request a ride |
| ride-service | `GET` | `/api/v1/rides/{rideId}` | Read ride status and matching result |
| ride-service | `PUT` | `/api/v1/rides/{rideId}/start` | Start an accepted ride |
| ride-service | `PUT` | `/api/v1/rides/{rideId}/complete` | Complete a ride |

<!-- UPDATE: add the nearby-driver search endpoint of location-service (path, method and parameters) to this table. -->

End-to-end flow:

1. Post driver locations to `POST http://localhost:8082/api/v1/locations/drivers/update`.
2. Request a ride at `POST http://localhost:8083/api/v1/rides/request`.
3. Check `GET http://localhost:8083/api/v1/rides/{rideId}` for the matching result.
4. Start and complete an accepted ride with `PUT /api/v1/rides/{rideId}/start` and `PUT /api/v1/rides/{rideId}/complete`.

<!-- UPDATE: add copy-paste curl examples with real JSON bodies for steps 1 and 2. The exact payloads are in tests/integration/e2e_smoke.py. Show one example response for GET /api/v1/rides/{rideId} too. -->

### Integration smoke test

With infrastructure and all three services running:

```bash
python3 tests/integration/e2e_smoke.py
```

The test seeds a unique driver, verifies geospatial lookup, requests a ride, waits for Kafka matching, and starts and completes the ride. It prints the measured request-to-accept duration in milliseconds.

---

## 10. Configuration

The defaults target infrastructure exposed on localhost. Override them with environment variables:

| Variable | Purpose |
|---|---|
| `REDIS_HOST`, `REDIS_PORT` | Redis connection |
| `MYSQL_URL`, `MYSQL_USER`, `MYSQL_PASSWORD` | MySQL connection (ride-service) |
| `KAFKA_BOOTSTRAP_SERVERS` | Kafka brokers |
| `LOCATION_SERVICE_URL` | Location-service address used by matching-service |
| `MYSQL_ROOT_PASSWORD` | Root password for the MySQL container (Docker Compose) |

> The default credentials (`root` / `root`) are for local development only. Never reuse them anywhere shared.

---

## 11. Testing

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

The Java tests cover ride lifecycle transitions, driver reservation conflicts and release, match-timer recording, candidate fallback and request validation. The Python smoke test is a live integration test and needs Redis, MySQL, Kafka and all three services running.

<!-- UPDATE: these are the focused tests you ran. If you also run the full suite per service with ./mvnw test, say so here and add the test counts. -->

---

## 12. Performance testing guide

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

## 13. Results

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

<!-- UPDATE: add the commit SHA that was tested (run: git rev-parse --short HEAD) and say whether the laptop was plugged in. -->

### Initial local API and geo baseline

Measured on 2026-12-16 against the running location service: 5 VUs for 10 seconds, no warm-up. The workload ran driver-location updates and nearby searches.

| Result | Measurement |
|---|---:|
| Requests | 29,524 total / 2,952.3 combined RPS |
| Iterations | 14,762 |
| HTTP errors | 0 / 29,524 (0%) |
| HTTP latency | p50 1.24 ms / p95 3.27 ms / p99 8.03 ms |
| Nearby-search latency | p50 1.32 ms / p95 3.43 ms / p99 8.46 ms |
| Redis memory | 1,113,208 bytes (`used_memory`) |
| Infra CPU / memory snapshot | Kafka 1.65% / 512.9 MiB; MySQL 1.38% / 320.2 MiB; ZooKeeper 0.14% / 107 MiB; Redis 1.29% / 5.4 MiB |

This is a short local baseline, not a production capacity claim.

### End-to-end and concurrency smoke results

Measured on 2026-12-17 using the updated services against local Redis, MySQL and Kafka. This is a one-run smoke measurement, not a load-test percentile; the integration test polls every 200 ms.

| Result | Measurement |
|---|---:|
| Request-to-accepted wall time | 447.98 ms |
| `rides.match.duration` timer sample | 156.46 ms |
| Concurrent reservation race for one driver | 1 HTTP 204, 1 HTTP 409; 1 assignment row |
| Active duplicate-driver count after the race | 0 |
| JVM heap used (ride / location / matching) | 70 / 49 / 36 MiB |
| Process CPU ratio (ride / location / matching) | 0.00093 / 0.00000 / 0.00000 |
| Redis used memory | 1,167,608 bytes |
| Container CPU / memory (Kafka) | 2.18% / 524.1 MiB |
| Container CPU / memory (MySQL) | 1.31% / 318.9 MiB |
| Container CPU / memory (Redis) | 5.78% / 6.9 MiB |
| Container CPU / memory (ZooKeeper) | 0.43% / 104.6 MiB |

The timer sample is the server-side duration from ride creation to driver assignment. The smoke wall time also includes API calls and polling. Container CPU is a point-in-time `docker stats` sample and varies with background activity.

### Higher-concurrency stress results

Measured on 2026-12-17 using k6 2.4.0, 30-second runs, in the same environment. Each end-to-end iteration requests a ride, polls until matching, then starts and completes it. Five seeded drivers are reused after completion. End-to-end throughput is completed iterations per second; geo throughput is total HTTP requests per second (one location update and one nearby search per iteration).

| Workload | VUs / drivers | Iterations / throughput | Measured p50 / p95 / p99 | HTTP p50 / p95 / p99 | Errors / checks |
|---|---:|---:|---:|---:|---:|
| E2E matching | 25 / 5 | 2,564 / 84.638695 rides/s | 218 / 427 / 437 ms | 6.63 / 12.70 / 18.17 ms | 0 / 13,548 HTTP requests; all checks passed |
| E2E matching | 50 / 5 | 2,690 / 87.765714 rides/s | 620 / 826 / 837.11 ms | 5.38 / 12.16 / 21.06 ms | 0 / 17,763 HTTP requests; all checks passed |
| E2E matching | 100 / 5 | 2,505 / 80.458806 rides/s | 1,230 / 1,860 / 2,070 ms | 4.79 / 12.81 / 24.93 ms | 0 / 24,401 HTTP requests; all checks passed |
| Location update + geo search | 50 / n/a | 51,215 / 3,412.970590 HTTP req/s | Geo: 9.49 / 36.68 / 45.26 ms | 9.73 / 36.85 / 45.75 ms | 0 / 102,430 HTTP requests; all checks passed |
| Location update + geo search | 100 / n/a | 49,818 / 3,317.044342 HTTP req/s | Geo: 30.72 / 66.46 / 85.83 ms | 31.80 / 67.62 / 86.43 ms | 0 / 99,636 HTTP requests; all checks passed |

"Measured" is the k6 custom end-to-end ride-match trend or geo-search trend; "HTTP" is the aggregate HTTP request-duration trend. Under the tested profiles, end-to-end p99 was below 500 ms at 25 VUs and above it at 50 VUs. Geo-search p99 was below 50 ms at 50 VUs and above it at 100 VUs, and aggregate throughput declined slightly at 100 VUs. These are discrete local test points, not a fully searched saturation boundary or a production-capacity claim.

Point-in-time resource samples during end-to-end load:

| Load | Kafka CPU / memory | MySQL CPU / memory | Redis CPU / memory | ZooKeeper CPU / memory | Ride JVM heap |
|---|---:|---:|---:|---:|---:|
| 50 VUs | 27.71% / 647.6 MiB | 82.99% / 305.4 MiB | 1.56% / 6.2 MiB | 0.12% / 100.4 MiB | 79 MiB |
| 100 VUs | 11.47% / 662 MiB | 118.43% / 307.4 MiB | 1.77% / 5.9 MiB | 0.11% / 100.7 MiB | 106 MiB |

CPU and memory are instantaneous `docker stats` samples during active load, not averages. Container CPU can exceed 100% when using multiple cores.

### Contention and uniqueness results

A direct simultaneous reservation race against the MySQL-backed ride-service attempted to reserve one driver for two rides. It returned one HTTP `204` and one HTTP `409`, with exactly one reservation row, and the reservation duplicate count afterwards was `0`.

The 50-VU / 5-driver and 100-VU / 5-driver k6 runs each reported zero HTTP errors and passed their ride request, accepted, start and complete checks; the recent k6 rides were persisted as `COMPLETED`.

**Data note:** the SQL check also found one **pre-existing** duplicate active-ride driver group in the database: three older `ACCEPTED` rides assigned to `driver:1`, two of which had no corresponding active reservation rows. So reservation uniqueness is enforced and the new test traffic completed, but the whole existing rides table did not have a clean zero-duplicate active-ride count at that time. Those old records were left unchanged.

<!-- UPDATE: clean up the stale rows (or reset the data with docker compose down -v), re-run performance/verify-active-assignments.sql, and if it now reports zero duplicates, replace the Data note above with one sentence saying so. A clean result is a stronger claim than an explained exception. -->

### Matching-service restart under load

A 45-second end-to-end test at 20 VUs with 10 drivers, with only matching-service restarted during the run; Kafka, ride-service and location-service stayed up. The k6 run used `RUN_ID=restarttest20261217-0050` and extended matching polling to 120 attempts so in-flight rides could finish after recovery.

| Result | Measurement |
|---|---:|
| Ride requests / accepted / completed | 2,366 / 2,366 / 2,366 |
| HTTP request errors / failed checks | 0% / 0 of 9,464 |
| Request-to-accept p50 / p95 / p99 | 219 / 434 / 453 ms |
| Longest request-to-accept during restart | 24.3 s |
| Persisted test rides still `REQUESTED` or `MATCHING` | 0 |

The restart caused a temporary matching delay (24.3-second maximum), but all 2,366 tagged rides reached `COMPLETED` after the consumer recovered; no lost ride-matching events were observed in this run. This is a single local recovery test, not a guarantee under all failures. Query the run by its ID:

```bash
RUN_ID=restarttest20261217-0050
docker exec mysql-rideshare mysql -uroot -proot ride_db --batch \
  -e "SELECT status, COUNT(*) FROM rides WHERE rider_id LIKE 'k6-${RUN_ID}-rider-%' GROUP BY status;"
```

---

## 14. Observations

These are interpretations of the numbers above. They are hypotheses to test, not proven causes.

- **End-to-end throughput plateaued while latency grew.** From 25 to 100 VUs, throughput stayed between about 80 and 88 rides/s while median latency rose from 218 ms to 1,230 ms. Extra virtual users mostly added queueing. Two candidates are the five-driver pool (each ride needs a free driver) and MySQL, whose sampled CPU rose to 83% at 50 VUs and 118% at 100 VUs. Re-running at a fixed VU count with different `DRIVER_COUNT` values (for example 5, 10, 20, 50) would separate the two.
- **Client-measured latency includes polling.** The k6 end-to-end figures include the client's polling interval. The server-side `rides.match.duration` timer (156.46 ms in the single smoke sample, against 447.98 ms wall time) is a better measure of matching itself.
- **Geo-search latency rose between 50 and 100 VUs.** p99 went from about 45 ms to about 86 ms while throughput dipped slightly. Because k6, three JVMs and the infrastructure containers share one machine, the load generator may be part of the limit, so check per-process CPU during these runs before attributing it to Redis or the service.
- **Memory stayed small.** Redis used about 1.1 to 1.2 MB, and JVM heap stayed between 36 and 106 MiB in the sampled runs.

---

## 15. Limitations

- All measurements are single-machine local runs (load generator, services and infrastructure share one host), so they show relative behavior rather than production capacity.
- The infrastructure is a local Docker Compose setup, not a production deployment.
- Matching uses a fixed 5 km radius and distance from the geospatial index, not road-network ETA.
- <!-- UPDATE: describe how stale driver locations are handled (for example expiry of drivers who stopped sending updates), or state that they are not. -->
- <!-- UPDATE: state whether the APIs have authentication. If they do not, say so here: no authentication or authorization is implemented. -->
- Default credentials in the Compose setup are for local development only.
- The end-to-end results use a small driver pool (5 or 10 drivers) and a 30 to 45 second duration.
- The Java tests documented here are a focused subset; there is no CI pipeline yet.

---

## 16. Roadmap

<!-- UPDATE: keep only items you genuinely plan to do. -->

- [ ] GitHub Actions CI running unit tests and the packaging check
- [ ] Integration tests with Testcontainers instead of a manually started stack
- [ ] Prometheus and Grafana dashboards for the Actuator metrics
- [ ] Percentile histograms for `rides.match.duration`
- [ ] Larger driver-pool experiments to find the real end-to-end bottleneck
- [ ] Driver location expiry and availability tracking
- [ ] Authentication and authorization
- [ ] Idempotency keys for ride requests and a dead-letter topic for failed events
- [ ] Road-network ETA in matching

---

## 17. Author

**Armaan Mulani**

[GitHub](https://github.com/armaanmulani) | [LinkedIn](https://linkedin.com/in/armaanmulani)

<!-- UPDATE: add a LICENSE file (MIT is common) and a license line here if you want others to reuse the code. -->
