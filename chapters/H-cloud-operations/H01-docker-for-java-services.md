# H01 — Docker for Java services

## 1. Metadata and learning objectives

Volume H · Cloud and operations · P0 · Java 25 LTS · Docker Engine with BuildKit · Docker Compose v2-style CLI using the Compose Specification.

Review Java execution and packaging, G03 discovery, G04 deadlines and G12 capacity. Build a multi-stage image, run a non-root JVM with a bounded memory budget, explain Docker networking and test graceful termination in a disposable Compose project.

## 2. Executive overview

The same order API passes on a developer laptop and gets killed in a container under load. Its Java heap fits the advertised limit, but a heap is only one part of the process. The next deployment loses requests when its old container stops. Packaging is successful in both cases. Runtime resource and lifecycle contracts still need testing.

An image packages the filesystem and startup defaults. A container is an isolated process with a writable layer unless configured otherwise. Compose describes a group of services, networks and related settings. Host kernel facilities enforce runtime limits. The JVM reads available resources and applies its own ergonomics inside those limits.

## 3. Fundamentals

| Term | Responsible for | Example |
|---|---|---|
| Image | Content-addressed layers and config | Java runtime, app classes and default entrypoint |
| Tag | Mutable reference to an image | A Java 25 patch-family tag moves as releases are published |
| Digest | Immutable reference to the identified content | Approved deployment artifact |
| Build context | Files made available to the builder | Source and Dockerfile selected by dockerignore |
| Container | Process and isolation configuration | Runtime UID, cgroup limits, namespaces and network |
| Volume | Persistent data outside the writable container layer | Durable database directory |
| Compose project | Named set of service resources | Lab network and application instance |

Layer cache reuses build steps when their inputs are unchanged. For a Maven project copy the POM and dependency inputs before changing source where practical, then build with a locked dependency policy or controlled repositories. Copy only the runtime artifact into the final stage. Build secrets belong in an approved secret mount. Deleting credentials in a later layer cannot erase content already present in an earlier one.

Image portability depends on platform. A multi-platform tag can resolve to distinct platform manifests. A pinned manifest-list digest can still select different architecture-specific images. Validate target platforms and build output, avoid assuming ARM and x86 performance match, and retain artifact provenance and base patch policy.

## 4. Internal mechanics

### Container startup and resource accounting

```text
build context -> Java 25 JDK compile stage -> class files -> Java 25 JRE image
                                                               |
                                                  start as UID 10001
                                                               |
                            cgroup limits + network namespace -> JVM PID 1
                                                               |
                                      SIGTERM -> bounded HTTP drain -> exit
```

The Dockerfile's exec-form entrypoint invokes Java directly. A shell-form entrypoint can make a shell PID 1 and obscure signal delivery unless it explicitly execs or forwards signals. Child-process reaping can require an init wrapper for applications that launch subprocesses. Set the stop grace interval longer than the application's bounded shutdown and allow for routing propagation. Docker sends its configured stop signal and may force termination after the grace interval.

Use Java 25's supported container ergonomics on Linux. Check effective detection with JVM logs such as `-Xlog:os+container=trace` and verify CPU/memory limits inside the running environment. MaxRAMPercentage influences heap sizing against the JVM's memory basis. It is neither a process memory cap nor a promise of exact heap bytes. Alignment and other JVM rules affect results. Leave room for direct buffers, metaspace, code cache, thread stacks, native libraries, file-backed pages and additional processes such as probes. Container usage is not identical to Java heap occupancy.

CPU quota is independent of memory. CPU throttling, worker count defaults and GC behavior can inflate tail latency. Check effective available processors, throttled time, request duration and GC under representative restrictions. Virtual threads reduce several costs of blocking but do not add database connections or downstream quota.

### Networking and application boundaries

A Compose bridge network gives services DNS names inside that network. Clients connecting from another container use service name and container port. Loopback inside a container addresses that container's own namespace. Binding Java to all container interfaces allows peers on an attached network to reach the listener. Publishing a port maps host access to the container. EXPOSE documents a port and does not publish it. Bind any local diagnostic mapping to host loopback when appropriate.

The example uses an internal network and no published ports. Its probe runs inside the container. A production service would connect an ingress or caller to a permitted network and authenticate business requests. Network membership alone is not authorization. The lab readiness route returns status and a small fixed response with no customer data. The shutdown hook marks readiness false and stops acceptance using a bounded server stop. In a deployed service, remove the instance from routing, handle the propagation interval, drain existing work and persist or safely hand off unfinished business operations.

## 5. Implementation

### Minimal commands

```shell
docker build -t handbook-h01-stock:lab examples/H01-docker-for-java-services
docker compose -p handbook-h01 -f examples/H01-docker-for-java-services/compose.yaml config --quiet
```

