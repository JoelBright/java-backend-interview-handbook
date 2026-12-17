# F05 — Caching and NoSQL choices

## 1. Metadata and learning objectives

**Volume F · Databases and persistence · P1 · Java 25 LTS handbook**

- **Background** · F01–F04 on relational integrity, indexing, isolation and partitioning. E06 on durable invalidation events and E08 on admission limits.
- **Lab** · [Redis cache](../../examples/F05-caching-and-nosql-choices/cache.py) and [Elasticsearch search](../../examples/F05-caching-and-nosql-choices/search.py) using local disposable images. Python drives the real services. Document and wide-column modeling are conceptual comparisons.
- **Goals** · Reproduce stale cache refill, explain lease ownership, distinguish TTL from eviction, select a storage model from access patterns and separate document retrieval from search visibility.

[Mechanics](#4-internal-mechanics) · [Run the labs](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A customer searches for a blue shoe. The search screen shows one price, the product page another and checkout a third. All three requests succeed. The defect is a missing agreement about which representation owns the price and when older data is allowed.

A possible design uses a transactional catalog as authority, Redis to accelerate repeated display reads and Elasticsearch to find candidate products. A purchase must still validate current commercial rules and availability. If the client saw an earlier price, define whether a quote is honored, rejected or refreshed with consent.

The interview question is rarely settled by naming a technology. State the authoritative record, acceptable staleness by operation, expected query shape, behavior on failure and reconstruction path. An extra copy creates another state transition that can be delayed, duplicated or lost.

## 3. Fundamentals

### Choose the model from a query

| Model | Natural query | Example design | Main question |
|---|---|---|---|
| Relational | Join and enforce relationships across facts | Order header, lines, payments and constraints | Which changes must commit together? |
| Key-value | Fetch or update by a known key | Product display snapshot by tenant, SKU and locale | What is the value's lifetime and invalidation rule? |
| Document | Read a bounded aggregate together | Product variant with localized descriptions and specifications | Which embedded arrays can grow without bound? |
| Wide-column | Read an ordered range within a known partition | Device events by tenant, device and day bucket | Can any partition become oversized or hot? |
| Search index | Retrieve and score documents by analyzed terms and filters | Ranked product catalog with tenant and category filters | How will changes and deletes reach the index? |

Products overlap in capabilities. A relational database can support JSON and text search. A document database can offer transactions. A key-value system can have persistence. Select the smallest arrangement meeting the correctness and operational requirements. Compare indexing, failure recovery, deployment complexity and team experience before adding another datastore.

### Cache policies

- **Cache-aside.** The application checks the cache, loads from the authority on a miss and fills the cache. The writer typically commits the authoritative change and then invalidates or updates the cached value.
- **Read-through.** A cache abstraction owns the loader. Centralized behavior is useful when many callers should share one policy.
- **Write-through.** A coordinator updates the backing store as part of a write path. Document exactly when success is acknowledged and which partial failures are possible.
- **Write-behind.** A buffer acknowledges before persistence completes. Durability, ordering, replay and backlog are part of the correctness design.
- **Refresh ahead or stale while revalidating.** Refresh before hard expiry or serve a specifically permitted stale value while one worker refreshes it. Define a hard stop beyond which stale data is unacceptable.

A cache key represents the complete input to the cached decision. A product price may vary by tenant, market, currency, language, price tier and catalog version. Include relevant dimensions or cache only a neutral intermediate value. Authorization still needs an independent check. A key that omits tenant identity can expose another tenant's data.

### Redis building blocks

| Primitive | Example | Limit |
|---|---|---|
| String GET and SET | Encoded product snapshot | Whole-value replacement can overwrite a newer snapshot |
| Hash | Named fields of a small logical object | Operations across fields still need coherent versioning |
| Set | Unique active member IDs | Unbounded membership consumes memory |
| Sorted set | Score-based leaderboard | Define tie handling and retention |
| List or stream | Ordered work or event history | Acknowledgements, pending entries and replay require policy |
| EXPIRE, TTL and PTTL | Limit key lifetime and inspect remaining time | A read can miss before expiry due to eviction or invalidation |

`SET key value EX 60` sets value and expiry in one command. Setting the value and expiry separately leaves a failure window. Ordinary replacement can clear a previous TTL unless expiry preservation is requested. Redis TTL reports seconds, PTTL milliseconds. On this baseline −1 means a key exists without expiry and −2 means the key is absent.

Expiration and eviction have different causes. A configured lifetime determines when a value is logically expired. Memory pressure can evict an unexpired entry according to the configured policy. Under a no-eviction policy, memory-growing writes can fail. Size memory for value bytes, metadata, allocator overhead, persistence activity and replication buffers where relevant.

## 4. Internal mechanics

### The stale refill race

```mermaid
sequenceDiagram
    participant R as Reader
    participant C as Cache
    participant S as Source of truth
    participant W as Writer
    R->>C: GET product
    C-->>R: miss
    R->>S: read green
    S-->>R: green
    W->>S: commit red
    W->>C: invalidate
    R->>C: delayed SET green with TTL
    C-->>R: later reads can see green
```

The writer committed before invalidating, yet a delayed reader restored old data afterwards. TTL limits the lifetime from the stale fill. It does not guarantee freshness measured from source commit, particularly when repeated stale loads or lagging replicas can refill the cache.

For a bounded-staleness display, a short lifetime plus reliable invalidation and measurement may suffice. For stronger behavior, attach monotonically ordered source versions. One design maintains a version floor that an invalidation advances. A fill atomically rejects a value below the current floor. Deleting the only stored version when invalidating loses this protection. Account for eviction of the floor, event lag and ordering. If a strong read is mandatory, consult the authoritative store under the correct consistency model.

### Stampedes and hot keys

When a hot key expires, many concurrent callers can all miss and load the same record. A synchronized expiry across many unrelated keys creates another surge. These require different mitigations.

1. Coalesce concurrent loads for one key within a process. All waiters share a result or error. Remove the in-flight reference on completion and bound waits.
2. Add expiry jitter for independent keys. Keep the maximum within the business freshness budget.
3. Bound total database fallback traffic. A failing cache can otherwise convert the entire request rate into database load.
4. For cross-process coordination, a short lease can reduce duplicate refresh work. Recheck the key after winning the lease. Losers can wait briefly, serve an allowed stale copy or reject.
5. Recognize that a lease can expire while the old worker is still alive. Conditional release protects ownership. A separate version or fencing rule must protect the destination from a delayed write.

The lab uses SET with NX and PX to acquire a single Redis key only when absent and to expire it. A small Lua script compares the token and removes the lease atomically. A stale owner cannot delete a successor's lease just because it knows the key. In a real system generate a new unpredictable token per acquisition. The fixed worker identifiers are deterministic test data. This exercise is not a fault-tolerant distributed lock implementation.

### Document and wide-column designs

**Document example, conceptual.** A product document includes a stable product ID, tenant, current description, a bounded list of variant IDs and a schema version. Embedding permits one aggregate read and local updates. Store an unbounded review history separately with an index that supports its own pagination. Duplication across documents needs an update strategy. A flexible schema still requires compatibility rules for old records, validation, defaults and migration.

**Wide-column example, conceptual.** A Cassandra-style table can use `((tenant, device, day_bucket), event_time, event_id)` as its primary-key structure. The parenthesized group determines placement. Clustering columns order rows inside that partition and disambiguate ties. A recent device history query supplies the partition key plus a time range. Queries across days require multiple partitions. A high-frequency device may need smaller or additional buckets. More buckets spread work but increase read fan-out. Model retention, tombstones and repair behavior before selecting expiry policies.

A new access pattern such as “all devices with a given alarm code” may justify a separate query-oriented table. Coordinate updates and recovery for those copies. Do not assume relational joins or a global ordered scan are cheap on a partition-key-oriented system.

### Elasticsearch fundamentals

An index contains documents distributed over primary shards with optional replicas. A mapping defines how fields are indexed. A text analyzer can tokenize and normalize input into terms. An inverted index maps terms to matching documents. A keyword field is suitable for exact identifiers, filters and aggregations. A text field supports analyzed search. A product name may need both representations.

The lab uses a bool query. A term filter restricts the tenant using an exact keyword. A match query analyzes the search text and contributes to scoring. A filter clause does not by itself grant authorization. The application must derive the allowed tenant scope from trusted context.

Indexing writes do not necessarily become searchable immediately. A refresh opens a searchable view of changes. A real-time document GET by ID can succeed before a search includes that document. Refresh and durable storage are separate topics. For a write followed by a search, choose an explicit visibility policy. Forcing a refresh after every document can create many small segments and excess merge work.

## 5. Implementation

### Minimal cache-aside algorithm

Illustrative pseudocode for display data. Use a distinct missing sentinel if an empty value is legitimate.

```text
value = cache.get(scopedKey)
if value exists, return decoded value
snapshot = authority.read(scopedKey)
if snapshot is absent, return absent under the chosen negative-cache policy
cache.set(scopedKey, snapshot, boundedLifetime)
return snapshot
```

Negative caching can absorb repeated lookups for absent products. Keep such entries short-lived and invalidate them on creation. Never convert a backend timeout into a long-lived “product missing” answer. Separate an authorization denial from a missing public product.

### Run the isolated labs

Use Python 3.10 or later and a local Docker engine with both images already cached. Run the scripts sequentially from the handbook root.

```shell
python examples/F05-caching-and-nosql-choices/cache.py
python examples/F05-caching-and-nosql-choices/search.py
```

Both scripts use disposable containers with networking disabled, commands executed inside the container and no host port mappings. They never connect to an existing data service. The search fixture sets a local hostname for Java's resolver, generates a temporary password and uses loopback HTTP inside the isolated container. Production transport needs appropriate TLS, managed credentials and restricted service identities. The single-node configuration and disabled automatic refresh are test choices.

The Redis script treats the Python dictionary as the authority and uses nonempty strings. Its CLI adapter distinguishes cache hits by nonempty output, so it is unsuitable for arbitrary binary or empty values. The Python call sequence simulates a particular interleaving deterministically. The Redis operations themselves execute in the actual server.

### Redis program

#### [cache.py](../../examples/F05-caching-and-nosql-choices/cache.py)

```python
"""Exercise cache-aside and an invalidation race using a disposable Redis."""
import subprocess
import time
from contextlib import contextmanager


def docker(*args):
    return subprocess.check_output(["docker", *args], text=True, timeout=20).strip()


@contextmanager
def redis():
    container = docker("run", "--rm", "--pull=never", "-d", "--network=none",
                       "redis:7", "redis-server", "--bind", "127.0.0.1",
                       "--save", "", "--appendonly", "no")
    try:
        def command(*args):
            return docker("exec", container, "redis-cli", "--raw", "-e", *args)
        for _ in range(30):
            try:
                if command("PING") == "PONG":
                    break
            except subprocess.CalledProcessError:
                pass
            time.sleep(0.1)
        else:
            raise TimeoutError("Redis did not become ready")
        yield command
    finally:
        docker("stop", "-t", "5", container)


def check(command):
    key = "catalog:v1:tenant7:sku42"
    source = {key: "blue"}
    loads = 0

    def lookup():
        nonlocal loads
        cached = command("GET", key)
        if cached:
            return cached
        loads += 1
        value = source[key]
        command("SET", key, value, "EX", "60")
        return value

    print(command("INFO", "server").splitlines()[1])
    assert lookup() == lookup() == "blue" and loads == 1
    assert 0 < int(command("TTL", key)) <= 60
    source[key] = "green"
    assert lookup() == "blue"
    command("DEL", key)
    assert lookup() == "green" and loads == 2

    # Force the old reader to fill after a newer writer invalidates.
    command("DEL", key)
    snapshot = source[key]
    source[key] = "red"
    command("DEL", key)
    command("SET", key, snapshot, "EX", "60")
    assert lookup() == "green" and source[key] == "red"
    command("DEL", key)
    assert lookup() == "red" and loads == 3

    lease = key + ":refresh"
    assert command("SET", lease, "worker-A", "NX", "PX", "30000") == "OK"
    assert command("SET", lease, "worker-B", "NX", "PX", "30000") == ""
    release = """
        if redis.call('get', KEYS[1]) == ARGV[1] then
            return redis.call('del', KEYS[1])
        end
        return 0
    """
    assert command("EVAL", release, "1", lease, "worker-B") == "0"
    assert command("GET", lease) == "worker-A"
    assert command("EVAL", release, "1", lease, "worker-A") == "1"
    command("SET", "ephemeral", "value", "PX", "250")
    deadline = time.monotonic() + 5
    while command("EXISTS", "ephemeral") == "1":
        if time.monotonic() > deadline:
            raise TimeoutError("expiry not observed")
        time.sleep(0.05)
    assert command("TTL", "ephemeral") == "-2"
    print("cache, stale refill, lease ownership and expiry verified")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with assertions enabled")
    with redis() as client:
        check(client)
```


### Search program

The mapping uses tenant as a keyword and name as text. The search index contains a blue shoe for each of two tenants and a green bag for the first. Setting the refresh interval to −1 isolates the visibility transition. A manual refresh makes the expected document searchable.

#### [search.py](../../examples/F05-caching-and-nosql-choices/search.py)

```python
"""Check exact filters, analyzed text and refresh on isolated Elasticsearch."""
import json
import os
import secrets
import subprocess
import time

IMAGE = "docker.elastic.co/elasticsearch/elasticsearch:8.14.3"


def run():
    env = dict(os.environ, ELASTIC_PASSWORD=secrets.token_hex(24))
    cid = subprocess.check_output([
        "docker", "run", "--rm", "--pull=never", "-d", "--network=none", "--hostname=localhost",
        "-e", "ELASTIC_PASSWORD", "-e", "discovery.type=single-node",
        "-e", "network.host=127.0.0.1", "-e", "xpack.security.enabled=true",
        "-e", "xpack.security.autoconfiguration.enabled=false",
        "-e", "xpack.security.http.ssl.enabled=false",
        "-e", "ES_JAVA_OPTS=-Xms512m -Xmx512m", IMAGE
    ], text=True, env=env, timeout=30).strip()
    try:
        def call(method, path, body=None):
            script = """
                curl --silent --fail --max-time 8 -u "elastic:$ELASTIC_PASSWORD" \\
                     -X "$1" -H 'Content-Type: application/json' \\
                     --data-binary @- "http://127.0.0.1:9200/$2"
            """
            raw = subprocess.check_output([
                "docker", "exec", "-i", cid, "bash", "-c", script, "api", method, path
            ], input=json.dumps(body) if body is not None else "", text=True, timeout=15)
            return json.loads(raw)

        deadline = time.monotonic() + 100
        while True:
            try:
                print(call("GET", "")["version"]["number"])
                break
            except subprocess.CalledProcessError:
                if subprocess.run(["docker", "inspect", cid], stdout=subprocess.DEVNULL,
                                  timeout=10).returncode != 0:
                    raise RuntimeError("Node exited during startup")
                if time.monotonic() > deadline:
                    raise TimeoutError("Elasticsearch startup")
                time.sleep(2)
        call("PUT", "products", {
            "settings": {"number_of_replicas": 0, "refresh_interval": "-1"},
            "mappings": {"properties": {
                "tenant": {"type": "keyword"}, "name": {"type": "text"}
            }}
        })
        query = {"query": {"bool": {
            "filter": [{"term": {"tenant": "T1"}}],
            "must": [{"match": {"name": "shoe"}}]
        }}}

        def results():
            return [hit["_id"] for hit in call("POST", "products/_search", query)["hits"]["hits"]]

        for key, tenant, name in [("1", "T1", "Blue Shoe"), ("2", "T2", "Blue Shoe"),
                                   ("3", "T1", "Green Bag")]:
            call("PUT", "products/_doc/" + key, {"tenant": tenant, "name": name})
        assert call("GET", "products/_doc/1")["found"]
        assert results() == []
        call("POST", "products/_refresh")
        assert results() == ["1"]
        print("document lookup, refresh and tenant-filtered search verified")
    finally:
        subprocess.run(["docker", "stop", "-t", "10", cid], check=True, timeout=30)


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with assertions enabled")
    run()
```

## 6. Alternatives and trade-offs

| Option | Choose when | Cost |
|---|---|---|
| Improve the relational query | The database can meet the target with a better plan | Index maintenance and database capacity |
| In-process cache | Small hot set and per-instance divergence are acceptable | Duplicate memory and local invalidation |
| Shared Redis cache | Many replicas reuse the same costly result | Network hop, hot keys and cache availability |
| Embedded document | Aggregate reads dominate and growth is bounded | Update fan-out for duplicated shared facts |
| Wide-column table | High write volume with known partition-oriented reads | Query-specific schemas, hot partitions and repair |
| Search projection | Relevance, text analysis and faceting matter | Index lag, extra storage and reindexing |
| Strong authoritative lookup | A stale answer can violate a business rule | Higher dependency on authoritative store latency |

A search deployment may keep a product ID, searchable description and approximate display price, then retrieve authoritative data for the small result page. This limits some stale fields but adds a second lookup and cannot repair an item missing from the candidate set. A deleted product needs a deletion event as well as an authoritative final check.

## 7. Production considerations

### Capacity and failure budgets

With 10,000 requests per second and a 95% hit rate, a simplified model predicts 500 origin loads per second. A total cache outage can expose the origin to 10,000 requests per second, a twentyfold increase. Coalescing, retries, negative hits and multi-key reads change the calculation. Measure actual fallback concurrency and cache behavior by bounded operation category. Do not tag metrics with every key.

Plan a degraded mode. Put a short budget on cache access. Permit fallback only within the authority's capacity. For safe display data serve a bounded stale value when possible. For access control or final inventory decisions, fail according to the security and business contract. A warm cache can mask a failing origin until entries expire.

### Ordering, deletes and repair

A transactional outbox can record changes alongside the authoritative write. A relay publishes a stable entity key, version and operation kind. Projection workers should tolerate duplicate delivery, reject stale updates according to a tested source-version policy and record progress. A late update must not resurrect a newer delete. Retain a tombstone or version watermark for the relevant replay horizon.

For a mapping change, create a new search index, backfill at a known point, replay changes, compare representative queries and switch the application's alias when aligned. Keep a rollback strategy for changes that arrive after the switch. Reindexing from an old document projection cannot recover facts it never stored. Use the authoritative source when necessary.

### Redis operational boundaries

A single command is atomic at the Redis server executing it. An application sequence of GET, computation and SET can interleave with other clients. Use an appropriate atomic command, optimistic WATCH protocol or short server-side operation when several steps must be conditional. Keep scripts bounded because long execution can delay other work. In Redis Cluster multi-key operations have key-placement requirements. A transaction in Redis cannot atomically commit another system's SQL transaction.

Monitor memory headroom, evictions, expirations, hit rate, latency, failed writes and hot-key distribution. Select persistence and replica behavior for the service's role. An expendable cache and a durable queue have different loss tolerance. If losing the cache loses authoritative state, revisit the architecture and recovery plan.

### Honest interview framing

The Redis and Elasticsearch examples support a statement such as “In a local experiment I reproduced stale refill and measured search visibility before and after refresh.” For a store you have only studied, explain how you would model the workload, what you would measure and where the design could fail. A local example cannot establish experience operating production clusters.

## 8. Interview questions and answers

### 1. Why cache after tuning the primary query?

First measure the actual bottleneck and reuse rate. A cache adds invalidation and failure paths. If repeated identical reads dominate and bounded staleness is acceptable, the saving may justify that cost. If every query differs or strict freshness is mandatory, the benefit can be small.

### 2. Is a TTL a guarantee of freshness?

It limits the configured lifetime of a particular cached entry. A late stale fill can restart that lifetime after the source changes. Expiry can also happen before a request due to eviction. I document when the freshness clock starts and what happens on a missed invalidation.

### 3. Why invalidate after commit?

Deleting before commit can allow another reader to reload the old committed value immediately. Invalidating after commit closes that window but still permits a delayed earlier reader to refill stale data. Reliable event delivery and a version-aware fill policy address additional cases.

### 4. How do you prevent a cache stampede?

Coalesce concurrent refreshes per key, recheck after acquiring ownership and bound waiting callers. Spread unrelated expiry times with jitter. Keep a global fallback budget and decide whether stale data may be served. A lease needs safe release and does not eliminate the possibility of overlapping workers.

### 5. Why should a refresh worker check its token before deleting a lease?

Its lease might have expired and been acquired by a successor. A blind delete would release another worker's lease. The comparison and delete must be atomic. A token check for release still cannot fence an old worker's write to a separate destination.

### 6. When is embedding a document appropriate?

When data is read and changes together, the collection remains bounded and local updates simplify consistency. I split unbounded or independently accessed children into separate records. Then I specify how references, indexes and partial failures are managed.

### 7. What does query-first wide-column modeling mean?

Choose a partition key from the lookup path, then use clustering columns to retrieve related rows in the required order. Estimate worst-case partition size and traffic. If another important query needs different placement, consider a separate maintained view or table.

### 8. Why does search miss a document that GET can retrieve?

The document retrieval path can be real-time while search uses a refreshed searchable view. Verify index name, routing, tenant filter and refresh behavior. If immediate confirmation is needed, return the write result or use document retrieval. Avoid forcing a refresh for every unrelated write.

### 9. Should an exact product code use match or term?

For an exact code, map it appropriately as a keyword and use a term-level query with the intended normalization. For a description use a text analyzer and a match query. Applying an exact term to an analyzed token stream can miss the original string.

### 10. How would you choose between Redis and Elasticsearch?

Redis is a strong candidate for low-latency lookup by a known key. Elasticsearch is designed for finding and scoring candidate documents from indexed fields. For a simple lookup I would avoid maintaining a search cluster. For discovery I would avoid implementing relevance and term analysis through ad hoc key patterns.

## 9. Production scenarios

### A. A price correction reverts on the product page

Inspect source version, fill time, invalidation sequence and replica lag. Reproduce a slow loader returning after invalidation. Remove stale entries, fix the ordering policy and keep checkout authoritative. If price changes must be immediately visible, use a source read or validated quote protocol for the affected operation.

### B. Cache failover overloads the relational database

Measure the change in misses and concurrent database calls. Shed optional work, cap fallback traffic and selectively warm important keys without exceeding the remaining budget. Restore gradually. A broad cache flush during recovery can recreate the original surge.

### C. A device fleet produces a single hot partition

The original design grouped every device under one tenant-day key. Inspect the largest tenants and busiest devices. Add a device or bucket dimension that matches the lookup path. Bound the number of partitions needed for a read and plan dual-read or backfill during migration. Measure the busiest partition, not only the average.

### D. A deleted product returns after reindexing

Compare the snapshot cutoff with the delete event and projection watermark. A stale bulk feed can overwrite a newer deletion. Reconcile affected IDs against authority, preserve deletion versions, replay post-snapshot changes and verify both missing and present documents before switching traffic. Check for existing cache entries separately.

## 10. Solved problems

### Problem 1 — Count source loads and reproduce stale refill

**Input.** Read blue twice, update the source to green, invalidate and read again. Then simulate a delayed green reader across a red write.

**Solution.** The first lookup misses and fills. The second is a hit, so the source load count is one. The source changes to green while the cached value stays blue. Deleting the key permits the second load. The delayed reader captures green, then the writer commits red and deletes the key. The old reader stores green after that deletion. The next lookup returns green even though the authority contains red. A final invalidation and reload yields red with three source loads through the lookup function.

The test intentionally controls the order. A production interleaving may require correlating versions and traces to diagnose. This counter excludes the separate read of the snapshot made directly by the fixture.

### Problem 2 — Prevent release by a non-owner

**Input.** Worker A sets a lease for 30 seconds. Worker B attempts acquisition and then tries to release A's lease.

**Solution.** NX permits A's first request only. B receives no value for its acquisition attempt. The script supplied to EVAL compares the exact stored token to the caller's token. B gets zero and A remains the owner. A then releases successfully and receives one. The separate short-lived key disappears, and TTL returns −2. The test checks a bounded eventual condition rather than an exact scheduling instant.

This exercise tests conditional acquire, release and expiry. It does not measure a real burst, failover or the duration of a remote load. To harden a destination write, add a version condition independently of the lease.

### Problem 3 — Distinguish retrieval from search visibility

**Input.** Two tenants each have a blue shoe. Tenant T1 also has a green bag. Search for shoe within T1.

**Solution.** Disable automatic refresh for the fixture, index the three documents and confirm the first document is retrievable by ID. The initial search sees no hits. Refresh the index and repeat. The result contains ID 1 only. The T2 shoe fails the tenant filter and the T1 bag fails the text match. Exact tenant semantics and analyzed text are tested in the same query.

In production consider normal periodic refresh or an appropriate wait-for-refresh policy. Waiting for the next automatic refresh is unsuitable when periodic refresh is disabled as in this fixture.

### Problem 4 — Design a product catalog with three access paths

**Requirements.** Checkout must enforce current price and remaining inventory. Browse requests tolerate brief staleness. Search requires ranked text matches and tenant isolation.

**Solution.** Keep transactional price, inventory and reservations in the authority. Use an atomic stock predicate and store the accepted price. Cache a display projection with finite TTL under a scoped key. Publish versioned catalog events from an outbox to invalidate cached copies and maintain a search projection. Return ranked candidate IDs, recheck visibility where required and enforce final price at checkout.

Test a lost invalidation, late fill, stale search update, duplicate event, delete during reindex and total cache outage. The two labs demonstrate individual mechanisms. The integrated architecture is a design exercise. A smaller system could start with relational text search and no second datastore if measured demand permits.

## 11. Quick revision

| Signal | First investigation |
|---|---|
| Stale value after invalidation | Late fill, lagging source and event order |
| Repeated hot-key misses | Coalescing, lease ownership and fallback limits |
| Evictions with long TTL | Memory pressure, key sizes and eviction policy |
| Huge document or partition | Unbounded children, skew and bucket design |
| GET succeeds, search misses | Refresh, routing and query mapping |
| Deleted item reappears | Stale replay, missing tombstone or reindex cutoff |
| Strong business invariant | Verify at the authoritative write boundary |

**Interview takeaway.** “For every extra copy I define the source of truth, allowed staleness, failure behavior and repair path. I can then explain which local experiments support my design and which production assumptions still need evidence.”

## 12. References

- Redis [keyspace](https://redis.io/docs/latest/develop/using-commands/keyspace/), [SET](https://redis.io/docs/latest/commands/set/), [TTL](https://redis.io/docs/latest/commands/ttl/), [lease ownership patterns](https://redis.io/docs/latest/develop/clients/patterns/distributed-locks/) and [eviction](https://redis.io/docs/latest/develop/reference/eviction/) describe key and memory behavior.
- [MongoDB data modeling](https://www.mongodb.com/docs/manual/data-modeling/) and [Apache Cassandra data modeling](https://cassandra.apache.org/doc/latest/cassandra/developing/data-modeling/intro.html) explain document and partition-oriented choices.
- Elasticsearch 8.14 [near real-time search](https://www.elastic.co/guide/en/elasticsearch/reference/8.14/near-real-time.html), [text mapping](https://www.elastic.co/guide/en/elasticsearch/reference/8.14/text.html), [bool queries](https://www.elastic.co/guide/en/elasticsearch/reference/8.14/query-dsl-bool-query.html) and [refresh](https://www.elastic.co/guide/en/elasticsearch/reference/8.14/indices-refresh.html) describe the search fixture.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · F04 — Data modeling and scaling](F04-data-modeling-and-scaling.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**F05 generated.** Next is [G01 — Architecture evolution and service boundaries](../G-microservices/G01-architecture-evolution-and-service-boundaries.md) (P0).

**Verification.** Local Redis 7.4.9 passed cache-hit, stale refill, expiry and conditional release checks. Elasticsearch 8.14.3 passed direct retrieval, before/after refresh and scoped search checks with a temporary identity inside an isolated container. Document stores, wide-column stores, multi-node recovery and integrated checkout were discussed conceptually.
