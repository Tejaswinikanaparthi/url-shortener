# ADR 002: Base62 of Database Sequence IDs

## Status

Accepted

## Context

Every shortened URL needs a compact, URL-safe public code (`[0-9A-Za-z_-]{1,16}`), while custom aliases allow user-chosen strings. We must prevent collisions under concurrent requests without excessive retries or distributed coordination overhead.

## Decision

Auto-generated short codes are the Base62 encoding (`0-9a-zA-Z`) of `nextval('short_urls_id_seq')`. Custom aliases bypass Base62 encoding and use the user-supplied `short_code`. The `UNIQUE (short_code)` index in PostgreSQL remains the final enforcement boundary. If a sequence value encodes to a string already claimed by an earlier custom alias, `UrlService` skips it and allocates the next sequence value (up to 8 attempts).

## Comparison of Alternatives

| Approach | Latency / Throughput | Uniqueness Guarantee | Scalability | Complexity |
| --- | --- | --- | --- | --- |
| **Sequence + Base62 (Chosen)** | 1 fast `nextval` + 1 `INSERT` (rare skip only on custom-alias collision) | Guaranteed monotonic uniqueness from sequence + `UNIQUE` index | Single Postgres sequence handles >10k writes/s; multi-region requires Hi-Lo or Snowflake | Low (~45 lines of code) |
| **Random Codes + Retry** | Fast initially; requires retry loops on unique-constraint violations as table grows | Relies entirely on `UNIQUE (short_code)` + retry on `DataIntegrityViolationException` | Stateless across app nodes; no central sequence | Medium (retry loops, birthday-bound code sizing) |
| **Hash-Based (MD5 / SHA-256 Prefix)** | Zero sequence round-trip | Truncating a hash to 7–8 chars guarantees collisions across distinct URLs; fails when two users need distinct codes for the same URL | Stateless, but disambiguation requires salting/counters | Medium-High (salt + retry loop on collision) |
| **Snowflake IDs + Base62** | Zero DB round-trip (generated in JVM memory) | 64-bit `(timestamp + worker/datacenter ID + sequence)` unique per node | Scales horizontally across regions; produces longer codes (~11 chars in Base62) | High (worker ID coordination, clock-skew handling) |

## Birthday-Bound Collision Math (7 Random Base62 Characters)

With a 62-character alphabet and length $L = 7$, the keyspace is:

$$N = 62^7 = 3,521,614,606,208 \approx 3.52 \times 10^{12}$$

By the birthday approximation, after $k$ randomly generated URLs, the expected number of collisions is $\approx \frac{k^2}{2N}$ and the probability that **at least one** collision has occurred is $p(k) \approx 1 - \exp\!\left(-\frac{k^2}{2N}\right)$ (50% threshold $\sqrt{2N \ln 2} \approx 2.21 \times 10^6$ URLs):

| Stored URLs ($k$) | Expected Cumulative Collisions ($\approx \frac{k^2}{2N}$) | Probability $\ge 1$ Collision Occurred | Per-Insert Collision Rate ($\frac{k}{N}$) |
| --- | --- | --- | --- |
| **1M** ($10^6$) | $\approx 0.142$ | ~13.2% | $2.84 \times 10^{-7}$ |
| **10M** ($10^7$) | $\approx 14.2$ | ~99.9999% | $2.84 \times 10^{-6}$ |
| **100M** ($10^8$) | $\approx 1,420$ | ~100% | $2.84 \times 10^{-5}$ |

While a single-insert retry rate of $0.0028\%$ at 100M is manageable, sequence + Base62 avoids random-retry loops altogether, keeps codes shorter early on (`1`–`4` chars), and prevents arbitrary keyspace fragmentation.

## Hiding Sequential Order (Feistel Permutation)

Because sequence + Base62 emits predictable codes (`10`, `11`, `12`), competitors can infer link volume. If unguessable codes are needed later without changing the schema or losing uniqueness, apply a reversible **64-bit (or 42-bit) Feistel cipher / permutation** to `id` before Base62 encoding: a bijection guarantees zero collisions while making consecutive IDs appear random.

## Consequences

- Codes are sequential and enumerable in v1 (acceptable for a public portfolio shortener).
- Custom aliases must be checked against Base62 outputs; skipping colliding sequence values keeps auto-generation safe without reserving alias namespaces.