BuildKit compiles on the JDK and copies only classes into the JRE stage. Numeric UID/GID avoids dependence on a specific user entry and requires writable directories to be deliberately provisioned. Compose drops capabilities, restricts memory and CPU, uses a read-only root file system and configures a time-bounded health probe. A dedicated endpoint and bounded process work keep the teaching app small. Its fixed worker executor is an illustrative HTTP listener, not a production admission design.

### Isolated smoke test

Run the [smoke script](../../examples/H01-docker-for-java-services/smoke.py) with Python and a local Docker Engine. It uses a unique project, waits for health, tests the effective user and memory settings and checks the shutdown marker. The finally block removes the project's disposable resources and generated image. It needs the public Temurin images available to the builder, directly or from cache. The image tags follow Java 25 patches. Pin approved digests for production deployments.

```shell
python examples/H01-docker-for-java-services/smoke.py
```

Expected output ends with `non-root, resource limits, health check and graceful shutdown passed`. First builds can require image downloads. No host application port, volume or unrelated service is used.

#### [StockServer.java](../../examples/H01-docker-for-java-services/StockServer.java)

```java
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class StockServer {
    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("probe")) {
            var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:8080/ready"))
                .timeout(Duration.ofSeconds(2)).GET().build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200 || !response.body().equals("ready\n"))
                throw new IllegalStateException("unexpected readiness result");
            return;
        }
        var ready = new AtomicBoolean();
        var server = HttpServer.create(new InetSocketAddress("0.0.0.0", 8080), 32);
        var workers = Executors.newFixedThreadPool(2);
        server.setExecutor(workers);
        server.createContext("/ready", exchange -> {
            try (exchange) {
                if (!exchange.getRequestURI().getPath().equals("/ready")) {
                    exchange.sendResponseHeaders(404, -1);
                } else if (!exchange.getRequestMethod().equals("GET")) {
                    exchange.getResponseHeaders().set("Allow", "GET");
                    exchange.sendResponseHeaders(405, -1);
                } else {
                    boolean accepting = ready.get();
                    byte[] body = (accepting ? "ready\n" : "draining\n")
                        .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
                    exchange.sendResponseHeaders(accepting ? 200 : 503, body.length);
                    exchange.getResponseBody().write(body);
                }
            } catch (IOException failure) {
                System.err.println("readiness response interrupted");
            }
        });
        Runtime.getRuntime().addShutdownHook(Thread.ofPlatform().unstarted(() -> {
            ready.set(false);
            server.stop(3);
            workers.shutdown();
            System.out.println("shutdown complete");
        }));
        server.start();
        ready.set(true);
        System.out.println("ready maxHeap=" + Runtime.getRuntime().maxMemory());
    }
}
```

#### [Dockerfile](../../examples/H01-docker-for-java-services/Dockerfile)

```Dockerfile
FROM eclipse-temurin:25-jdk-noble AS build
WORKDIR /src
COPY StockServer.java .
RUN javac -encoding UTF-8 --release 25 -Xlint:all -Werror -d /out StockServer.java

FROM eclipse-temurin:25-jre-noble
WORKDIR /app
COPY --from=build /out/ /app/
USER 10001:10001
EXPOSE 8080
STOPSIGNAL SIGTERM
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=40", "-cp", "/app", "StockServer"]
```

#### [compose.yaml](../../examples/H01-docker-for-java-services/compose.yaml)

```yaml
services:
  stock:
    build: .
    read_only: true
    mem_limit: 256m
    cpus: 1.0
    stop_grace_period: 8s
    cap_drop:
      - ALL
    healthcheck:
      test: ["CMD", "java", "-Xmx32m", "-cp", "/app", "StockServer", "probe"]
      interval: 12s
      timeout: 4s
      retries: 3
      start_period: 5s
    networks:
      - lab
networks:
  lab:
    internal: true
```

#### [.dockerignore](../../examples/H01-docker-for-java-services/.dockerignore)

```dockerignore
*
!StockServer.java
!Dockerfile
```

#### [smoke.py](../../examples/H01-docker-for-java-services/smoke.py)

