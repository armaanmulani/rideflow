# Uber Application

A Spring Boot ride-sharing backend split into three services:

| Service | Port | Responsibility |
|---|---:|---|
| `location-service` | 8082 | Stores driver positions in Redis and searches nearby drivers |
| `ride-service` | 8083 | Persists ride requests and manages ride lifecycle |
| `matching-service` | 8084 | Matches ride requests with nearby drivers using Kafka |

## Technology stack

| Area | Technologies |
|---|---|
| Language / runtime | Java 21 (tested with OpenJDK 21.0.6) |
| Application framework | Spring Boot 4.1.2; Spring Cloud 2025.1.5 for matching-service |
| HTTP APIs | Spring MVC, Bean Validation, Spring Cloud OpenFeign for matching-to-location and matching-to-ride calls |
| Messaging | Apache Kafka with ZooKeeper; Spring for Apache Kafka and Jackson JSON serialization |
| Geospatial lookup | Redis 7 (`GEOADD` / radius search) through Spring Data Redis |
| Persistence | MySQL 8.0 through Spring Data JPA / Hibernate |
| Metrics | Spring Boot Actuator and Micrometer |
| Infrastructure | Docker Compose; Redis `7-alpine`, MySQL `8.0`, Confluent Kafka and ZooKeeper `7.4.0` |
| Testing / load generation | JUnit 5, Mockito, Maven Wrapper, Python standard-library integration smoke test, k6 2.4.0 |

This repository implements the backend services and local infrastructure; it does not include rider/driver mobile clients.

## Requirements

- Java 21
- Docker Compose

## Start the infrastructure

From the repository root:

```bash
docker compose up -d
docker compose ps
```

Wait until Redis, MySQL, and Kafka report healthy before starting the services. Kafka may take longer on its first start.

The local-development MySQL password defaults to `root`, matching the application's local defaults. Override it before startup if needed:

```bash
MYSQL_ROOT_PASSWORD='your-local-password' docker compose up -d
```

Set `MYSQL_PASSWORD` to the same value when running `ride-service`. These defaults are for local development only.

## Run the services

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

The defaults target infrastructure exposed on localhost. Configuration can be overridden with `REDIS_HOST`, `REDIS_PORT`, `MYSQL_URL`, `MYSQL_USER`, `MYSQL_PASSWORD`, `KAFKA_BOOTSTRAP_SERVERS`, and `LOCATION_SERVICE_URL`.

## End-to-end flow

1. Post driver locations to `POST http://localhost:8082/api/v1/locations/drivers/update`.
2. Request a ride at `POST http://localhost:8083/api/v1/rides/request`.
3. Check `GET http://localhost:8083/api/v1/rides/{rideId}` for the matching result.
4. Start and complete an accepted ride with `PUT /api/v1/rides/{rideId}/start` and `PUT /api/v1/rides/{rideId}/complete`.

Ride events flow through Kafka topics `ride.requested`, `ride.matched`, and `ride.match.failed`. Matching currently chooses the closest available driver within 5 km. A ride without a nearby driver is marked `NO_DRIVERS_AVAILABLE`.

## Stop infrastructure

```bash
docker compose down
```

To also remove the local MySQL data volume, use `docker compose down -v`.

## Integration smoke test

With infrastructure and all three services running, execute the live API/Kafka/Redis/MySQL flow:

```bash
python3 tests/integration/e2e_smoke.py
```

The test seeds a unique driver, verifies geospatial lookup, requests a ride, waits for Kafka matching, and starts/completes the ride. It prints the measured request-to-accept duration in milliseconds.

### Automated test coverage

The following focused Java tests and packaging checks passed for the metrics/concurrency changes:

```bash
(cd ride-service && ./mvnw -q -Dtest=RideServiceLifecycleTests,RideRequestValidationTests test)
(cd matching-service && ./mvnw -q -Dtest=MatchingServiceTests test)
(cd location-service && ./mvnw -q -Dtest=DriverLocationRequestValidationTests test)
```

