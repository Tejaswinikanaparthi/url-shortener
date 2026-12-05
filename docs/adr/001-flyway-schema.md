# ADR 001: Flyway owns the schema

## Status

Accepted

## Context

We need tables, unique constraints, and a partial unique index. Hibernate `ddl-auto=update` cannot express `UNIQUE (original_url) WHERE deleted_at IS NULL` reliably, and it mutates production schema without review.

## Decision

Versioned SQL in `db/migration` applied by Flyway on startup. `spring.jpa.hibernate.ddl-auto=none`.

## Consequences

Schema changes are code-reviewed SQL files. Local development, integration tests (against Compose PostgreSQL on `localhost:5432`, because Testcontainers' Java Docker client is incompatible with Docker Desktop's named-pipe setup on Windows), CI (GitHub Actions Postgres service container), and production all run the exact same migrations. We cannot "just add a field on the entity" without a new `V2__...sql`.
