# G03 — Discovery, gateways and configuration

## 1. Metadata and learning objectives

**Volume G · Microservices and distributed systems · P0 · Java 25 LTS**

- **Prerequisites** · E09 on readiness and profiles, G01 on ownership and G02 on transport contracts.
- **Goals** · Trace a request from a stable name to an endpoint, locate load-balancing decisions, separate gateway and BFF duties, compare mesh deployment approaches and reason about stale configuration.
- **Lab** · A Java route table applies complete endpoint snapshots, rejects obsolete revisions and simulates lease expiry under a controlled clock. Kubernetes, DNS and mesh behavior are covered through documented architecture.

[Request path](#4-internal-mechanics) · [Java lab](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems)

## 2. Executive overview

A deployment changes the inventory pods. DNS still resolves the service name, the Kubernetes Service still exists and new pods pass readiness checks. A client continues sending most traffic to an old pod. Is DNS broken?

Possibly, but an ordinary ClusterIP service usually keeps the same virtual address during a pod rollout. The client may be reusing one long-lived connection. A component selecting a backend per connection can leave that connection attached to the old backend while new connections reach new pods.

Start with the **unit of selection**. A name can resolve to a virtual IP or a set of endpoint addresses. A network component can select a target per flow. An HTTP proxy can select a backend for a request or stream. A client load balancer can make a decision for each RPC. Each decision can use state of a different age.

## 3. Fundamentals

### Discovery arrangements

| Arrangement | Client receives | Who selects a backend? | Operational risk |
|---|---|---|---|
| Fixed endpoint | Configured host and port | Often a single target or external balancer | Manual updates and stale addresses |
| Kubernetes ClusterIP Service | Stable virtual service address | Cluster service data plane for eligible traffic | Connection reuse and propagation delay |
| Kubernetes headless Service | Typically individual endpoint addresses through DNS | Client or its resolver and balancing policy | Stale caches and uneven selection |
| Registry-aware client | Instance list with metadata | Local load balancer | Client library drift and unbounded refresh |
| Proxy or mesh | Logical destination and a local or remote proxy path | Proxy data plane under configured policy | Stale policy, proxy failure and duplicated resilience rules |

Service discovery locates candidates. Health filtering decides which candidates are eligible. Load balancing selects one. Authentication establishes identity. An IP address from discovery alone does not authorize an operation.

### Kubernetes vocabulary

- A **Pod** is an instance of a workload with a lifecycle and network identity. A replacement can have another IP.
- A **Service** exposes a stable endpoint abstraction. A selector can identify pods through labels. The service port and the destination targetPort can differ.
- **EndpointSlices** represent groups of backing addresses, ports and conditions such as ready, serving and terminating. A Service can have multiple slices. Consumers must account for updates and duplicates.
- **DNS** publishes names within a configured cluster domain. A typical service name is `inventory.sales.svc.cluster.local` when the cluster domain is cluster.local. A same-namespace client can often use the short name. Cross-namespace callers should make the intended namespace explicit.
- A **headless Service** uses `clusterIP: None`. It can expose backing addresses through DNS without a service virtual IP. Endpoint readiness and settings such as publishNotReadyAddresses influence which records are published.

Headless discovery can help a protocol that needs individual peers, but a client must refresh, select and retire endpoints appropriately. An ordinary Service can be simpler for HTTP clients that do not need endpoint awareness.

### Gateway, BFF and service mesh

An API gateway manages a boundary such as external traffic entering a system. It can terminate TLS, authenticate callers, route requests, apply quotas and normalize cross-cutting headers. Domain ownership and object-level authorization remain with the responsible application.

A backend for frontend (BFF) shapes responses for a particular experience. A mobile itinerary view may need a compact summary and optional weather while a desktop view needs a detailed booking history. A BFF can compose those representations under one deadline. Avoid copying business invariants into every BFF.

A mesh applies policies to service-to-service traffic via a data plane, with a control plane distributing configuration and identity information. Sidecar deployments place a proxy alongside a workload. Other approaches use shared node-level components and optional application-layer proxies. Exact features depend on the product and deployment mode. A mesh may coexist with an edge gateway and a client-specific BFF.

## 4. Internal mechanics

### Follow a request across two planes

```mermaid
flowchart LR
    Client --> Edge[Gateway]
    Edge --> Mobile[Mobile BFF]
    Mobile --> Service[Inventory destination]
    Service --> A[Inventory A]
    Service --> B[Inventory B]
    Config[Control plane] -. policy .-> Edge
    Registry[Endpoint discovery] -. eligible set .-> Service
    Secret[Credential source] -. identity material .-> Mobile
```

The solid arrows show conceptual request dependencies. The dotted arrows describe configuration distribution. In this design the control plane is outside the normal request path. Existing traffic can continue during a control outage only while the data plane retains usable state and credentials. A newly started instance without trusted configuration may need to remain unready.

### Discovery, caching and draining

1. A pod becomes ready after required initialization. Controllers update endpoint information. Data-plane components observe and apply that change asynchronously.
2. A caller resolves a service name. DNS resolver caches, negative caching, the JVM's address cache and a client library's own resolver can produce different effective lifetimes.
3. A connection pool can reuse an existing connection without invoking DNS again. Changing a DNS TTL cannot close an open HTTP/2 connection.
4. A backend is selected. A flow-based path can keep the chosen destination for that connection. An L7 proxy may choose a backend for each request or stream, depending on its implementation and protocol support.
5. During withdrawal the application should stop admitting unsuitable work, communicate draining and complete in-flight requests within a budget. Stale routing can deliver requests during propagation. E09 demonstrates why a readiness check alone is insufficient.

On Java 25, inspect the JVM's InetAddress cache behavior and relevant security properties, plus the actual HTTP library's resolver. A Netty-based client may not use exactly the same resolution path as a client using the JDK resolver. Verify positive and negative caching and connection turnover before tuning either.

### Load-balancing choices

| Algorithm | Useful property | Limitation |
|---|---|---|
| Round robin | Simple distribution across equivalent endpoints | Equal request counts need not mean equal work |
| Weighted selection | Can account for relative capacity or a canary share | Static weights can lag actual conditions |
| Least active requests | Responds to in-flight work in an L7 component | Requires accurate local occupancy and can favor cold instances |
| Random two choices | Samples two candidates and chooses a less loaded one | Requires a useful load signal and cannot fix a global hot key |
| Consistent or rendezvous hashing | Reduces remapping when ownership changes | Hot keys can overload one destination |
| Zone preference | Can reduce cross-zone latency and transfer | Requires spillover when a local zone is saturated |

For example, 20 persistent connections carrying 1,000 requests each yield only 20 connection-level selection events. Even a fair random selector may leave some pods underused. Increasing pod count alone may not redistribute existing traffic. Measure requests, streams and connections per endpoint.

### Central configuration and secrets

Separate a stable bootstrap contract from changeable policy. A bootstrap identity must obtain authorized configuration without requiring the very credential it is trying to fetch. Validate required keys, endpoint identities, route uniqueness, allowed destinations and version compatibility before activation. Publish a complete immutable snapshot so a request cannot observe a new target with old policy.

A Kubernetes ConfigMap stores non-confidential configuration. A Secret is intended for sensitive material. Base64 encoding is not encryption. Apply least-privilege access, appropriate encryption at rest, workload identity and controlled audit logging. Restrict who can create a workload capable of mounting secrets. Avoid returning secret values through diagnostic endpoints.

Environment-derived values are generally fixed for a process. Mounted files can update asynchronously, but applications must reload them and subPath mounts do not receive ordinary projected updates. For credential rotation, establish overlap, validate the new material, update live clients or recycle connections, then retire old credentials. Never treat a new configuration revision alone as proof that old connections stopped using the previous identity.

### Authority and revision semantics

The lab accepts a complete snapshot with a strictly increasing revision from one hypothetical authority. An older revision must never overwrite a newer one. An explicit empty list is meaningful and withdraws all targets. A failed watch or malformed payload is different. Keep a validated prior snapshot only under a declared age policy. Security-sensitive revocations can require immediate fail-closed behavior.

The counter here is an application-defined sequence. Kubernetes resourceVersion has narrower ordering rules. Kubernetes 1.35+ conformance requires orderable versions for built-in resources and CRDs within the same API group and resource type. Compare as arbitrary-precision decimal integers where supported. For nonnumeric versions from extension servers rely only on equality. Never use a single counter across resource kinds. Follow list/watch semantics and recover expired watches with a relist.

## 5. Implementation

### Minimal service example

Illustrative Kubernetes resource. It is not applied by the Java program.

```yaml
apiVersion: v1
kind: Service
metadata:
  name: inventory
  namespace: sales
spec:
  selector:
    app: inventory
  ports:
    - name: http
      port: 80
      targetPort: 8080
```

A BFF in a different namespace can use the service name with the sales namespace. A successful DNS answer for a ClusterIP does not establish that the selector currently matches any ready pods or that those pods listen on port 8080. Check EndpointSlices and target port before blaming application authentication.

The Java example starts after discovery has produced a candidate list. The only accepted route is a canonical GET /quotes. Status 200 represents selection of a target, not an actual backend response. The IDs are internal names and the program does not resolve or connect to arbitrary addresses.

### Runnable Java 25 example

Run the [complete program](../../examples/G03-discovery-gateways-and-configuration/RouteTable.java) from the repository root with JDK 25.

```shell
javac -encoding UTF-8 --release 25 -Xlint:all -Werror -d examples/G03-discovery-gateways-and-configuration/target examples/G03-discovery-gateways-and-configuration/RouteTable.java
java -ea -cp examples/G03-discovery-gateways-and-configuration/target RouteTable
```

The test feeds endpoints A through D with readiness and draining flags. A fake monotonic clock advances exactly to the lease boundary. The expected output is `routing, drain, revision, expiry and recovery verified`. The five-second lease is a teaching parameter. No DNS query, gateway controller or service mesh runs in this fixture.

```java
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.LongSupplier;

public final class RouteTable {
    record Endpoint(String name, boolean ready, boolean draining) {
        Endpoint {
            if (name == null || !name.matches("[a-z][a-z0-9-]{0,31}")) {
                throw new IllegalArgumentException("invalid endpoint ID");
            }
        }
    }

    record Snapshot(long revision, long received, List<String> eligible) {
        Snapshot {
            if (revision <= 0) throw new IllegalArgumentException("revision");
            eligible = List.copyOf(eligible);
        }
    }

    record Decision(int status, long revision, Optional<String> target) {}

    private final AtomicReference<Snapshot> current = new AtomicReference<>();
    private final AtomicLong cursor = new AtomicLong();
    private final LongSupplier nanos;
    private final long maxAge;

    RouteTable(LongSupplier nanos, Duration lease) {
        this.nanos = Objects.requireNonNull(nanos);
        maxAge = lease.toNanos();
        if (maxAge <= 0) throw new IllegalArgumentException("lease");
    }

    boolean publish(long revision, List<Endpoint> endpoints) {
        var seen = new HashSet<String>();
        var eligible = new ArrayList<String>();
        for (Endpoint endpoint : List.copyOf(endpoints)) {
            if (!seen.add(endpoint.name())) throw new IllegalArgumentException("duplicate");
            if (endpoint.ready() && !endpoint.draining()) eligible.add(endpoint.name());
        }
        var next = new Snapshot(revision, nanos.getAsLong(), eligible);
        for (;;) {
            Snapshot before = current.get();
            if (before != null && revision <= before.revision()) return false;
            if (current.compareAndSet(before, next)) return true;
        }
    }

    Decision choose(String method, String canonicalPath) {
        Snapshot view = current.get();
        long revision = view == null ? 0 : view.revision();
        if (!"GET".equals(method) || !"/quotes".equals(canonicalPath)) {
            return new Decision(404, revision, Optional.empty());
        }
        if (view == null || view.eligible().isEmpty() ||
                nanos.getAsLong() - view.received() >= maxAge) {
            return new Decision(503, revision, Optional.empty());
        }
        int index = Math.floorMod(cursor.getAndIncrement(), view.eligible().size());
        return new Decision(200, revision, Optional.of(view.eligible().get(index)));
    }

    private static Endpoint up(String name) { return new Endpoint(name, true, false); }

    public static void main(String[] args) {
        if (!RouteTable.class.desiredAssertionStatus()) throw new IllegalStateException("use -ea");
        var clock = new AtomicLong();
        var router = new RouteTable(clock::get, Duration.ofSeconds(5));
        assert router.choose("GET", "/quotes").status() == 503;
        assert router.publish(1, List.of(up("a"), up("b"),
                new Endpoint("c", false, false), new Endpoint("d", true, true)));
        for (String name : List.of("a", "b", "a", "b")) {
            assert router.choose("GET", "/quotes").target().orElseThrow().equals(name);
        }
        Decision inFlight = router.choose("GET", "/quotes");
        assert router.publish(3, List.of(up("b")));
        assert !router.publish(2, List.of(up("a")));
        assert inFlight.target().orElseThrow().equals("a");
        assert router.choose("GET", "/quotes").target().orElseThrow().equals("b");
        try {
            router.publish(4, List.of(up("a"), up("a")));
            throw new AssertionError("duplicate accepted");
        } catch (IllegalArgumentException expected) {
            assert router.choose("GET", "/quotes").revision() == 3;
        }
        assert router.choose("POST", "/quotes").status() == 404;
        assert router.choose("GET", "/quotes/private").status() == 404;
        assert router.publish(5, List.of());
        assert router.choose("GET", "/quotes").status() == 503;
        assert router.publish(6, List.of(up("c")));
        clock.set(Duration.ofSeconds(5).toNanos());
        assert router.choose("GET", "/quotes").status() == 503;
        assert !router.publish(6, List.of(up("c")));
        assert router.publish(7, List.of(up("c")));
        assert router.choose("GET", "/quotes").target().orElseThrow().equals("c");
        System.out.println("routing, drain, revision, expiry and recovery verified");
    }
}
```

## 6. Alternatives and trade-offs

| Approach | Good fit | Responsibility retained by the application |
|---|---|---|
| Standard Service and cluster DNS | Simple in-cluster calls | Deadlines, authentication, cancellation and application errors |
| Headless discovery with a client balancer | Per-instance routing or long-lived multiplexed clients | Refresh, draining, endpoint validation and fallback |
| Gateway API with a controller | Shared ingress infrastructure with delegated route ownership | Route correctness, application authorization and provider support |
| BFF | Different client experiences need different response shapes | Dependency budgets and graceful handling of optional failures |
| Mesh | Many services need consistent identity, traffic and telemetry policy | Domain authorization, idempotency and correct business behavior |
| Central configuration service | Coordinated updates, revision history and controlled distribution | Safe defaults, startup failure policy, validation and version migration |

Kubernetes Gateway API uses resources such as GatewayClass, Gateway and HTTPRoute. A controller implements the behavior. Installing definitions by itself does not deliver a working gateway. Verify route attachment, allowed namespaces, backend reference permission, listener compatibility and controller status conditions. A BFF is application code and can be deployed behind that gateway.

## 7. Production considerations

### Route safely

Define the external hostname, accepted methods, canonical path, target service and permitted transformations. Normalize consistently between gateway and service. Review encoded paths, trailing separators and prefix rewrites against the same test cases. Use an allowlist of service identities. A client-provided header or query string must not select arbitrary internal destinations.

Authenticate at the edge as appropriate. Strip untrusted identity forwarding headers and use a verified service-to-service identity for downstream policy. A service still decides whether a caller may access a specific record. Preserve trace context within a documented trust policy. Avoid exposing backend addresses, topology and secrets in public failures.

### Bound configuration staleness

Estimate the risk over each independent cache. A registry watch can be healthy while TLS credentials expire. DNS can be up to date while a connection pool keeps a draining endpoint. A data-plane instance can fail to apply one incompatible route while the central version looks correct. Track the active revision, time since successful refresh, update failures, endpoint counts and certificate expiry per workload.

For the simulation the authority issues new increasing revisions to renew eligibility. A system whose state changes rarely needs separate proof of freshness, such as a verified heartbeat. Do not let an arbitrary delayed duplicate renew a stale configuration. Store revision scope and epoch durably when a controller can restart its sequence.

### Avoid overlapping control loops

If the HTTP client, gateway and mesh each make up to three attempts, one request can lead to 27 downstream attempts. Choose one retry owner per operation, define a common deadline and prevent unsafe writes from being replayed. Apply rate limits at the unit callers understand. A local per-instance limiter multiplied by the fleet size may exceed the intended tenant allowance.

A mesh can remove repetitive transport configuration from code while adding proxy resources and another failure domain. Test identity renewal, certificate expiration, control-plane outages, mixed deployment revisions and overhead on representative traffic before enabling it fleet-wide.

## 8. Interview questions and answers

### 1. Why can DNS succeed while a Kubernetes service fails?

A standard Service can have a resolvable virtual address with no usable backend. I check the namespace, service port, target port, selector, EndpointSlices, readiness and network policy. Then I test whether the application is actually listening on the expected address and port.

### 2. How does a headless Service change client responsibility?

The client can receive individual endpoint addresses instead of one service virtual IP. It needs a policy for selecting among them, refreshing membership and handling instances that leave. A client choosing the first address forever can concentrate traffic.

### 3. Why are new replicas idle after scaling out?

A small number of long-lived connections may carry most requests. If backend selection occurs when a connection is opened, new endpoints can wait for connection turnover. I compare active connections, HTTP streams and requests per instance before changing DNS settings.

### 4. When would you introduce a BFF?

When two client types need substantially different aggregation, payloads or release cadence. A BFF can reduce client round trips. I keep shared domain rules in the owning service and bound the number and duration of downstream calls.

### 5. Is a service mesh a replacement for an API gateway?

Their roles can overlap, but the gateway usually owns a boundary for external traffic while a mesh often applies policies to internal service traffic. A product can provide both. I identify who owns routing, identity, rate limits and retries on each hop to avoid gaps or duplication.

### 6. How do you apply a routing update without exposing partial state?

Build and validate a complete immutable snapshot. Compare its revision with the active state and publish with one atomic operation. Requests already using the earlier snapshot can finish under the old decision. A separate drain or revocation mechanism addresses those in-flight requests.

### 7. What should happen when centralized configuration is unavailable?

A running instance can use its last validated configuration within a policy-specific window. A new instance without a trusted baseline may need to stay unready. I distinguish unavailable updates, confirmed removal of all targets and expired credentials. They require different responses.

### 8. Can I store credentials in a ConfigMap if they are encoded?

Encoding does not make data confidential. Use an appropriate secret source, workload identity and least-privilege access. Protect stored and transmitted values, restrict observability and ensure clients actually reload credentials during rotation.

### 9. Why is round robin sometimes unfair?

Equal request counts do not imply equal service time, payload size or CPU use. A backend processing several expensive requests may need fewer additional assignments. I evaluate load signals, queue time, endpoint capacity and the unit selected by the balancer.

### 10. How do you handle a route update delivered twice?

Apply an idempotent revision policy appropriate to the source. For this lab a duplicate has no effect and cannot extend the lease. In a real watch API, follow its cursor semantics, resynchronize after gaps and prevent an older snapshot from replacing more recent state.

## 9. Production scenarios

### A. A canary intended for 5% receives most requests

Confirm whether the weight applies to connections, requests, streams or user cohorts. A small number of persistent clients can produce skew. Inspect route priority, session affinity and per-endpoint telemetry. Use stable cohorts if the same customer must stay on one compatible version. Roll back with a higher revision and confirm data-plane acknowledgement.

### B. The configuration service fails during an autoscaling event

Existing pods have a valid snapshot while new pods cannot bootstrap. Keep new instances unready until a trusted baseline is available. Protect older capacity from removal while recovering distribution. Use a signed or otherwise trusted bootstrap artifact where appropriate and bound its useful lifetime. Verify behavior after the last known snapshot expires.

### C. A credential rotates but downstream calls still fail

Inspect which revision is active, whether the process reads an environment variable or file and whether existing clients hold old credentials. Check certificate subject, trust chain and expiry without logging secrets. Establish new connections under the replacement identity, verify them and gradually retire old connections. Avoid rotating all replicas simultaneously without a recovery path.

### D. A mobile BFF hangs when recommendations slow down

Classify booking state as mandatory and recommendations as optional. Give the optional call a short sub-deadline and bounded concurrency. Return a documented partial response if the optional service fails. Measure user-visible completion and the degraded fraction. Ensure a mesh retry cannot exceed the BFF's remaining deadline.

## 10. Solved problems

### Problem 1 — Exclude unhealthy and draining endpoints

**Input.** A and B are ready, C is unready and D is draining. Select four targets for GET /quotes.

**Solution.** Validate each endpoint ID, reject duplicates and precompute the eligible list during publication. The global cursor produces A, B, A, B. The program uses floorMod to keep the resulting index nonnegative even when a signed counter eventually wraps. An unlisted method or longer private path produces no selection.

Publication uses O(n) expected time and space for n candidate IDs before contention. A request reads one immutable snapshot and indexes its list in O(1) time. Under concurrent publication, the compare-and-set loop can retry.

### Problem 2 — Prevent an old update from restoring withdrawn endpoints

**Input.** Revision 1 contains A and B. Revision 3 contains only B. A delayed revision 2 proposes A.

**Solution.** The writer compares each new snapshot to the currently published revision. Revision 2 loses even if it was assembled before revision 3 arrived. A malformed revision 4 containing duplicate IDs fails validation and leaves version 3 active. A previously selected request retains its A decision, while new requests select B.

This shows the distinction between atomic publication and cancellation. Revoking a sensitive permission may require additional checks before the protected action. Routing changes alone do not retract existing requests.

### Problem 3 — Distinguish empty, expired and restored membership

**Input.** A valid revision 5 contains no endpoints. Revision 6 restores C. At exactly five elapsed seconds the selector is invoked again.

**Solution.** The valid empty list produces 503 immediately. The restored list becomes unusable when its age reaches the configured bound. Replaying revision 6 cannot renew it. Revision 7 makes C eligible again. The monotonic clock allows the boundary to be tested without real sleeps.

The simulation assumes a trusted source and a fresh monotonically increasing sequence. If updates can be delayed before arrival, local receipt time alone may overstate freshness. Production protocols must define source freshness, watch continuity and behavior after restart.

### Problem 4 — Diagnose a stale connection after endpoint removal

**Input.** DNS resolves a stable ClusterIP. EndpointSlices contain only replacement targets, yet a small group of requests still hits an older instance.

**Solution.** Correlate the client's connection establishment times with deployment and endpoint changes. Compare a controlled fresh connection with an existing pooled one. If only the old connection uses the withdrawn backend, review server drain, connection lifetime and multiplexed stream behavior. If fresh connections are affected too, inspect propagation to the active data plane and route configuration.

Repeat with new and existing connections during a staged rollout. Check that admitted work finishes and no new requests are accepted beyond the agreed drain window. This is a diagnostic design. The Java test covers retained route decisions only.

## 11. Quick revision

| Symptom | Check |
|---|---|
| DNS resolves but no traffic succeeds | Selector, endpoint health, ports and network policy |
| New pods underused | Connection reuse and selection granularity |
| Stale route returns | Update ordering, revision scope and watch gaps |
| Approved revision has no backends | Withdraw traffic according to the explicit empty state |
| Rotation did not take effect | Projection, reload and client connection lifetime |
| Unexpected retry volume | Client, BFF, gateway and mesh policies |

**Interview takeaway.** “I trace the logical destination through resolution, target selection and connection reuse. I specify how each layer receives updates, how long it may use stale state and how it withdraws unhealthy targets.”

## 12. References

- Kubernetes [Services](https://kubernetes.io/docs/concepts/services-networking/service/), [DNS for Services and Pods](https://kubernetes.io/docs/concepts/services-networking/dns-pod-service/) and [EndpointSlices](https://kubernetes.io/docs/concepts/services-networking/endpoint-slices/) describe naming and backend discovery.
- [ConfigMaps](https://kubernetes.io/docs/concepts/configuration/configmap/), [Secrets](https://kubernetes.io/docs/concepts/configuration/secret/) and [Gateway API](https://kubernetes.io/docs/concepts/services-networking/gateway/) describe configuration and ingress resources.
- [Backends for frontends](https://learn.microsoft.com/en-us/azure/architecture/patterns/backends-for-frontends) and [Istio architecture](https://istio.io/latest/docs/ops/deployment/architecture/) cover client-specific APIs and mesh components.
- [Java 25 InetAddress](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/net/InetAddress.html) documents resolution and address caching. [Kubernetes API concepts](https://kubernetes.io/docs/reference/using-api/api-concepts/) covers resource versions and watch recovery.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · G02 — Service communication and API design](G02-service-communication-and-api-design.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**G03 generated.** Next is [G04 — Resilience and failure handling](G04-resilience-and-failure-handling.md) (P0).

**Verification.** The Java 25 program compiled with strict lint and passed the assertion-enabled routing, draining, revision, expiry and recovery checks. The simulation used no network. The Kubernetes resource, BFF, DNS and service mesh sections are design examples. No cluster was modified.
