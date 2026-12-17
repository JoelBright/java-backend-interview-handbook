# E08 — Scheduling, asynchronous and reactive Spring

## 1. Metadata and learning objectives

**Volume E · Spring Framework and Spring Boot · P1 · Java 25 LTS**

- **Background** · B05 on futures and executors, B06 on virtual threads, E03 on proxies and E06 on physical transaction scope.
- **Lab** · [Quote and dispatch project](../../examples/E08-scheduling-asynchronous-and-reactive-spring/) with Boot 3.5.16, Framework 6.2.19, Reactor Core 3.7.19 and Reactor Netty HTTP 1.2.18.
- **Goals** · Predict when work begins, bound outstanding tasks, observe rejection and execution failure separately, choose an HTTP client and test demand and cancellation.

[Mechanics](#4-internal-mechanics) · [Run the lab](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A poller runs every second. Each invocation submits work to an executor and returns immediately. The receiving API usually takes 100 ms but starts taking 10 seconds. The scheduler looks healthy. The queue grows until requests expire before execution.

This failure crosses three different responsibilities. Scheduling controls when a trigger fires. An executor controls admission and where the task runs. A reactive stream controls how data and demand pass between a publisher and a subscriber. An HTTP client also has its own connection and timeout budgets. None automatically sets safe limits for the others.

**Interview opening.** “I would measure trigger lag, queue wait, downstream latency and outstanding operations separately. Then I would decide where excess work should wait, be rejected or be durably recorded.”

## 3. Fundamentals

### Choose by execution contract

| Mechanism | What starts the work? | How is completion observed? |
|---|---|---|
| Ordinary synchronous method | Caller invokes it | Return or thrown exception |
| `@Async` through a Spring proxy | Invocation submits a task | Future completion, or a configured handler for void failures |
| `@Scheduled` imperative method | Scheduler reaches a trigger | Scheduler observes method return or exception |
| Cold `Mono<T>` | A subscription activates the source | Zero or one value and completion, or an error |
| `Flux<T>` | Depends on source and subscription model | Zero or more values followed by termination, or an ongoing stream |
| RestClient | A terminal response operation executes the request | Result or exception on the calling thread |
| WebClient | Typically subscription to the response publisher | Signals can be composed without waiting on the calling thread |

“Async” does not guarantee a particular thread. The executor can run synchronously, reject, or execute on a worker. Reactor operators can run synchronously unless an asynchronous source or scheduler boundary changes execution. A `Mono` is a description of a result protocol, not a request for a new thread.

### Three scheduling models

| Trigger | Schedule basis | Typical use | Failure to anticipate |
|---|---|---|---|
| Fixed delay | Completion to next start | Poll only after finishing the last operation | A fast submission can hide slow downstream execution |
| Fixed rate | Target cadence of starts | Periodic sampling | A late task may lead to closely spaced catch-up executions |
| Cron | Calendar and zone | Business-day processing | Daylight-saving gaps, repeated local times and replica duplication |

Spring cron expressions have six fields beginning with seconds. For example, `0 0 9 * * MON-FRI` denotes 09:00 on weekdays in the chosen zone. Set a business zone explicitly. Define what happens after downtime and whether a missed run needs recovery. A local Spring scheduler does not persist a distributed job history.

A single periodic task on a conventional scheduled thread pool does not overlap its own executions just because its fixed-rate interval elapsed. Separate triggers, multiple bean instances, replicas or an asynchronous handoff can still produce overlap. The lab uses an explicit one-thread `ThreadPoolTaskScheduler`. Do not generalize that arrangement to every scheduling backend.

### Demand is a protocol

Reactive Streams gives the subscriber a Subscription. A positive `request(n)` adds demand. For a compliant source, delivered `onNext` signals cannot exceed outstanding demand. Terminal signals are not counted as values. Cancellation asks upstream to stop and release resources. Work already in flight can race with cancellation.

Operators can reshape demand. A buffer requesting ten values per output, an asynchronous boundary with prefetch or a flatMap managing inner subscriptions can each ask upstream for more than the final subscriber requested. A hot event producer may need an explicit buffer, drop, latest-value or failure policy. Dropping stale screen refreshes may be acceptable. Dropping financial commands generally requires a different design.

## 4. Internal mechanics

### Trace an asynchronous submission

```mermaid
sequenceDiagram
    participant C as Caller
    participant P as Worker proxy
    participant E as Bounded executor
    participant W as Worker thread
    C->>P: dispatch(work)
    P->>E: submit
    alt accepted
        E-->>C: future through proxy
        E->>W: execute target
        W-->>C: result or exceptional completion
    else capacity exhausted
        E-->>C: TaskRejectedException through proxy
    end
```

The conceptual diagram omits the internal future wrappers. A fast worker can finish before the caller inspects the future. Admission and execution are distinct failure sites. An exception thrown while evaluating a method argument can occur even earlier.

Spring's async infrastructure applies advice to eligible bean calls. The lab uses a named executor so unrelated default-executor choices cannot change the experiment. Calling `this.dispatch(...)` from another method on the same target bypasses the usual proxy interception. A method returning a future can use a completed future inside the worker to satisfy the signature. The caller receives the asynchronous result exposed by the proxy.

With a void return, the submitter has no result handle for a later target exception. Configure `AsyncUncaughtExceptionHandler` and an operational recovery policy if using void. With a future, arrange an owner to observe success and failure. Ignoring the future can leave a failed task invisible to the caller.

### Admission and capacity

For a conventional ThreadPoolExecutor, submissions can create workers up to the core size, then enter the queue. When queueing fails, the executor can grow to the maximum. Once both worker and queue capacity are exhausted, the rejection policy applies. An effectively unbounded queue can prevent the maximum from ever being reached under normal load.

The lab sets core and maximum to one and queue capacity to one. Hold task A on a latch, submit B, then submit C. A consumes the worker. B consumes the queue slot. C is rejected without executing. The policy is observable at the submission site. Running overflow tasks on the caller can instead block an event loop or change transaction context, so choose deliberately.

For a stable system, average in-flight work is approximately arrival rate multiplied by average time in the system. At 40 operations per second and 250 ms per operation, expect about 10 concurrent operations if queueing is negligible. At 2 seconds the same rate requires about 80. This arithmetic illustrates demand, with no guarantee about tail latency or downstream capacity.

### Reactive scheduling and WebFlux

WebFlux can serve HTTP through an event-loop runtime such as Reactor Netty. A small set of threads progresses many connections. Blocking one of those threads can delay unrelated requests assigned to it. Spring MVC can also expose asynchronous return types and use WebClient. Client choice alone does not determine the server runtime.

- `map` transforms one value synchronously. Use it for a cheap transformation.
- `flatMap` subscribes to inner publishers and can interleave results. Specify maximum concurrency when resources are scarce.
- `concatMap` processes inner publishers sequentially, preserving their order.
- `flatMapSequential` allows concurrent subscriptions and emits in source order. Later values may wait for a slow earlier one.
- `subscribeOn` affects subscription and upstream execution. `publishOn` moves subsequent signal handling to a scheduler boundary.
- `Mono.fromCallable(legacy).subscribeOn(Schedulers.boundedElastic())` defers a blocking call and moves it to an appropriate worker. The blocking operation still consumes resources. Apply concurrency limits and library-specific timeouts.

`Mono.just(legacy.call())` evaluates the argument immediately. Applying a scheduler later cannot move work that has already happened. A synchronous JDBC call remains synchronous even if wrapped in a reactive type.

Spring Framework 6.1 and later also support suitable reactive `@Scheduled` methods. Spring obtains the publisher once and schedules repeated subscriptions. Use a deferred publisher for fresh per-run state. Values are discarded. Errors are logged and later subscriptions can proceed. For fixed delay, Spring waits for subscription completion to respect the delay. Keep this separate from the imperative counter in the lab.

### HTTP client choice

RestClient arrived with Framework 6.1 and is supported by Boot 3.2 and later. It offers a synchronous fluent API. WebClient supports reactive composition and streaming. Boot can supply customized builders. The lab explicitly creates both clients and fixes the local base URL to make transport choices visible.

```text
RestClient  -> retrieve -> body(String.class) -> value or thrown response exception
WebClient   -> retrieve -> bodyToMono(...)   -> subscription -> value or error signal
```

The default retrieve paths convert 4xx and 5xx responses to client-specific exceptions. Customize status handling only after defining a domain contract. For example, absence may be a normal cache miss in one endpoint and a failed mandatory lookup in another. An empty successful body is another case. Define how a 204 should be represented before composing it with other publishers.

## 5. Implementation

### Minimal example

Illustrative method on a managed service with asynchronous processing enabled and a named executor. The external call to the proxy is the handoff.

```java
@Async("dispatchPool")
public CompletableFuture<String> normalize(String reference) {
    return CompletableFuture.completedFuture(reference.strip());
}
```

This tiny transformation alone would rarely justify a thread handoff. The full example uses controllable tasks to expose rejection, worker failure and queue state. Its scheduled component increments a counter independently so that scheduler cadence and executor saturation can be tested without racing each other.

### Run the lab

Use Maven on JDK 25 from the repository root.

```shell
mvn -v
mvn -f examples/E08-scheduling-asynchronous-and-reactive-spring/pom.xml clean verify
mvn -f examples/E08-scheduling-asynchronous-and-reactive-spring/pom.xml "-Dtest=DispatchTest#boundedAdmission" test
```

The nine cases use loopback Netty on an ephemeral port. The endpoint returns `quote-7` for ID 7 and HTTP 404 for zero. The test delay is 50 ms, but assertions use bounded waits rather than exact scheduling times. The queue is intentionally tiny for a deterministic experiment. It is not a sizing recommendation.

The JDK transport is explicitly closed. WebClient uses shared Reactor Netty resources. In production reuse configured clients and control transport lifecycle at application scope. The client base is trusted configuration and should never be an unchecked user-supplied URL.

### Complete application and configuration

#### [pom.xml](../../examples/E08-scheduling-asynchronous-and-reactive-spring/pom.xml)

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>
    <parent>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-parent</artifactId>
        <version>3.5.16</version>
        <relativePath/>
    </parent>
    <groupId>handbook</groupId>
    <artifactId>e08-dispatch</artifactId>
    <version>1.0.0</version>
    <properties>
        <java.version>25</java.version>
    </properties>
    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-webflux</artifactId>
        </dependency>
        <dependency>
            <groupId>io.projectreactor</groupId>
            <artifactId>reactor-test</artifactId>
            <scope>test</scope>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
            <exclusions>
                <exclusion>
                    <groupId>org.mockito</groupId>
                    <artifactId>mockito-core</artifactId>
                </exclusion>
                <exclusion>
                    <groupId>org.mockito</groupId>
                    <artifactId>mockito-junit-jupiter</artifactId>
                </exclusion>
            </exclusions>
        </dependency>
    </dependencies>
</project>
```

#### [src/main/java/handbook/dispatch/WorkConfig.java](../../examples/E08-scheduling-asynchronous-and-reactive-spring/src/main/java/handbook/dispatch/WorkConfig.java)

```java
package handbook.dispatch;

import java.util.concurrent.ThreadPoolExecutor;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.*;
import org.springframework.scheduling.concurrent.*;

@Configuration(proxyBeanMethods = false)
@EnableAsync
@EnableScheduling
public class WorkConfig {
    @Bean
    ThreadPoolTaskExecutor dispatchPool() {
        var pool = new ThreadPoolTaskExecutor();
        pool.setThreadNamePrefix("dispatch-");
        pool.setCorePoolSize(1);
        pool.setMaxPoolSize(1);
        pool.setQueueCapacity(1);
        pool.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        pool.setAwaitTerminationSeconds(5);
        return pool;
    }

    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("tick-");
        return scheduler;
    }
}
```

#### [src/main/java/handbook/dispatch/Worker.java](../../examples/E08-scheduling-asynchronous-and-reactive-spring/src/main/java/handbook/dispatch/Worker.java)

```java
package handbook.dispatch;

