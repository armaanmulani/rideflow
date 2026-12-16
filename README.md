# Uber Application

A Spring Boot ride-sharing backend split into three services:

| Service | Port | Responsibility |
|---|---:|---|
| `location-service` | 8082 | Stores driver positions in Redis and searches nearby drivers |
| `ride-service` | 8083 | Persists ride requests and manages ride lifecycle |
| `matching-service` | 8084 | Matches ride requests with nearby drivers using Kafka |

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
