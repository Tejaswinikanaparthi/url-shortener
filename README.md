# URL Shortener

[![CI](https://github.com/Tejaswinikanaparthi/url-shortener/actions/workflows/ci.yml/badge.svg)](https://github.com/Tejaswinikanaparthi/url-shortener/actions/workflows/ci.yml)
![Java 21](https://img.shields.io/badge/Java-21-orange)
![Spring Boot 3.4](https://img.shields.io/badge/Spring%20Boot-3.4-6DB33F)
![PostgreSQL 16](https://img.shields.io/badge/PostgreSQL-16-336791)
![Redis 7](https://img.shields.io/badge/Redis-7-DC382D)



A URL shortener built as a **Java 21 / Spring Boot 3.4 modular monolith**. **PostgreSQL 16** is the source of truth; **Redis 7** provides cache-aside redirects and distributed rate limiting.



The goals are a fast redirect path, short-code uniqueness enforced by the database under concurrency, abuse-resistant target URL validation, and measurable performance.



**API Documentation:** [Swagger UI](http://localhost:8080/swagger-ui/index.html) | **Design Decisions:** [Architecture Decision Records](docs/adr/)

---

## Results

| Metric | Result |
|---|---|
| Automated tests | 88 passed, 0 failures, 0 errors, 0 skipped |
| Build verification | `mvn -B clean verify` - BUILD SUCCESS |
| Database | PostgreSQL 16 integration |
| Cache and rate limiting | Redis 7 integration |
| Concurrency | Short-code uniqueness enforced by a database `UNIQUE` constraint |
| Redis failure handling | Redirects fall back to PostgreSQL |

Performance benchmarking with k6 is available in the `perf/` directory. Performance figures will be added after running and measuring the workloads on a documented environment.

**Note:** The test results above are from local verification. GitHub Actions CI status is tracked separately.
---
## Key Features

- **Base62 short codes and custom aliases:** Database sequence-generated `BIGINT` IDs are converted into Base62 short codes. Custom aliases are also supported, with database uniqueness constraints preventing collisions.
- **Efficient persistence:** `ShortUrl` implements Spring Data JPA's `Persistable<Long>` to avoid an unnecessary existence-check query before inserting new records.
- **Duplicate URL handling:** An active URL mapping is reused instead of creating another record. A partial unique index ensures that only one active mapping exists for an original URL.
- **Redis cache-aside redirects:** Redirect requests check Redis first and fall back to PostgreSQL on cache misses or Redis failures. Cache entries use expiration-aware TTLs.
- **Cache invalidation protection:** Redis eviction happens after database commit. An atomic Lua tombstone protects against stale cache refills during deletion.
- **Batched click analytics:** `LongAdder` counters aggregate clicks in memory and are periodically flushed to PostgreSQL, keeping database writes outside the redirect request path.
- **Target URL validation:** Rejects unsupported schemes, embedded credentials, special-use IP addresses, obfuscated numeric hosts, blocklisted domains, and links pointing to the shortener's own domain. DNS resolution is not performed.
- **Token-protected soft deletion:** One-time 32-byte deletion tokens are stored as SHA-256 hashes and verified using constant-time comparison. A scheduled purge job uses a PostgreSQL advisory lock.
- **Distributed rate limiting:** Redis Lua scripts implement fixed-window rate limits per client IP: 30 requests/minute for URL creation and 300 requests/minute for redirects.
- **Application metrics:** Micrometer exposes cache hits, cache misses, dropped clicks, and redirect latency through Actuator metrics.

### Behavior and Design Considerations

- **Duplicate submissions:** An already-active URL returns the existing short code with `200 OK`. The deletion token is returned only when the mapping is initially created with `201 Created`.
- **Shared mappings:** Users submitting the same active URL share its mapping and click counter. Only the original creator receives the deletion token.
- **Public metadata endpoints:** `/api/urls/{code}` and `/api/urls/{code}/stats` do not require authentication. Anyone who knows a short code can access its metadata and click statistics.
- **Click consistency:** Click counts are aggregated in memory and flushed every 5 seconds. A hard application crash can lose unflushed clicks. Recent click timestamps are sampled rather than storing every click event.

## Architecture

The application follows a modular monolith architecture. Spring Boot handles the business logic, PostgreSQL stores persistent URL data, and Redis supports caching and distributed rate limiting.

```mermaid
flowchart TD
    C[Client] --> P[Caddy Reverse Proxy]
    P --> A[Spring Boot Application]

    A -->|Cache lookup and rate limiting| R[(Redis 7)]
    A -->|Persistent URL data and analytics| D[(PostgreSQL 16)]

    R -->|Cache hit| A
    D -->|Cache miss fallback| A

    A -->|HTTP redirect response| P
    P --> C
```

### Main Components

| Component | Responsibility |
|---|---|
| Caddy | Reverse proxy and HTTPS termination in deployment |
| Spring Boot | REST APIs, URL validation, business logic and redirects |
| Redis | Redirect caching, cache invalidation and distributed rate limiting |
| PostgreSQL | URL persistence, click analytics and database constraints |
| Flyway | Database schema versioning and migrations |

The architecture keeps PostgreSQL as the source of truth while Redis improves redirect performance.

**Related documentation:** [Architecture](docs/architecture.md) · [Diagrams](docs/diagrams.md) · [Database](docs/database.md) · [Scalability](docs/scalability.md)



## Quick Start

### Prerequisites

- Docker Desktop with Docker Compose
- Java 21 (required for running locally)
- Maven (required for running locally and tests)

### Option 1: Run the complete application using Docker Compose

**Step 1: Clone the repository**

```bash
git clone https://github.com/Tejaswinikanaparthi/url-shortener.git
cd url-shortener
```

**Step 2: Create the environment file**

Linux/macOS:

```bash
cp .env.example .env
```

Windows PowerShell:

```powershell
Copy-Item .env.example .env
```

**Step 3: Start the application**

```bash
docker compose up --build -d
```

**Step 4: Check application health**

```bash
curl http://localhost:8080/actuator/health
```

Windows PowerShell:

```powershell
Invoke-RestMethod http://localhost:8080/actuator/health
```

**Step 5: Open Swagger UI**

[http://localhost:8080/swagger-ui/index.html](http://localhost:8080/swagger-ui/index.html)

### Option 2: Run Spring Boot locally

Use this option when you want to run the application directly from your IDE or terminal while PostgreSQL and Redis run in Docker.

```bash
docker compose up -d postgres redis
mvn spring-boot:run
```

### Try the API

**1. Create a short URL**

```bash
curl -X POST http://localhost:8080/api/urls/shorten \
  -H "Content-Type: application/json" \
  -d '{"url":"https://example.com/docs"}'
```

**2. Follow the short URL**

Replace `<code>` with the short code returned by the API.

```bash
curl -i http://localhost:8080/<code>
```

Expected response: `302 Found`.

**3. Check click statistics**

```bash
curl http://localhost:8080/api/urls/<code>/stats
```

**4. Delete a short URL**

Use the one-time `deleteToken` returned when the URL was originally created.

```bash
curl -X DELETE http://localhost:8080/api/urls/<code> \
  -H "X-Delete-Token: <deleteToken>"
```

Expected response: `204 No Content`.

**Security note:** Keep deletion tokens private. Never commit real tokens or credentials to GitHub.

### Configuration

| Variable | Default | Description |
|---|---|---|
| `CLICK_FLUSH_INTERVAL` | 5s | Interval for persisting buffered click counts |
| `CLICK_SAMPLES_PER_FLUSH` | 10 | Maximum sampled click records per link per flush |

For other configuration options, refer to [`.env.example`](.env.example).

## API Documentation

The application exposes REST APIs for URL creation, redirection, metadata retrieval, click statistics, and deletion.

| Method | Endpoint | Description | Success Response |
|---|---|---|---|
| POST | `/api/urls/shorten` | Create a short URL or reuse an existing mapping | `201 Created` / `200 OK` |
| GET | `/{code}` | Redirect to the original URL | `302 Found` |
| GET | `/api/urls/{code}` | Retrieve URL metadata | `200 OK` |
| GET | `/api/urls/{code}/stats` | Retrieve click statistics | `200 OK` |
| DELETE | `/api/urls/{code}` | Soft-delete a short URL using a deletion token | `204 No Content` |

**Interactive API documentation:** [Open Swagger UI](http://localhost:8080/swagger-ui/index.html)

For detailed request and response formats, see [API Documentation](docs/api.md).

---

## Application Screenshots

### 1. Swagger API Documentation

Explore the available endpoints and test API requests using Swagger UI.

![Swagger UI](https://raw.githubusercontent.com/Tejaswinikanaparthi/url-shortener/main/screenshots/swagger-ui.png)

### 2. URL Creation — 201 Created

Example of successfully creating a shortened URL.

![URL Creation](https://raw.githubusercontent.com/Tejaswinikanaparthi/url-shortener/main/screenshots/url-creation.png)

### 3. URL Redirection

Example of redirecting a short URL to its original destination.

![URL Redirect](https://raw.githubusercontent.com/Tejaswinikanaparthi/url-shortener/main/screenshots/url-redirect.png)

## Testing

The project includes unit tests and integration tests covering core functionality, database interactions, caching, validation, and error handling.

### Test Coverage

| Area | What is tested |
|---|---|
| URL creation | Successful creation, duplicate URL handling and custom aliases |
| URL validation | Invalid schemes, malformed URLs and blocked destinations |
| Redirection | Valid short codes, missing codes and redirect behavior |
| Database | Persistence, uniqueness constraints and soft deletion |
| Redis caching | Cache hits, cache misses, fallback behavior and invalidation |
| Rate limiting | Request limits for URL creation and redirection |
| Click analytics | Click aggregation and persistence |
| Deletion security | Valid, invalid and missing deletion tokens |

### Run the Tests

Run the complete Maven verification lifecycle:

```bash
mvn -B clean verify
```

### Latest Local Verification

```text
Tests run: 88
Failures: 0
Errors: 0
Skipped: 0

BUILD SUCCESS
```

These results represent a successful local verification run. GitHub Actions CI results are tracked separately.



## Performance Testing

The project includes [k6](https://grafana.com/docs/k6/latest/) scripts to evaluate API behavior under different workloads.

### Available Performance Tests

| Script | Purpose |
|---|---|
| `mixed-workload.js` | Tests a combination of application workloads |
| `redirect-cold.js` | Tests redirects without relying on a warmed cache |
| `redirect-warm.js` | Tests redirects with a warmed cache |
| `shorten-load.js` | Tests URL creation under load |

### Prerequisites

- Install [k6](https://grafana.com/docs/k6/latest/set-up/install-k6/).
- Start the application and ensure it is accessible at `http://localhost:8080`.

### Run Performance Tests

Run individual workloads from the project root:

```bash
k6 run perf/mixed-workload.js
```

```bash
k6 run perf/redirect-cold.js
```

```bash
k6 run perf/redirect-warm.js
```

```bash
k6 run perf/shorten-load.js
```

### Metrics to Evaluate

- Request throughput (requests per second)
- Response time (average, median, p95 and p99)
- Failed request rate
- HTTP status code distribution
- Application behavior under concurrent requests

**Benchmarking note:** Performance figures will be added after executing the workloads and recording the test environment, workload configuration and actual measurements.

## Deployment

The application is containerized using Docker Compose, making it possible to run the Spring Boot application, PostgreSQL and Redis together.

### Local Containerized Deployment

Start all services:

```bash
docker compose up --build -d
```

Check running containers:

```bash
docker compose ps
```

View application logs:

```bash
docker compose logs -f app
```

Check application health:

```bash
curl http://localhost:8080/actuator/health
```

Stop the application:

```bash
docker compose down
```

### Production Deployment Considerations

For a production environment:

- Use HTTPS through a reverse proxy such as Caddy.
- Store credentials and secrets in environment variables or a secret manager.
- Configure persistent storage for PostgreSQL.
- Configure Redis persistence and availability according to deployment requirements.
- Restrict database and Redis access to internal services.
- Configure health checks, monitoring and application logging.

The repository includes Docker Compose configuration for local deployment. A publicly accessible production deployment is not currently claimed.

## Design Decisions

The project uses several design choices to balance performance, reliability, security and data consistency.

| Design Decision | Reason |
|---|---|
| PostgreSQL as the source of truth | Ensures persistent storage and database-enforced uniqueness |
| Redis cache-aside strategy | Reduces database reads during frequently accessed redirects |
| Redis Lua scripts | Keeps rate-limiting and cache-invalidation operations atomic |
| Database-generated IDs with Base62 encoding | Produces compact short codes without requiring random-code collision retries |
| Partial unique index | Prevents multiple active mappings for the same original URL |
| Batched click analytics | Reduces database writes on the redirect request path |
| Token-protected soft deletion | Allows deletion without exposing a permanent public delete endpoint |
| PostgreSQL advisory lock | Prevents multiple application instances from running the purge job simultaneously |

### Architecture Decision Records

Detailed architectural decisions are documented in the [`docs/adr/`](docs/adr/) directory.

These records explain the context, alternatives considered and rationale behind important implementation choices.

```text
url-shortener/
|-- .github/
|   `-- workflows/              # GitHub Actions CI
|-- docs/
|   |-- adr/                    # Architecture Decision Records
|   |-- postman/                # Postman API collection
|   |-- api.md
|   |-- architecture.md
|   |-- database.md
|   |-- deployment.md
|   |-- diagrams.md
|   |-- interview-notes.md
|   |-- performance.md
|   `-- scalability.md
|-- perf/                       # k6 performance test scripts
|-- screenshots/                # Application screenshots
|-- src/
|   |-- main/
|   |   |-- java/com/urlshortener/
|   |   |   |-- analytics/
|   |   |   |-- api/
|   |   |   |-- cache/
|   |   |   |-- config/
|   |   |   |-- domain/
|   |   |   |-- persistence/
|   |   |   |-- security/
|   |   |   |-- service/
|   |   |   `-- UrlShortenerApplication.java
|   |   `-- resources/
|   |       |-- db/migration/
|   |       |-- application.yml
|   |       |-- application-docker.yml
|   |       `-- application-skeleton.yml
|   `-- test/
|       |-- java/
|       `-- resources/
|-- .env.example
|-- docker-compose.yml
|-- Dockerfile
|-- pom.xml
`-- README.md
```

## Project Status

**Status:** Core implementation completed

The core URL shortener functionality is implemented, including:

- URL creation with custom aliases
- Base62 short-code generation
- PostgreSQL persistence
- Redis caching and distributed rate limiting
- Click analytics
- Token-protected soft deletion
- URL expiration and scheduled cleanup
- API documentation with Swagger UI
- Docker Compose setup
- Unit and integration tests
- GitHub Actions CI workflow
- k6 performance-testing scripts

Performance benchmarking and production deployment remain areas for further validation.

## Known Limitations

The project is designed as a backend engineering demonstration. Some implementation trade-offs and limitations remain:

- **In-memory click aggregation:** Click counts are buffered using `LongAdder` and flushed periodically. A hard application crash can result in losing unflushed click data (up to approximately one flush interval).
- **Sampled click history:** Recent click timestamps are sampled rather than storing every individual click event.
- **Static URL blocklist:** URL validation uses structural checks and a static blocklist. It does not perform DNS resolution, so it cannot detect every possible DNS-based or infrastructure-level SSRF scenario.
- **Sequential short codes:** Database-generated IDs encoded using Base62 produce predictable and enumerable short codes.
- **Fixed-window rate limiting:** Requests near fixed-window boundaries can produce short bursts that would not occur with a sliding-window algorithm.
- **Redis dependency:** Redirect caching and distributed rate limiting benefit from Redis availability. Redirects can fall back to PostgreSQL when Redis is unavailable, but Redis-dependent rate limiting has separate availability considerations.

These limitations are documented to make the current implementation and its trade-offs explicit. They also provide opportunities for future improvements.

## License

This project is currently maintained as a personal portfolio project.

No open-source license has been selected yet. All rights are reserved unless a license is added to the repository.