import java.util.concurrent.CompletableFuture;
import org.springframework.scheduling.annotation.Async;

public class Worker {
    @Async("dispatchPool")
    public CompletableFuture<String> dispatch(Runnable work) {
        work.run();
        return CompletableFuture.completedFuture(Thread.currentThread().getName());
    }
}
```

#### [src/main/java/handbook/dispatch/Poller.java](../../examples/E08-scheduling-asynchronous-and-reactive-spring/src/main/java/handbook/dispatch/Poller.java)

```java
package handbook.dispatch;

import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.scheduling.annotation.Scheduled;

public class Poller {
    private final AtomicInteger ticks = new AtomicInteger();

    @Scheduled(fixedDelayString = "${poll.delay.ms:1000}")
    public void poll() {
        ticks.incrementAndGet();
    }

    public int count() { return ticks.get(); }
}
```

#### [src/main/java/handbook/dispatch/Quotes.java](../../examples/E08-scheduling-asynchronous-and-reactive-spring/src/main/java/handbook/dispatch/Quotes.java)

```java
package handbook.dispatch;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

@RestController
public class Quotes {
    @GetMapping("/quotes/{id}")
    public Mono<String> quote(@PathVariable("id") int id) {
        if (id <= 0) return Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND));
        return Mono.just("quote-" + id);
    }
}
```

#### [src/main/java/handbook/dispatch/QuoteClient.java](../../examples/E08-scheduling-asynchronous-and-reactive-spring/src/main/java/handbook/dispatch/QuoteClient.java)

```java
package handbook.dispatch;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.concurrent.Callable;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.*;
import reactor.core.scheduler.Schedulers;

