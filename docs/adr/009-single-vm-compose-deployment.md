# ADR 009: Single-VM Docker Compose + Caddy Deployment

## Status

Accepted

## Context

We need a concrete, reproducible, low-cost production deployment path for a portfolio-scale modular monolith that mirrors local development without introducing unnecessary orchestration complexity.

## Decision

Deploy the multi-stage Docker image (`Dockerfile`) together with PostgreSQL 16 and Redis 7 via `docker-compose.yml` on a **single Linux VM (e.g., AWS EC2)** behind **Caddy** as an HTTPS reverse proxy with automatic Let's Encrypt certificates.

## Why Not Kubernetes / ECS / Microservices

- **Right-sized operations:** A single Spring Boot modular monolith + Postgres + Redis fits comfortably on one `t3.small`/`t3.medium` VM with predictable monthly cost (~$15–$30/mo) and zero control-plane overhead.
- **Same artifact everywhere:** The same `Dockerfile` and `docker-compose.yml` run locally and on the VM, with environment variables controlling `APP_BASE_URL`, `TRUST_FORWARDED_HEADERS`, and `FORWARD_HEADERS_STRATEGY`.
- **Clean upgrade path:** Because the app is stateless (except 5s buffered click deltas), moving to managed RDS PostgreSQL, ElastiCache Redis, and multiple app containers behind an ALB/ECS requires only updating environment variables and `docker-compose` / task definitions (documented in `docs/deployment.md`).

## Consequences

- Single-VM deployment has a single host as a failure domain and brief downtime during image recreations (`docker compose up -d`).
- Automated tests, Flyway migrations, and health probes (`/actuator/health/readiness`) are already in place when ready to promote to multi-instance managed hosting.