```py
"""Test one isolated Compose project and remove its disposable resources."""
import json
from pathlib import Path
import re
import subprocess
import uuid

root = Path(__file__).resolve().parent
project = "handbook-h01-" + uuid.uuid4().hex[:10]
compose = ["docker", "compose", "-p", project, "-f", str(root / "compose.yaml")]


def run(*args):
    return subprocess.run(args, check=True, text=True, stdout=subprocess.PIPE,
                          timeout=240).stdout.strip()


context = run("docker", "context", "inspect", "--format", "{{.Endpoints.docker.Host}}")
if not context.startswith(("npipe:", "unix:")):
    raise SystemExit("Use a local Docker engine for this exercise.")

try:
    run(*compose, "up", "--build", "--wait", "--wait-timeout", "45")
    container = run(*compose, "ps", "-q", "stock")
    if run("docker", "exec", container, "id", "-u") != "10001":
        raise AssertionError("expected non-root runtime")
    run("docker", "exec", container, "java", "-Xmx32m", "-cp", "/app", "StockServer", "probe")
    info = json.loads(run("docker", "inspect", container))[0]
    if info["HostConfig"]["Memory"] != 256 * 1024 * 1024:
        raise AssertionError("expected 256 MiB limit")
    if not info["HostConfig"]["ReadonlyRootfs"] or info["HostConfig"]["PortBindings"]:
        raise AssertionError("unexpected root filesystem or published ports")
    logs = run("docker", "logs", container)
    heap = re.search(r"ready maxHeap=(\d+)", logs)
    if not heap or not 0 < int(heap[1]) < 128 * 1024 * 1024:
        raise AssertionError("unexpected heap with configured RAM percentage")
    run(*compose, "stop")
    result = json.loads(run("docker", "inspect", container))[0]["State"]
    if result["OOMKilled"] or result["ExitCode"] not in (0, 143):
        raise AssertionError("unexpected termination")
    if "shutdown complete" not in run("docker", "logs", container):
        raise AssertionError("shutdown hook did not complete")
    print("non-root, resource limits, health check and graceful shutdown passed")
finally:
    run(*compose, "down", "--rmi", "local")
```

## 6. Alternatives and trade-offs

| Decision | Advantage | Cost |
|---|---|---|
| JDK and application in one image | Familiar development tooling available | Compiler and build dependencies shipped into runtime |
| Multi-stage JDK to JRE | Explicit, small runtime payload and reproducible compilation | Separate base images and patch validation |
| Buildpacks | Standardized layering, lifecycle metadata and build conventions | Team needs the builder and its release model |
| Custom runtime via jlink | Bound the Java module set for a known application | Extra validation for reflection, providers and optional modules |
| Numeric non-root UID | Limits application privileges and works without passwd lookup | External file ownership and diagnostic expectations need handling |
| Host port publication | Accessible for controlled integration or demos | Host exposure, port contention and networking differences |

Prefer runtime parity for tests that depend on OS libraries, signals or memory. A smaller base image can reduce included components while removing tools needed for debugging. Inspect known dependencies and create a separate diagnostic path for production. Confirm image contents and SBOM against policy. Select a runtime base with a reliable update process.

## 7. Production considerations

Stage the immutable artifact through environments. Mount configuration and secrets through approved mechanisms rather than baking divergent credentials into images. Treat process environment and diagnostics as potential disclosure surfaces. Protect registries, scan images and base changes, and record platform, digest and build provenance. Refresh base images and run integration checks against the revised JDK and OS patches.

Use non-root runtime, narrow capabilities and read-only root where compatible. Mount only necessary writable paths. Verify file permissions under the real UID and test behavior when paths run out of space. Avoid mounting the Docker socket in an application container. Docker Engine access carries broad authority over its host environment.

For a Boot service budget `spring.lifecycle.timeout-per-shutdown-phase` and inspect the effective graceful shutdown configuration for the deployed version. Allow time for the load balancer to stop sending work, for existing requests to finish and for Kafka or task runners to commit only completed progress. Avoid assuming a shutdown hook will run after a forced kill or host failure. Persist business progress so recovery remains safe after abrupt termination.

Inspect unhealthy state, restarts, exit codes, cgroup metrics, JVM logs and runtime configuration. Compare container-level limits with application heap, thread counts, native buffers and per-process metrics. Distinguish a JVM-level out-of-memory exception from a container kill. Check OOM state and service evidence since exit 137 indicates a SIGKILL convention and can have other causes. Avoid raising limits without tracing memory growth or concurrent peaks.

## 8. Interview questions and answers

1. **What is the difference between an image and a container?** The image provides layers and startup defaults. The container is a running or stopped process instance with resource, filesystem and networking configuration.
2. **Why copy only the artifact from the build stage?** It avoids carrying source, compiler and build machinery into the final image. Validate the runtime still includes the required JVM modules and native libraries.
3. **Why does deleting a secret later fail to remove it from an image history?** Prior layers remain addressable. Avoid adding secrets to the build context or layer in the first place.
4. **Does EXPOSE open a host port?** It describes container port intent. A publish rule creates the host mapping.
5. **Why can the JVM be killed with 40% max heap?** The process and cgroup include other memory and potentially other processes. Inspect peak resident or cgroup usage and native memory contributors.
6. **Does Java always see all host CPUs?** Supported container resource awareness can adjust reported resources. Verify against cgroup and JVM settings in the actual deployment.
7. **What is the benefit of exec-form ENTRYPOINT?** It starts the Java process directly and avoids relying on a shell to forward termination signals.
8. **What does Compose health success prove?** The configured check ran successfully. Readiness, liveness and business availability depend on the meaning of that check.
9. **Why run non-root?** A compromised or faulty process has less inherent OS authority within the environment. Combine this with permissions, capabilities and network isolation.
10. **What must a graceful stop test assert?** Check that work stops being accepted, expected in-flight work completes or can recover, the process exits within its grace and shutdown evidence is captured.

