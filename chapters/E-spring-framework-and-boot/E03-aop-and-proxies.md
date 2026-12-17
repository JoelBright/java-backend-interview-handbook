# E03 — AOP and proxies

## 1. Metadata and learning objectives

**Volume E · Spring Framework and Spring Boot · P0 · Java 25 LTS**

- **Prerequisites** · E01 on bean references and lifecycle, E02 on conditional configuration, Java interfaces and exception propagation.
- **Lab baseline** · Temurin 25.0.5.1+2, Maven 3.9.9, Boot 3.5.16, Spring AOP 6.2.19, AspectJ Weaver 1.9.25.1 and JUnit Jupiter 5.12.2.
- **Goals** · Trace a method call through its interceptors, choose a proxy strategy, predict missing advice and design a test that detects it even when the business result looks correct.

[Mechanics](#4-internal-mechanics) · [Booking lab](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A booking system starts with four seats. Two customers each book a pair through different entry points. Both receive valid confirmations. Inventory reaches zero. The reservation dashboard records just one operation. Where did the other one go?

Aspect-oriented programming (AOP) lets us define behavior such as timing or authorization once and select the operations to which it applies. Spring AOP usually hands callers a **proxy**, an object that can run extra behavior before forwarding a call to the business object. A method can execute successfully without ever passing through that proxy.

In an interview, draw the caller and the object it holds. Then answer three questions.

1. Did the caller enter a proxy that exposes this operation?
2. Which rules matched this particular method and invocation?
3. Which interceptors actually continued down the chain, and what result or failure traveled back?

These questions explain missing measurements, ineffective transaction settings and authorization gaps with the same call graph. The booking lab isolates each path in a fresh context so the starting inventory is always four.

## 3. Fundamentals

### One operation, several roles

| Term | Meaning in the booking service |
|---|---|
| Cross-cutting concern | Recording outcomes consistently across operations |
| Target | The `Inventory` instance holding the available seat count |
| Proxy | The object injected as `Seats` that routes calls to the target |
| Join point | A method execution Spring AOP can intercept, such as `reserve(2)` |
| Pointcut | The predicate selecting `Seats.reserve(int)` |
| Advice | Code that records entry, outcome and exit |
| Aspect | `ReservationTrace`, grouping the selection rule and behavior |
| Advisor | Spring's pairing of advice with its applicability rule, typically a pointcut |
| Weaving | Linking aspects with application code. AspectJ can modify bytecode at compile or load time. The lab uses runtime proxies. |

An annotation declares metadata. Some infrastructure must discover it and arrange execution. For instance, `@Aspect` describes an aspect, and the lab registers it through `@Bean`. The AspectJ library supplies expression support here. No weaving agent is installed by the lab.

### Select the narrowest advice that can do the job

| Advice | When it runs | Important limit |
|---|---|---|
| `@Before` | Before downstream work | Can throw to stop the call. An ordinary return lets it continue. |
| `@AfterReturning` | After normal return | Can inspect a compatible result. Its own return does not replace that result. |
| `@AfterThrowing` | When a matching exception escapes downstream | Observes failures of the selected type. It cannot see a failure already turned into a normal result downstream. |
| `@After` | On the way out, like `finally` | Good for cleanup. Throwing here can mask an earlier failure. |
| `@Around` | Wraps downstream execution | Controls arguments, continuation, result and failure. Each of these is a responsibility. |

For a transparent timer, capture a monotonic timestamp in a local variable, call `proceed()` once and record elapsed time in `finally`. A cache hit may deliberately call it zero times. A retry may call it multiple times. Each continuation can repeat downstream side effects.

### Read a pointcut aloud

These expressions are illustrative except for the first, which the tests execute.

| Expression | Selection |
|---|---|
| `execution(int handbook.booking.Seats.reserve(int))` | Exactly the named contract with a primitive `int` result and one `int` parameter |
| `execution(public * handbook.booking..*.*(..))` | Public methods throughout the package tree, potentially including infrastructure |
| `within(handbook.booking..*)` | Methods declared within matching types |
| `@annotation(handbook.booking.Measured)` | Methods carrying the example runtime annotation |
| `bean(inventory)` | Spring's bean-name restriction, useful when two beans share a type |
| `args(java.io.Serializable)` | A single argument matching the runtime type constraint |

`execution` can constrain declared parameter types. A method declared with `Object` and called with a string illustrates why `args` may give a different answer. Combine rules with `&&`, `||` and `!`. Prefer a stable package or contract restriction before a runtime predicate. A matching expression cannot create a missing proxy crossing.

In Spring pointcuts, `this` denotes the proxy and `target` the underlying object. A JDK proxy for `Seats` can satisfy `target(handbook.booking.Inventory)` while failing `this(handbook.booking.Inventory)`. Spring proxy AOP supports method execution. Field writes, constructor calls and arbitrary call sites require another mechanism.

## 4. Internal mechanics

### From bean definition to call

1. Boot sees the AOP dependencies. In this lab, `AopAutoConfiguration` activates proxy infrastructure unless disabled. A plain Spring application can register `@EnableAspectJAutoProxy` explicitly.
2. During bean creation an auto-proxy creator, a bean post-processor, finds applicable advisors. In the normal singleton path it can wrap an initialized target before publishing the reference. Calls made during construction or initialization are a poor place to depend on that wrapper.
3. The container supplies the published `Seats` reference to `PairBooking`. The record holds it just like any other Java reference.
4. At invocation the proxy obtains the interceptor chain for the method and target class. Static matching can be cached. Runtime matchers may still examine arguments per invocation.
5. Each interceptor can delegate to the next. At the end Spring invokes the target. Results and exceptions unwind through the active interceptors in reverse nesting order.

**Conceptual call paths** · The dashed arrows below show returns. Each path starts with a separate inventory.

```mermaid
sequenceDiagram
    participant C as Caller
    participant P as Seats proxy
    participant A as ReservationTrace
    participant T as Inventory
    C->>P: reservePair()
    P->>T: reservePair() has no matching trace
    T->>T: this.reserve(2)
    T-->>P: 2
    P-->>C: 2
    C->>P: reserve(2) via PairBooking
    P->>A: observe
    A->>T: proceed to reserve(2)
    T-->>A: 2
    A-->>P: record return and exit
    P-->>C: 2
```

The self-call is easy to miss because Java lets you omit `this.`. Once execution reaches the target, `reserve(2)` uses that target as the receiver. Even the subclass proxy in this Spring arrangement delegates to a separate target. Changing the proxy setting leaves the inner receiver unchanged.

### Proxy choice on this baseline

| Question | JDK dynamic proxy | Spring CGLIB class proxy |
|---|---|---|
| How is the call intercepted? | Generated implementation dispatches through an `InvocationHandler` | Generated subclass overrides eligible methods |
| What can a client request? | An exposed interface such as `Seats` | Generally the concrete type or its interfaces |
| What about implementation-only methods? | Absent from this interface API | Can be advised if visible and overridable |
| Final implementation class? | Can wrap it through a suitable interface | Cannot subclass it |
| Final implementation method? | An interface call can still be intercepted | Cannot override it |
| Private or static helper? | Outside the instance interface path | Cannot override it |
| Self-invocation? | Bypasses proxy advice | Bypasses proxy advice |

Plain Spring normally prefers JDK proxies when suitable interfaces exist. **Boot 3.5 defaults to class proxies** under its AOP auto-configuration. Set `spring.aop.proxy-target-class=false` to prefer interface proxies. A target without a suitable interface can still require a class proxy. Other configuration can force class proxying. Check the injected object before diagnosing a deployment.

A class proxy may intercept accessible protected or package-visible methods, subject to visibility and the advisor's own rules. A package-private parent method from another package can be inaccessible. A final method on a class proxy may even run against proxy state rather than the initialized target. Avoid relying on that path. Prefer a public operation on a stable contract.

**Java 25 design detail.** Records are final. `PairBooking` is an unadvised record whose dependency is proxied. Widening a class-based pointcut to include that record can break startup. For an advised immutable implementation, consider an ordinary non-sealed interface and JDK proxying. The JDK rejects sealed interfaces as direct dynamic proxy interfaces. Moving a service from Java 21 to 25 does not change a direct self-call into a proxy call.

### Ordering changes the meaning of a measurement

Illustrative nesting for two ordered aspects, with a lower order value taking higher precedence.

```text
Timer (order 10) enters
  Retry (order 20) enters
    attempt 1 fails
    attempt 2 succeeds
  Retry returns
Timer observes one success, including backoff
```

Reverse the nesting and the timer sees two attempts, one failure and one success. Put `@Order` on distinct aspects when precedence matters. Equal precedence leaves relative order unreliable. Inspect framework advisors too. An outer interceptor can suppress a call or translate an exception before another layer observes it.

## 5. Implementation

### Minimal example

The following excerpt assumes an injected `Seats` from the lab and a fresh context for each line.

```java
seats.reserve(2);      // returns 2, trace [enter, return, exit]
seats.reservePair();   // returns 2, trace []
```

The pointcut selects only `reserve(int)`. Adding a second pointcut for `reservePair()` measures that outer operation. It does not make the inner method cross the proxy.

### Runnable booking lab

Open the [Maven project](../../examples/E03-aop-and-proxies/). Run from the repository root with Maven using JDK 25.

```shell
mvn -v
mvn -f examples/E03-aop-and-proxies/pom.xml clean verify
mvn -f examples/E03-aop-and-proxies/pom.xml "-Dtest=BookingTest#selfCall" test
```

The full build runs ten cases. The focused command runs two. Maven reports test counts. The trace values below are assertions in memory. This is a test-driven library with no server, database or executable main class.

| Fresh context | Returned value or failure | Recorded events |
|---|---|---|
| `seats.reserve(1)` then `remaining()` | 3, 3 | enter, return, exit |
| `seats.reservePair()` | 2 | empty |
| `pairs.book()` | 2 | enter, return, exit |
| `reserve(0)`, `reserve(4)`, `reserve(1)` | invalid count, 0, sold out | throw, return, throw, each surrounded by enter and exit |
| AOP disabled, `reserve(2)` | 2 | empty |

### Complete build and application files

The first implementation deliberately keeps the broken route for comparison. In production, retire `reservePair()` once consumers use `PairBooking.book()`. The record delegates one atomic reservation of two seats, avoiding partial success from two independent one-seat calls.

#### [pom.xml](../../examples/E03-aop-and-proxies/pom.xml)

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
    <artifactId>e03-aop</artifactId>
    <version>1.0.0</version>
    <properties>
        <java.version>25</java.version>
    </properties>
    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-aop</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>
</project>
```

#### [src/main/java/handbook/booking/Seats.java](../../examples/E03-aop-and-proxies/src/main/java/handbook/booking/Seats.java)

```java
package handbook.booking;

public interface Seats {
    int reserve(int count);
    int reservePair();
    int remaining();
}
```

#### [src/main/java/handbook/booking/Inventory.java](../../examples/E03-aop-and-proxies/src/main/java/handbook/booking/Inventory.java)

```java
package handbook.booking;

public class Inventory implements Seats {
    private int available = 4;

    @Override
    public synchronized int reserve(int count) {
        if (count <= 0) throw new IllegalArgumentException("invalid count");
        if (count > available) throw new IllegalStateException("sold out");
        available -= count;
        return available;
    }

    @Override
    public int reservePair() {
        return reserve(2);
    }

    @Override
    public synchronized int remaining() {
        return available;
    }
}
```

#### [src/main/java/handbook/booking/PairBooking.java](../../examples/E03-aop-and-proxies/src/main/java/handbook/booking/PairBooking.java)

```java
package handbook.booking;

public record PairBooking(Seats seats) {
    public int book() {
        return seats.reserve(2);
    }
}
```

#### [src/main/java/handbook/booking/ReservationTrace.java](../../examples/E03-aop-and-proxies/src/main/java/handbook/booking/ReservationTrace.java)

```java
package handbook.booking;

import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;

@Aspect
public class ReservationTrace {
    private final ConcurrentLinkedQueue<String> events = new ConcurrentLinkedQueue<>();

    @Pointcut("execution(int handbook.booking.Seats.reserve(int))")
    public void reservation() {}

    @Around("reservation()")
    public Object observe(ProceedingJoinPoint call) throws Throwable {
        events.add("enter");
        try {
            Object result = call.proceed();
            events.add("return");
            return result;
        } catch (Throwable failure) {
            events.add("throw");
            throw failure;
        } finally {
            events.add("exit");
        }
    }

    public List<String> snapshot() {
        return List.copyOf(events);
    }
}
```

#### [src/main/java/handbook/booking/BookingConfig.java](../../examples/E03-aop-and-proxies/src/main/java/handbook/booking/BookingConfig.java)

```java
package handbook.booking;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class BookingConfig {
    @Bean
    Inventory inventory() {
        return new Inventory();
    }

    @Bean
    PairBooking pairs(Seats seats) {
        return new PairBooking(seats);
    }

    @Bean
    ReservationTrace trace() {
        return new ReservationTrace();
    }
}
```

`proxyBeanMethods=false` disables interception of direct calls between configuration factory methods. The AOP proxy around `Inventory` is a separate decision. Factory method parameters let Spring supply the published dependency without direct factory calls.

The synchronized check and decrement share one target monitor. A thread can still enter the trace before it acquires that monitor. The event queue is safe for concurrent additions, but events from different calls can interleave. Exact event order in these tests assumes sequential calls. The queue grows indefinitely and belongs only in this small lab.

## 6. Alternatives and trade-offs

| Approach | Choose when | Cost or boundary |
|---|---|---|
| Explicit wrapper or decorator | A small number of contracts need obvious behavior | Forwarding methods add maintenance. Calls made inside the delegate can bypass the wrapper. |
| Spring proxy aspect | Many managed services share a stable rule | Selection and order are less visible at the call site. Test representative callers. |
| Dedicated collaborator | An operation has its own policy or transaction boundary | Adds a dependency. Keep the operation cohesive and remove bypass routes. |
| Programmatic transaction template | A local block needs tightly scoped transaction control | Clear scope, with Spring transaction code in the application layer |
| Servlet filter or MVC interceptor | The unit of interest is an HTTP request or handler | A scheduled job or message consumer never reaches that web hook |
| AspectJ weaving | The requirement includes internal executions or field access | More build, instrumentation and debugging work. Verify packaging and Java compatibility. |

Self-injection can route a call through a proxy but introduces a dependency cycle and complicates initialization. `AopContext.currentProxy()` requires proxy exposure and a suitable active invocation on the calling thread. It couples domain code to Spring and makes plain unit tests harder. Extract the boundary first unless there is a concrete reason to retain the existing shape.

## 7. Production considerations

### Name the outcome precisely

- **Logging and metrics.** Use a bounded operation name, outcome and elapsed time. Avoid raw method arguments, tokens, customer identifiers and free-form exception messages. Measure telemetry overhead under representative load. The lab's queue, allocations and snapshots would distort a proxy benchmark.
- **Security.** For method authorization, enable Spring Security method security and apply the policy at every supported entry boundary. Test denied access through HTTP, jobs and messaging where applicable. A denial should leave inventory unchanged. A trace proves only that an observer ran.
- **Transactions.** In proxy mode, an inner self-call declaring `REQUIRES_NEW` cannot start the requested transaction through that annotation. Work can still participate in an existing outer transaction. Extract a collaborator if independent commit is required. Check connection capacity and failure semantics first.
- **Commit versus return.** If tracing runs inside a transaction interceptor, the method can return before commit fails. An outer observer sees a commit failure only when that interceptor owns the commit. For durable business events, persist the event in the same transaction and handle delivery separately.
- **Concurrency and scale.** Singleton advice may serve many callers. Keep start times local. One JVM monitor cannot coordinate inventory across replicas. A shared store can perform a conditional decrement with a positive count and sufficient stock, then check the affected row count.
- **Asynchronous work.** Returning a future can indicate successful submission while the work later fails. Capture completion separately and preserve the original outcome. Reactive work may start on subscription. Measure the lifecycle that matches the service promise.

### Diagnostic sequence

1. Reproduce the failing entry point. Record the injected reference's type, `AopUtils.isAopProxy` and `AopUtils.getTargetClass` in a controlled test.
2. If the proxy is absent, check for manual construction, the active configuration, aspect bean registration and eligibility. Boot's condition report helps explain infrastructure activation.
3. If present, inspect the exposed contract and pointcut. For a non-opaque Spring proxy exposing `Advised`, `getAdvisors()` shows configured advisors. Presence alone does not prove a method match.
4. Draw each receiver, including implicit `this`. Check for private, final or inaccessible methods. Compare a direct external call and the actual failing route.
5. Verify continuation count, order, exception propagation and the final persistent effect. Keep a regression test for the original caller.

## 8. Interview questions and answers

### 1. Why use AOP when a utility method could log every call?

A utility still relies on each caller remembering the policy. A pointcut can apply one consistent policy across managed entry points. For a business decision such as how many seats to allocate, explicit domain code is easier to review. I use AOP for behavior whose applicability I can specify and test independently.

### 2. Does implementing an interface guarantee a JDK proxy?

No. Boot 3.5 defaults to class proxying in its AOP configuration. With interface preference enabled, a suitable interface allows a JDK proxy. I verify the actual injected reference because other infrastructure can influence proxy selection.

### 3. Can Spring advise a final method?

A subclass cannot override a final method. A JDK proxy can intercept a call made through its interface before delegating to a final implementation method. The decisive detail is where interception occurs.

### 4. Why can an aspect exist in the context yet never execute?

The bean might be unmanaged at the call site, the method might fall outside the pointcut, or a preceding interceptor might short-circuit. An internal call can bypass the proxy entirely. I first prove an external positive case and then compare its receiver with the failing path.

### 5. What is the difference between a pointcut and advice?

The pointcut decides which execution qualifies. Advice decides what happens there. In the lab the expression selects only the integer reservation method. The around advice records entry and outcome. I can change the recorded fields without changing which methods qualify.

### 6. What does `proceed()` actually call?

It continues the remaining chain. Another interceptor may respond from a cache or reject access before the target runs. Calling it twice can repeat a write. A transparent observer delegates once and preserves the result or thrown failure.

### 7. Does a successful `@AfterReturning` callback prove a row committed?

No. A downstream method may return while an enclosing transaction is still open. Even the outer service might have joined a transaction owned by its caller. Verify durable state after completion or arrange explicit transaction synchronization when a post-commit action is appropriate.

### 8. Will making the inner method public fix self-invocation?

Visibility can make an operation eligible for interception. The receiver still has to be a proxy. Moving the operation to an injected collaborator creates that crossing and gives the operation an explicit owner.

### 9. How would you test an authorization aspect?

Use a managed bean with the real authorization infrastructure. Exercise allowed and denied identities through each supported caller. Assert the denial and absence of writes, including via a batch path. A mock of the protected service can remove the very proxy under test.

### 10. How would you decide whether proxy overhead matters?

Compare the same operation through a direct target, a minimal interceptor and the full telemetry stack. Control warmup, concurrency and allocation, then measure end-to-end latency under realistic I/O. A synchronous log sink or a high-cardinality metric may dominate the dispatch cost. I would report measurements for that workload.

## 9. Production scenarios

### A. The batch booking path has no authorization failures

**Assumption.** A web handler calls a protected operation externally. A nightly import calls it on the same target. The import still requires authorization.

**Response.** Pause the affected entry point if policy enforcement is uncertain. Trace a denied identity through both paths. Move the protected write to a shared, separately injected service and give the job an explicit least-privileged identity. If batch policy differs, expose a separate authorized operation. Verify both denied paths leave state unchanged and review earlier writes.

### B. An audit row vanishes after a failed payment

**Assumption.** A transactional payment service internally invokes an audit method marked `REQUIRES_NEW` and then rolls back.

**Response.** The inner method may have written in the outer transaction. If the audit must survive, invoke a separate transactional writer through its proxy and test the row from a fresh transaction after rollback. Avoid a foreign key to an uncommitted payment row. Define whether audit failure should stop processing. If the event represents only committed payments, store it atomically with the payment instead.

### C. The dashboard shows two failures for one successful request

**Assumption.** The first two attempts time out and the third succeeds. The timer runs inside retry advice.

**Response.** Keep distinct request and attempt measurements. Wrap the retry policy for the final outcome and measure each dependency attempt inside it. Correlate through traces. A timeout can hide an accepted remote write, so require idempotency or reconcile the previous outcome before replaying a charge.

### D. A release fails after introducing immutable service records

**Assumption.** A broad timing pointcut now selects a record under Boot's class proxy default.

**Response.** Reproduce startup with the production pointcut and inspect the root cause for a subclassing failure. Narrow selection if the record is a value object. If it owns an advised operation, move that operation to a proxyable service or expose a suitable interface with interface-based proxying. Check concrete-type injections across the application before changing a global setting. Restore the known working configuration if startup remains blocked.

## 10. Solved problems

The following solutions share the complete production-side listings in section 5 and the executable test file below. Each case creates its own application context.

### Problem 1 — Find the missing trace

**Input and expected output.** Four seats, one pair requested, two seats left, one successful trace. The original `reservePair()` returns two but records nothing.

**Solution.** Follow `selfCall` and `collaborator` below. In the first path the outer method is unmatched and the selected inner call stays on the target. In the second, `PairBooking.book()` sends `reserve(2)` to its injected proxy. One continuation decrements inventory once. Check the remaining count and the exact three events. Keep the original case as a negative control while migrating callers.

**Edge case.** If the outer method is also traced later, a nonempty queue could hide the original defect. Include operation names in the test probe when multiple methods are selected.

### Problem 2 — Remove an implementation-type dependency

**Input and expected output.** A consumer expects `Inventory`. A deployment selects interface proxies. The consumer must work in both modes.

**Solution.** Declare the dependency as `Seats`, as in the factory for `PairBooking`. The `externalCall` test checks that only the subclass proxy is an `Inventory` and that both can reserve one seat. `remaining()` checks the business effect without adding an event. `bootDefaultUsesSubclass` also guards the unset-property case.

**Edge case.** An implementation-only method cannot be recovered by casting the JDK proxy. Add a meaningful operation to a contract or split out a separate capability. Unwrapping a target in application code would bypass its advisors.

### Problem 3 — Preserve failures and prevent double execution

**Input and expected output.** Starting at four, request zero, four and one. Expect rejection, zero remaining and rejection. The trace must show two exceptional exits around one successful exit.

**Solution.** `ReservationTrace.observe` calls `proceed()` exactly once, records and rethrows the same failure, and records exit in `finally`. `failures` checks exception types and messages, inventory and event order. A second continuation on the four-seat request would encounter exhausted inventory. `disabledControl` distinguishes missing AOP infrastructure from an ordinary reservation failure.

**Limits and cost.** A negative count follows the same guard as zero. Checking before subtracting prevents a rejected request from mutating state. The arithmetic is constant time. Each observed call appends three events, so retained space and snapshot time grow linearly with the number of calls. A production telemetry sink needs a bounded failure strategy so a diagnostic write cannot replace the business exception.

### Complete executable tests

#### [src/test/java/handbook/booking/BookingTest.java](../../examples/E03-aop-and-proxies/src/test/java/handbook/booking/BookingTest.java)

```java
package handbook.booking;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.support.AopUtils;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.*;

class BookingTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AopAutoConfiguration.class))
            .withUserConfiguration(BookingConfig.class);

    private ApplicationContextRunner mode(boolean subclass) {
        return runner.withPropertyValues("spring.aop.proxy-target-class=" + subclass);
    }

    @Test
    void bootDefaultUsesSubclass() {
        runner.run(ctx -> assertThat(AopUtils.isCglibProxy(ctx.getBean(Seats.class))).isTrue());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void externalCall(boolean subclass) {
        mode(subclass).run(ctx -> {
            Seats seats = ctx.getBean(Seats.class);
            assertThat(AopUtils.isJdkDynamicProxy(seats)).isEqualTo(!subclass);
            assertThat(AopUtils.isCglibProxy(seats)).isEqualTo(subclass);
            assertThat(seats instanceof Inventory).isEqualTo(subclass);
            assertThat(seats.reserve(1)).isEqualTo(3);
            assertThat(seats.remaining()).isEqualTo(3);
            assertThat(ctx.getBean(ReservationTrace.class).snapshot())
                    .containsExactly("enter", "return", "exit");
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void selfCall(boolean subclass) {
        mode(subclass).run(ctx -> {
            assertThat(ctx.getBean(Seats.class).reservePair()).isEqualTo(2);
            assertThat(ctx.getBean(ReservationTrace.class).snapshot()).isEmpty();
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void collaborator(boolean subclass) {
        mode(subclass).run(ctx -> {
            assertThat(ctx.getBean(PairBooking.class).book()).isEqualTo(2);
            assertThat(ctx.getBean(Seats.class).remaining()).isEqualTo(2);
            assertThat(ctx.getBean(ReservationTrace.class).snapshot())
                    .containsExactly("enter", "return", "exit");
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void failures(boolean subclass) {
        mode(subclass).run(ctx -> {
            Seats seats = ctx.getBean(Seats.class);
            assertThatThrownBy(() -> seats.reserve(0))
                    .isInstanceOf(IllegalArgumentException.class).hasMessage("invalid count");
            assertThat(seats.reserve(4)).isZero();
            assertThatThrownBy(() -> seats.reserve(1))
                    .isInstanceOf(IllegalStateException.class).hasMessage("sold out");
            assertThat(seats.remaining()).isZero();
            assertThat(ctx.getBean(ReservationTrace.class).snapshot()).containsExactly(
                    "enter", "throw", "exit", "enter", "return", "exit",
                    "enter", "throw", "exit");
        });
    }

    @Test
    void disabledControl() {
        runner.withPropertyValues("spring.aop.auto=false").run(ctx -> {
            Seats seats = ctx.getBean(Seats.class);
            assertThat(AopUtils.isAopProxy(seats)).isFalse();
            assertThat(seats.reserve(2)).isEqualTo(2);
            assertThat(ctx.getBean(ReservationTrace.class).snapshot()).isEmpty();
        });
    }
}
```

## 11. Quick revision

| Symptom | First check |
|---|---|
| Correct result, missing trace | Receiver of the selected call |
| Concrete injection fails | Exposed interfaces and actual proxy type |
| Subclass generation fails | Final class, record or visibility |
| Failure counted as success | Exception translation, async completion or transaction ownership |
| Duplicate side effect | Continuation count and retry scope |
| Missing inner transaction | Proxy crossing and propagation |

**Interview takeaway.** “I draw the receiver at every call, predict the matching chain and test the observable effect. For booking, I assert both inventory and the trace. For authorization, I prove that a denied caller cannot write. For transactions, I check the state after completion.”

## 12. References

- [Boot 3.5 AOP configuration](https://docs.spring.io/spring-boot/3.5/reference/features/aop.html) explains class proxy defaults and the interface proxy setting.
- Spring Framework [AOP terminology](https://docs.spring.io/spring-framework/reference/core/aop/introduction-defn.html) and [proxying mechanisms](https://docs.spring.io/spring-framework/reference/core/aop/proxying.html) cover proxy selection, method restrictions and self-invocation.
- Spring's [pointcut reference](https://docs.spring.io/spring-framework/reference/core/aop/ataspectj/pointcuts.html) and [advice reference](https://docs.spring.io/spring-framework/reference/core/aop/ataspectj/advice.html) explain matching, continuation and precedence.
- [Java 25 Proxy API](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/lang/reflect/Proxy.html) documents interface restrictions and invocation handlers.
- [Declarative transaction annotations](https://docs.spring.io/spring-framework/reference/data-access/transaction/declarative/annotations.html) and [Spring Security method authorization](https://docs.spring.io/spring-security/reference/6.5/servlet/authorization/method-security.html) describe the infrastructure behind the production examples.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · E02 — Spring Boot internals](E02-spring-boot-internals.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**E03 generated.** Next is **E04 — Spring MVC and REST APIs** (P0). Use `NEXT` to generate E04 or `READ AND NEXT` to confirm E03 as read and generate E04.

**Verification.** Maven compiled and packaged the Java 25 project without preview features. All ten Spring context tests passed, including both proxy strategies, Boot's default and the disabled control. The two self-call cases also passed in isolation. The security, transaction, retry and asynchronous scenarios are design examples. This lab does not exercise those integrations or measure throughput.