| Test/check | Result |
|---|---|
| Ride lifecycle and request validation tests | Passed |
| Matching candidate selection/fallback tests | Passed |
| Location request validation tests | Passed |
| Package each Spring Boot service (`./mvnw -q -DskipTests package`) | Passed |
| Python integration smoke: location lookup → Kafka matching → ride completion | Passed |
| Simultaneous MySQL assignment race | One `204`, one `409`, one assignment row |
| 25/50/100-VU E2E and 50/100-VU geo k6 runs | All checks passed; 0 HTTP errors |
| Matching restart during tagged load | All 2,366 tagged rides completed; none left matching |

The Java tests cover ride lifecycle transitions, driver reservation conflicts and release, match-timer recording, candidate fallback, and request validation. The Python smoke test is a live integration test and requires Redis, MySQL, Kafka, and all three services to be running.

## Performance and runtime metrics

Install [k6](https://grafana.com/docs/k6/latest/set-up/install-k6/) on Ubuntu. Warm the services first, then collect API and geospatial performance with:

```bash
k6 run --summary-trend-stats 'avg,min,med,max,p(50),p(95),p(99)' performance/k6/api-geo.js
```

Collect end-to-end match latency under concurrent ride load (the script seeds a driver pool, requests rides, polls for matching, and completes accepted rides):

```bash
VUS=10 DRIVER_COUNT=10 DURATION=1m \
  k6 run --summary-trend-stats 'avg,min,med,max,p(50),p(95),p(99)' \
  performance/k6/e2e-matching.js
```

Use `VUS=30 DRIVER_COUNT=5` for a contention run. Matching only assigns a driver after ride-service has inserted a row in `active_driver_assignments`; its primary key makes an active driver assignment unique. The SQL check reports duplicates both in reservations and across active rides:

```bash
docker exec -i mysql-rideshare mysql -uroot -proot ride_db \
  < performance/verify-active-assignments.sql
```

Sample JVM heap, process CPU, container CPU/memory, and Redis memory after the run:

```bash
bash performance/metrics-snapshot.sh
```

Actuator metrics are available at `/actuator/metrics` on each service. Useful series include `http.server.requests`, `jvm.memory.used`, `process.cpu.usage`, and ride-service's `rides.match.duration` timer. For the match timer:

```bash
curl 'http://localhost:8083/actuator/metrics/rides.match.duration'
```

For resume-quality results, record the date, commit SHA, OS/CPU/RAM, JDK, Docker versions, k6 version, VUs/duration, warm-up, and all metric outputs. Do not compare runs with different load profiles or machine conditions.

### Initial local API/geo baseline

Measured on 2026-12-16 against the running location service: Linux 7.0.0-44, Intel Core i7-1255U (10 cores / 12 threads), 14 GiB RAM, Java 21.0.6, Docker 29.10.1, k6 2.4.0; 5 VUs for 10 seconds, no warm-up. The API workload ran driver-location updates and nearby searches.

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

### E2E and concurrency smoke results

Measured on 2026-12-17 using the updated services against local Redis, MySQL, and Kafka. This is a one-run smoke measurement, not a load-test percentile; the integration test polls every 200 ms.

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

The timer sample is the server-side duration from ride creation to driver assignment; the smoke wall time also includes API calls and polling. Container CPU is a point-in-time `docker stats` sample and varies with background activity. The higher-concurrency section below records separate k6 runs.

### Higher-concurrency stress results

Measured on 2026-12-17 using k6 2.4.0, 30-second runs, and the same local environment listed above. Each E2E iteration requests a ride, polls until matching, then starts and completes it. Five seeded drivers are reused after completion. E2E throughput is completed iterations per second; geo throughput is total HTTP requests per second (one location update and one nearby search per iteration).

| Workload | VUs / drivers | Iterations / throughput | Measured p50 / p95 / p99 | HTTP p50 / p95 / p99 | Errors / checks |
|---|---:|---:|---:|---:|---:|
| E2E matching | 25 / 5 | 2,564 / 84.638695 rides/s | 218 / 427 / 437 ms | 6.63 / 12.70 / 18.17 ms | 0 / 13,548 HTTP requests; all checks passed |
| E2E matching | 50 / 5 | 2,690 / 87.765714 rides/s | 620 / 826 / 837.11 ms | 5.38 / 12.16 / 21.06 ms | 0 / 17,763 HTTP requests; all checks passed |
| E2E matching | 100 / 5 | 2,505 / 80.458806 rides/s | 1,230 / 1,860 / 2,070 ms | 4.79 / 12.81 / 24.93 ms | 0 / 24,401 HTTP requests; all checks passed |
| Location update + geo search | 50 / — | 51,215 / 3,412.970590 HTTP req/s | Geo: 9.49 / 36.68 / 45.26 ms | 9.73 / 36.85 / 45.75 ms | 0 / 102,430 HTTP requests; all checks passed |
| Location update + geo search | 100 / — | 49,818 / 3,317.044342 HTTP req/s | Geo: 30.72 / 66.46 / 85.83 ms | 31.80 / 67.62 / 86.43 ms | 0 / 99,636 HTTP requests; all checks passed |

Latency values are p50 / p95 / p99 in milliseconds. “Measured” is the k6 custom E2E ride-match trend or geo-search trend; “HTTP” is the aggregate HTTP request-duration trend. Under the tested profiles, E2E p99 was below 500 ms at 25 VUs and above it at 50 VUs. Geo-search p99 was below 50 ms at 50 VUs and above it at 100 VUs; aggregate throughput also declined slightly at 100 VUs. These are discrete local test points, not a fully searched saturation boundary or production-capacity claim.

Point-in-time resource samples during E2E load:

| Load | Kafka CPU / memory | MySQL CPU / memory | Redis CPU / memory | ZooKeeper CPU / memory | Ride JVM heap |
|---|---:|---:|---:|---:|---:|
| 50 VUs | 27.71% / 647.6 MiB | 82.99% / 305.4 MiB | 1.56% / 6.2 MiB | 0.12% / 100.4 MiB | 79 MiB |
| 100 VUs | 11.47% / 662 MiB | 118.43% / 307.4 MiB | 1.77% / 5.9 MiB | 0.11% / 100.7 MiB | 106 MiB |

CPU and memory are instantaneous `docker stats` samples during active load, not averages. Container CPU can exceed 100% when using multiple cores.

### Contention and uniqueness results

A direct simultaneous reservation race against MySQL-backed ride-service attempted to reserve one driver for two rides. It returned one HTTP `204` and one HTTP `409`, with exactly one reservation row. The subsequent reservation duplicate count was `0`.

The 50-VU / 5-driver and 100-VU / 5-driver k6 runs each reported zero HTTP errors and passed their ride request, accepted, start, and complete checks; the recent k6 rides were persisted as `COMPLETED`. The SQL check also found **one pre-existing duplicate active-ride driver group** in the database: three older `ACCEPTED` rides assigned to `driver:1`; two had no corresponding active reservation rows. Thus, reservation uniqueness is enforced and the new test traffic completed, but the entire existing rides table did not have a clean zero-duplicate active-ride count. Those old records were left unchanged. Check both reservation and ride counts with:

```bash
docker exec -i mysql-rideshare mysql -uroot -proot ride_db \
  < performance/verify-active-assignments.sql
```

### Matching-service restart under load

Ran a 45-second E2E test at 20 VUs with 10 drivers and restarted only matching-service during the run; Kafka, ride-service, and location-service remained running. The k6 run used `RUN_ID=restarttest20261217-0050` and extended matching polling to 120 attempts so in-flight rides could finish after recovery.

| Result | Measurement |
|---|---:|
| Ride requests / accepted / completed | 2,366 / 2,366 / 2,366 |
| HTTP request errors / failed checks | 0% / 0 of 9,464 |
| Request-to-accept p50 / p95 / p99 | 219 / 434 / 453 ms |
| Longest request-to-accept during restart | 24.3 s |
| Persisted test rides still `REQUESTED` or `MATCHING` | 0 |

The restart caused a temporary matching delay (24.3-second maximum), but all 2,366 tagged rides reached `COMPLETED` after the consumer recovered; no lost ride-matching events were observed in this run. This is a single local recovery test, not a guarantee under all failures. The run can be queried by its ID:

```bash
RUN_ID=restarttest20261217-0050
docker exec mysql-rideshare mysql -uroot -proot ride_db --batch \
  -e "SELECT status, COUNT(*) FROM rides WHERE rider_id LIKE 'k6-${RUN_ID}-rider-%' GROUP BY status;"
```