public class QuoteClient implements AutoCloseable {
    private final HttpClient transport = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2)).proxy(HttpClient.Builder.NO_PROXY).build();
    private final RestClient blocking;
    private final WebClient reactive;

    public QuoteClient(String base) {
        var factory = new JdkClientHttpRequestFactory(transport);
        factory.setReadTimeout(Duration.ofSeconds(4));
        blocking = RestClient.builder().baseUrl(base).requestFactory(factory).build();
        reactive = WebClient.builder().baseUrl(base).build();
    }

    public String read(int id) {
        return blocking.get().uri("/quotes/{id}", id).retrieve().body(String.class);
    }

    public Mono<String> fetch(int id) {
        return reactive.get().uri("/quotes/{id}", id).retrieve().bodyToMono(String.class)
                .timeout(Duration.ofSeconds(5));
    }

    public Flux<String> ordered(Flux<Integer> ids) {
        return ids.flatMapSequential(this::fetch, 2, 1);
    }

    public static Mono<String> adapt(Callable<String> legacy) {
        return Mono.fromCallable(legacy).subscribeOn(Schedulers.boundedElastic());
    }

    @Override
    public void close() { transport.close(); }
}
```

#### [src/test/resources/application.properties](../../examples/E08-scheduling-asynchronous-and-reactive-spring/src/test/resources/application.properties)

```properties
server.address=127.0.0.1
server.port=0
poll.delay.ms=50
```

## 6. Alternatives and trade-offs

| Approach | Suitable workload | Main constraint |
|---|---|---|
| MVC, RestClient and platform threads | Straightforward request and response with blocking libraries | Blocked workers and connection budgets |
| MVC and virtual threads | Many independent blocking I/O operations with compatible libraries | Database slots, remote capacity and memory still require bounds |
| WebFlux and WebClient | Streaming and asynchronous fan-out across nonblocking dependencies | Event-loop discipline, demand, context and cancellation |
| Dedicated bounded executor | A small blocking integration in an otherwise responsive service | Queue delay, saturation and explicit failure handling |
| Local scheduler | Repeated best-effort work tied to application lifetime | Replicas and restarts |
| Durable job store or broker | Work must survive process failure, be retried or audited | At-least-once processing, deduplication and backlog operations |

Java 25 virtual threads reduce the cost of many blocking waits. CPU-heavy work still needs bounded parallelism. Choosing Boot's virtual-thread execution can change auto-configured executor and scheduler behavior. The explicit thread pools in this lab deliberately preserve the admission experiment. Do not apply platform-thread sizing formulas to an unbounded number of virtual tasks. Limit access to each scarce downstream resource.

## 7. Production considerations

### Use one deadline across stages

For an illustrative 800 ms request budget, suppose 200 ms has already elapsed in a queue and 100 ms must remain for final processing. At most 500 ms remains for remote work, including connection acquisition, retries and backoff. Starting a fresh 800 ms timeout on each attempt violates the original deadline.

The lab specifies JDK connect and read timeouts plus a Reactor timeout on a single-value response. They cover different phases. For a Flux, an inter-signal timeout can allow a stream with continuous progress to live much longer than the timeout duration. Configure connection pool acquisition, connect, response and business deadlines deliberately. Timing out the subscriber cannot establish whether the remote system performed a write.

### Limit concurrency across requests

`flatMapSequential(..., 2, 1)` bounds subscriptions within one pipeline. With 100 independent incoming requests, the system may still attempt 200 partner calls. Configure a shared capacity limit, connection pool and bounded wait policy. Keep queues observable and avoid stacking a large servlet queue, executor queue and pending connection queue.

A future timeout or reactive cancellation does not guarantee termination of arbitrary blocking code. Use timeouts at the underlying operation, preserve interruption where supported and release resources in all termination paths. Avoid blocking an event-loop thread while waiting for a semaphore. Use an asynchronous admission mechanism or reject promptly.

### Scheduling, idempotency and recovery

Suppose four replicas poll due invoices. Use a durable work table with a stable operation key. Claim a small set under a short transaction, store an expiry and owner token, then process outside the lock. Update completion only under the current token. A worker can lose a lease after the remote system accepts the request. The downstream operation needs idempotency or reconciliation as well.

A simple local flag can prevent overlapping runs in a single instance. A distributed requirement needs shared coordination. Use a unique key for a business period when a job must create at most one result per day. Define timezone conversion and catch-up after downtime explicitly.

### Context and shutdown

MDC, security context and transaction state have different lifetimes. An executor decorator can capture selected diagnostic context and restore the worker's previous state. Do not copy live JDBC transactions to workers. A reactive pipeline should carry request metadata through Reactor Context where appropriate. Avoid retaining sensitive request objects in queued closures.

During shutdown, stop new scheduling and admission, drain eligible work within a deadline and persist or release remaining claims for recovery. An executor's termination wait does not make its queue durable. Monitor rejected tasks, execution failures, queue age, scheduled start lag, connection acquisition, outstanding requests, cancellations and the age of the oldest unprocessed business item.

## 8. Interview questions and answers

### 1. Does @Async always execute on a different thread?

The call needs to cross the Spring proxy and use an executor that performs an asynchronous handoff. Direct self-invocation can run inline. An executor can also use caller execution under overload. I verify the selected executor and the submission policy before promising a thread boundary.

### 2. Why is a pool stuck at its core size despite a larger maximum?

ThreadPoolExecutor normally offers work to the queue after reaching the core size. If the queue continues to accept tasks, additional workers may never be created. I examine queue capacity, wait time and downstream saturation before raising thread counts.

### 3. How does rejection differ from an exceptional future?

Rejection can happen before the method body runs and before a future is returned. An accepted task can fail later, completing its future exceptionally. Handle both submission and completion. For void methods, configure a handler for target failures and account for admission errors separately.

### 4. Will fixed delay prevent overlapping requests?

It separates completion of the scheduled invocation and the next start. If that invocation only submits to another executor, the underlying operation can still be active at the next tick. The answer depends on which completion the scheduler observes and how many instances run the job.

### 5. When would you use RestClient with Java 25?

For an imperative request path with blocking dependencies, it keeps control flow straightforward. Virtual threads can help when many operations spend time waiting. I would still cap downstream calls and set deadlines. For streaming with backpressure or existing reactive composition I would consider WebClient.

### 6. Why is block dangerous in a WebFlux controller?

It ties up the calling thread while the result may depend on a small pool of event loops. Reactor may explicitly reject blocking operations on designated nonblocking threads. Returning the composed publisher lets the framework manage subscription, cancellation and response completion.

### 7. Does subscribeOn make a JDBC driver nonblocking?

No. It moves the blocking invocation to a scheduler if the work is deferred correctly. The worker remains occupied during the wait. I bound concurrency against available connections and keep a complete imperative transaction inside the scheduled unit when needed.

### 8. How do you preserve ordering while calling a partner concurrently?

Use flatMapSequential with an explicit concurrency bound if responses must appear in input order. A slow first result can hold back later responses and use memory. For strictly sequential effects use concatMap, and for a result set with no ordering requirement consider flatMap.

### 9. What happens when a consumer requests three items?

A compliant source must not deliver more than the available demand. Operators may request upstream in different quantities or buffer data. The lab measures a direct synchronous source. I would inspect additional prefetch and transport boundaries before making an end-to-end memory claim.

### 10. How would you test a timeout reliably?

For a timer-based Reactor operator, build the publisher inside StepVerifier's virtual-time supplier and advance virtual time. Keep a wall-clock guard on verification. For network integration, use a controlled server and real transport deadlines. Virtual time alone cannot prove socket behavior.

## 9. Production scenarios

### A. Every replica sends the same nightly statement

Assume each process starts its own local scheduler. Use the account and statement period as a unique business key, claim work durably and record delivery intent with the generated statement. A leader can reduce duplicate effort, but a failover still needs safe replay. Verify by starting two workers on the same due item and stopping the first after delivery acceptance.

### B. Partner latency rises and the queue consumes the heap

Inspect queue age, active tasks, connection limits and expired requests. Stop accepting work that cannot finish within its deadline. Return an overload response for retryable synchronous work or persist accepted work before acknowledging asynchronous acceptance. Use bounded retries with jitter and stable idempotency keys. Increasing the queue may simply postpone the same failure.

### C. A single legacy lookup slows unrelated reactive routes

Capture thread dumps and identify synchronous calls on event-loop threads. Isolate the blocking function with a deferred callable and a bounded scheduler as a short-term fix. Limit concurrency, set a backend deadline and check other endpoints under representative load. If most dependencies remain blocking, reconsider an imperative architecture.

### D. A downstream stream is faster than clients

Determine whether the source honors demand. For replaceable state updates a latest-value policy may fit. For a financial feed that must be replayed, durably sequence events and let the client resume from an acknowledged position. Bound per-client memory and define a slow-consumer disconnect policy. Verify cancellation releases upstream resources.

## 10. Solved problems

### Problem 1 — Make saturation deterministic

**Input.** One worker, one queued slot, three tasks. Expect the first two to finish and the third to fail at submission.

**Solution.** In `boundedAdmission` the first task signals entry, then waits on a release latch. Only after observing entry does the test submit the second task. The queue is then full and the third submission raises TaskRejectedException. Release the first worker in a finally block even if an assertion fails. Wait for both futures with deadlines and check the thread prefix.

`workerFailure` tests the other path. The accepted task throws and a bounded get reports ExecutionException with the original cause. The test would be misleading if it asserted only that some exception occurred.

### Problem 2 — Verify schedule progress without a timing race

**Input.** A poller has already started when a test receives it. Prove two more invocations occur.

**Solution.** Read the current atomic count and await at least two increments under a wall-clock bound. This avoids assuming the initial count is zero or that the scheduler ticks at an exact instant. The case establishes progress, not absence of overlap, exact timing or distributed uniqueness. Use a controllable clock or explicit trigger model for calendar and daylight-saving rules.

### Problem 3 — Preserve response order and error semantics

**Input.** Fetch IDs 3, 1 and 2 with at most two subscribed lookups for this stream. Also fetch ID 0, which is absent.

**Solution.** `ordered` maps through WebClient with flatMapSequential. The three values arrive as quote-3, quote-1 and quote-2. `errorPaths` checks a synchronous NotFound exception and an asynchronous NotFound signal. A required error should not become a successful empty quote. If partial results are a requirement, map the failure to an explicit per-item result inside each inner publisher.

A finite input of n IDs generates n application requests in the no-retry success case. With one result per inner publisher the number of concurrently active lookups is bounded by the chosen concurrency. Output buffering elsewhere and the size of each response still matter. The test checks order, not peak transport concurrency.

### Problem 4 — Demonstrate demand, deferred work and cancellation

**Input.** Ten source values, initial demand zero. Request two, then one, then cancel. A separate legacy callback should execute only after subscription.

**Solution.** `demandAndCancel` observes zero emissions before demand, then 1 and 2, then 3. It checks the cancellation signal and exact count. This direct source has no buffering operator between observation and downstream demand. `deferBlockingWork` checks both delayed evaluation and worker handoff. `timeoutWithVirtualTime` exercises a non-emitting source with a five-second timeout by advancing six seconds on the virtual clock.

Do not combine the virtual-time test with a real HTTP assertion. Advancing a Reactor scheduler cannot force a remote socket response. The separate `bothClients` test runs over loopback.

### Complete executable tests

#### [src/test/java/handbook/dispatch/DispatchTest.java](../../examples/E08-scheduling-asynchronous-and-reactive-spring/src/test/java/handbook/dispatch/DispatchTest.java)

```java
package handbook.dispatch;

