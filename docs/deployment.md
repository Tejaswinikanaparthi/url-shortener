# Deployment Guide

This guide covers running the full stack locally with Docker Compose and deploying the application to a single cloud VM behind an HTTPS reverse proxy.

## 1. Local Development & Full Stack (Compose)

### Infrastructure only (for `mvn test` and `mvn spring-boot:run`)

Run only PostgreSQL and Redis so the host JVM can connect to `localhost:5432` and `localhost:6379`:

```powershell
docker compose up -d postgres redis
mvn test
mvn spring-boot:run
```

### Full containerized stack

```powershell
Copy-Item .env.example .env
docker compose up --build -d
Invoke-RestMethod http://localhost:8080/actuator/health
```

Expect `status: UP` with `db` and `redis` components.

To tear down containers (keep database volume):

```powershell
docker compose down
```

To reset the database volume cleanly:

```powershell
docker compose down -v
```

---

## 2. Single-VM Cloud Deployment (Required Path)

**Target:** One Ubuntu 24.04 VM (for example AWS EC2 `t3.small` or `t3.medium`) with a domain (`sho.example.com`) pointing to its public IP, running Docker Compose behind **Caddy** for automatic Let's Encrypt HTTPS.

### Step 1: Provision VM and firewall (Run)

Open inbound TCP ports:
- `22` (SSH, restricted to your IP)
- `80` (HTTP, needed for ACME challenge and HTTP -> HTTPS redirect)
- `443` (HTTPS)

Do **not** expose `5432`, `6379`, or `8080` publicly in the security group.

### Step 2: Install Docker & Caddy on the VM (Run)

```bash
sudo apt-get update
sudo apt-get install -y docker.io docker-compose-plugin caddy
sudo usermod -aG docker "$USER"
```

Log out and back in so the `docker` group takes effect.

### Step 3: Clone repository and configure `.env` (Run)

```bash
git clone <your-repo-url> /opt/url-shortener
cd /opt/url-shortener
cp .env.example .env
```

Edit `.env` with strong generated credentials and production settings:

```dotenv
DB_PASSWORD=<generate-32-char-random-password>
APP_BASE_URL=https://sho.example.com
TRUST_FORWARDED_HEADERS=true
FORWARD_HEADERS_STRATEGY=framework
HEALTH_SHOW_DETAILS=when_authorized
```

Why these settings matter behind a reverse proxy:
- `APP_BASE_URL=https://sho.example.com`: `shortUrl` returned by `POST /api/urls/shorten` uses your public HTTPS domain instead of `localhost:8080`, and `TargetUrlValidator` rejects links pointing back to `sho.example.com` (loop protection).
- `FORWARD_HEADERS_STRATEGY=framework`: Spring Boot honors `X-Forwarded-Proto` and `X-Forwarded-Host` from the trusted proxy.
- `TRUST_FORWARDED_HEADERS=true`: `RateLimitInterceptor` reads the client IP from `X-Forwarded-For` instead of rate-limiting the proxy's loopback IP (`127.0.0.1`) for every user. Only enable this when Caddy/Nginx strips untrusted client `X-Forwarded-For` headers (or overwrites it with the remote socket address).

### Step 4: Bind Docker Compose app port to loopback only (Run)

On the VM, create `docker-compose.override.yml` (gitignored or local to server) so `8080` is reachable only from Caddy on the host, not the internet:

```yaml
services:
  app:
    ports: !override
      - "127.0.0.1:8080:8080"
```

Start the stack:

```bash
docker compose up --build -d
curl -fsS http://127.0.0.1:8080/actuator/health
```

### Step 5: Configure Caddy for HTTPS (Run)

Replace `/etc/caddy/Caddyfile`:

```caddyfile
sho.example.com {
    reverse_proxy 127.0.0.1:8080 {
        header_up X-Forwarded-For {remote_host}
        header_up X-Forwarded-Proto {scheme}
    }
}
```

Note that `header_up X-Forwarded-For {remote_host}` overwrites any spoofed header sent by the client. Reload Caddy:

```bash
sudo systemctl reload caddy
curl -I https://sho.example.com/actuator/health
```

---

## 3. Running Flyway Safely in Production

1. **Never use `hibernate.ddl-auto=update`**. It stays `none`; Flyway owns every DDL change.
2. **Back up before deploying** (`pg_dump` or managed snapshot) whenever a release adds a new `V*__*.sql` migration.
3. **Prefer backward-compatible (expand-and-contract) migrations** when running multiple instances: add nullable columns or `CREATE INDEX CONCURRENTLY` (outside Flyway transaction if table is large) before deploying code that relies on them.
4. **Prevent concurrent migration races**: Flyway takes a PostgreSQL advisory/table lock on `flyway_schema_history`. For multi-instance rolling deploys, either run `mvn flyway:migrate` / a one-off migration task before starting new instances, or let the first instance acquire Flyway's lock while readiness probes (`/actuator/health/readiness`) gate traffic until startup finishes.

---

## 4. Optional Managed Infrastructure (Do Not Run Unless Moving Off Single VM)

*(Optional — not required for the single-VM deployment above.)*

When scaling beyond a single VM:
1. Replace the `postgres` container with **AWS RDS for PostgreSQL 16** (Multi-AZ). Remove `postgres` from `depends_on` or run with a production compose file without `postgres`/`redis`. Set `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USER`, `DB_PASSWORD`, and append `?sslmode=require` to the JDBC URL in an `application-prod.yml` profile.
2. Replace the `redis` container with **AWS ElastiCache for Redis 7** (replication group + TLS). Set `REDIS_HOST`, `REDIS_PORT`, and `spring.data.redis.ssl.enabled=true`.
3. Size `DB_POOL_SIZE` so `(app_instances * DB_POOL_SIZE) + admin_overhead < RDS max_connections`.