## 9. Production scenarios

### The container works from inside but the host cannot reach it

Check the bind address, attached networks and publish mapping. An internal probe can succeed even when there is no host port. For a controlled demo publish to host loopback and target the correct container port. For production route through the intended ingress and test that path with its authorization policy.

### A rollout kills long-running requests

Compare SIGTERM receipt, endpoint removal time, drain limit and forced termination. Give the app enough time to finish bounded requests and persist long jobs for recovery. Avoid making shutdown unbounded. Test repeated rollouts and forced process loss to verify both completion and idempotent replay.

### Memory rises after a cache or pool change

Compare object retention and native memory, queue sizes, direct buffers, thread count and total cgroup use. Adjust cache bounds, concurrency and heap proportion under representative load. Re-test startup and peak behavior. A larger fixed heap can leave less headroom for the feature causing the increase.

### A service loses write access after switching to non-root

Identify the exact UID and target path. Use a correctly provisioned volume or change the app to log to stdout or another approved destination. Avoid recursively opening host permissions. Verify the container still starts with the desired root filesystem and capability settings.

## 10. Solved problems

### 1. Budget a JVM under 512 MiB

Input has a 512 MiB cgroup limit. The team estimates 95 MiB class metadata and compiled code, 75 MiB direct and native allocations, 42 MiB threads and auxiliary usage and 45 MiB headroom. This leaves at most 255 MiB for heap under those assumptions. Start around 240 MiB, run load and confirm actual maxima and latency. A tempting 75% heap would reserve about 384 MiB and leave roughly 128 MiB for estimated non-heap use exceeding that figure.

Check cold startup, burst concurrency, native libraries and the health probe at the same time. Determine whether increasing memory or decreasing load better meets the product objective. The arithmetic is constant work. Runtime usage is dynamic and the estimates are assumptions.

### 2. Repair a container that never reaches its sibling

A client service uses localhost:8080 to reach stock. Both run on a private Compose network. localhost points to the client container. Set the internal URL to http://stock:8080 and ensure the stock listener binds an interface reachable from the network. Leave host ports unpublished for this use. Test resolution from the client and actual readiness response. When only the listener's loopback works, verify the service bind address instead of adding a host port.

Test a missing network, correct service name and port, and a service that is not ready yet. Use bounded connection timeouts and readiness appropriate to the request contract. The sample only verifies the service from within its container. A networked client fixture can supplement that test.

### 3. Verify shutdown with a disposable service

Build the application and define the health check. Bring up a unique Compose project. Wait for readiness, assert UID 10001 and effective limits, issue stop, then verify the shutdown marker and acceptable exit code without OOM. If the stop exits by forced kill before the marker, inspect signal delivery, shutdown timing and fallback writes. Preserve evidence before automatic cleanup. The supplied smoke script checks the lifecycle marker and a simple health endpoint. It is an idle shutdown test rather than a production drain benchmark.

## 11. Quick revision

- Use exec-form startup and test termination in the deployed runtime.
- Separate compile and runtime layers. Keep secrets out of build layers.
- Test UID, filesystem, network and cgroup settings, not just application code.
- Size heap and native overhead against the real limit.
- Distinguish container loopback, internal DNS and host publication.
- Keep durable recovery for work that survives a process.

## 12. References

- [Docker multi-stage builds](https://docs.docker.com/build/building/multi-stage/)
- [Dockerfile instructions and startup semantics](https://docs.docker.com/reference/dockerfile/)
- [Compose networking](https://docs.docker.com/compose/how-tos/networking/)
- [Docker CPU and memory limits](https://docs.docker.com/engine/containers/resource_constraints/)
- [Java 25 launcher and JVM runtime options](https://docs.oracle.com/en/java/javase/25/docs/specs/man/java.html)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · G13 — Advanced distributed architecture patterns](../G-microservices/G13-advanced-distributed-architecture-patterns.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**H01 generated.** Next is [H02 — Kubernetes fundamentals and troubleshooting](H02-kubernetes-fundamentals-and-troubleshooting.md) (P0).

**Verification.** Docker Desktop Linux engine and Docker Compose 5.3.0 validated the configuration and built both stages with Java 25. The smoke run confirmed UID 10001, a 256 MiB container memory limit, a bounded heap, a read-only root, an unpublished port, readiness and the SIGTERM shutdown marker. The project container, network and generated image were removed. This checks idle termination and local packaging. Requests in progress, external ingress and overload performance are separate integration cases.