import java.time.Duration;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.*;
import reactor.test.StepVerifier;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;

@SpringBootTest(classes = DispatchTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DispatchTest {
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import({WorkConfig.class, Worker.class, Poller.class, Quotes.class})
    static class Config {}

    @Autowired Worker worker;
    @Autowired Poller poller;
    @LocalServerPort int port;
    private static final Duration LIMIT = Duration.ofSeconds(10);

    private QuoteClient client() {
        return new QuoteClient("http://127.0.0.1:" + port);
    }

    @Test
    void boundedAdmission() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var first = worker.dispatch(() -> {
            entered.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("timeout");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        });
        CompletableFuture<String> queued;
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            queued = worker.dispatch(() -> {});
            assertThat(queued).isNotDone();
            assertThatThrownBy(() -> worker.dispatch(() -> {}))
                    .isInstanceOf(TaskRejectedException.class);
        } finally {
            release.countDown();
        }
        assertThat(first.get(5, TimeUnit.SECONDS)).startsWith("dispatch-");
        assertThat(queued.get(5, TimeUnit.SECONDS)).startsWith("dispatch-");
    }

    @Test
    void workerFailure() {
        var result = worker.dispatch(() -> { throw new IllegalStateException("failed"); });
        assertThatThrownBy(() -> result.get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasRootCauseMessage("failed");
    }

    @Test
    void scheduled() {
        int before = poller.count();
        await().atMost(LIMIT).until(() -> poller.count() >= before + 2);
    }

    @Test
    void bothClients() {
        try (var api = client()) {
            assertThat(api.read(7)).isEqualTo("quote-7");
            StepVerifier.create(api.fetch(7)).expectNext("quote-7")
                    .expectComplete().verify(LIMIT);
        }
    }

    @Test
    void errorPaths() {
        try (var api = client()) {
            assertThatThrownBy(() -> api.read(0)).isInstanceOf(HttpClientErrorException.NotFound.class);
            StepVerifier.create(api.fetch(0)).expectError(WebClientResponseException.NotFound.class)
                    .verify(LIMIT);
        }
    }

    @Test
    void orderedResponses() {
        try (var api = client()) {
            StepVerifier.create(api.ordered(Flux.just(3, 1, 2)))
                    .expectNext("quote-3", "quote-1", "quote-2")
                    .expectComplete().verify(LIMIT);
        }
    }

    @Test
    void demandAndCancel() {
        var produced = new AtomicInteger();
        var cancelled = new AtomicBoolean();
        var feed = Flux.range(1, 10).hide().doOnNext(i -> produced.incrementAndGet())
                .doOnCancel(() -> cancelled.set(true));
        StepVerifier.create(feed, 0)
                .then(() -> assertThat(produced.get()).isZero())
                .thenRequest(2).expectNext(1, 2)
                .thenRequest(1).expectNext(3)
                .thenCancel().verify(LIMIT);
        assertThat(produced.get()).isEqualTo(3);
        assertThat(cancelled.get()).isTrue();
    }

    @Test
    void deferBlockingWork() {
        var caller = Thread.currentThread();
        var started = new AtomicBoolean();
        Mono<String> result = QuoteClient.adapt(() -> {
            started.set(true);
            assertThat(Thread.currentThread()).isNotSameAs(caller);
            return "legacy";
        });
        assertThat(started.get()).isFalse();
        StepVerifier.create(result).expectNext("legacy").expectComplete().verify(LIMIT);
        assertThat(started.get()).isTrue();
    }

    @Test
    void timeoutWithVirtualTime() {
        StepVerifier.withVirtualTime(() -> Mono.never().timeout(Duration.ofSeconds(5)))
                .thenAwait(Duration.ofSeconds(6)).expectError(TimeoutException.class)
                .verify(LIMIT);
    }
}
```


## 11. Quick revision

| Symptom | First check |
|---|---|
| Async method runs inline | Proxy crossing, executor and overflow policy |
| Future never observed | Ownership of completion and exception handling |
| Scheduler looks healthy but backlog grows | Trigger return versus business completion |
| More threads have no effect | Queue admission, CPU or downstream pool |
| Event loop stalls | Blocking work executed before deferral |
| Stream consumes too much memory | Demand reshaping, prefetch, buffered values and global concurrency |
| Timeout followed by a duplicate effect | Unknown remote outcome and idempotency |

**Interview takeaway.** “I separate the trigger, task admission, actual work and result delivery. For each I specify a bound, a failure signal and who owns recovery.”

## 12. References

- Spring Framework [task execution and scheduling](https://docs.spring.io/spring-framework/reference/integration/scheduling.html) and Boot 3.5 [task configuration](https://docs.spring.io/spring-boot/3.5/reference/features/task-execution-and-scheduling.html) explain executors, scheduling and async interception.
- [REST clients](https://docs.spring.io/spring-framework/reference/integration/rest-clients.html), [WebFlux](https://docs.spring.io/spring-framework/reference/web/webflux.html), [WebClient](https://docs.spring.io/spring-framework/reference/web/webflux-webclient.html) and [synchronous use](https://docs.spring.io/spring-framework/reference/web/webflux-webclient/client-synchronous.html) describe the HTTP execution models. [Boot REST services](https://docs.spring.io/spring-boot/3.5/reference/io/rest-client.html) covers configured builders.
- Reactor [subscription and demand](https://projectreactor.io/docs/core/release/reference/coreFeatures/simple-ways-to-create-a-flux-or-mono-and-subscribe-to-it.html) and [FAQ on blocking wrappers](https://projectreactor.io/docs/core/release/reference/faq.html) explain operator behavior and scheduler choice.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · E07 — Spring Security](E07-spring-security.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**E08 generated.** Next is [E09 — Configuration and production readiness](E09-configuration-and-production-readiness.md) (P0).

**Verification.** Maven 3.9.9 clean verify on Temurin 25.0.5.1+2 passed nine tests without failures, errors or skips. Both clients contacted embedded Netty over loopback. The scheduler and bounded executor ran locally. Virtual time was used only for the reactive timer case. The multi-replica designs and capacity estimates are illustrative.
