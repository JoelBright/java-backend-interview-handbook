# E04 — Spring MVC and REST APIs

## 1. Metadata and learning objectives

**Volume E · Spring Framework and Spring Boot · P0 · Java 25 LTS**

- **Background** · E01 on bean wiring, E02 on servlet startup and E03 on proxy boundaries. Basic HTTP and JSON familiarity will help.
- **Lab** · [Order API](../../examples/E04-spring-mvc-and-rest-apis/) using Spring Boot 3.5.16, Spring Framework 6.2.19, embedded Tomcat 10.1.55, Jakarta Validation, Jackson and JUnit Jupiter.
- **Goals** · Locate a failure along the MVC request path, choose a stable HTTP contract, separate conversion from validation, implement cursor pagination and prove error semantics with real HTTP requests.

[Request flow](#4-internal-mechanics) · [Run the API](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

An order client reports three failed submissions. All three contain exactly the same bytes.

```json
{"reference":"PO-7","quantity":0}
```

| Request headers | Response in this API | How far did it get? |
|---|---|---|
| `Content-Type: text/plain`, `Accept: */*` | 415 | Mapping rejected the request media type |
| `Content-Type: application/json`, `Accept: application/xml` | 406 | The mapping offers JSON only |
| `Content-Type: application/json`, `Accept: */*` | 400 | JSON became a request object, then quantity validation failed |

These are predictions from the contract. The lab isolates each failure using separate requests. A breakpoint in the controller body misses all three.

Spring MVC is the servlet-based web framework that maps requests to handlers and translates between HTTP representations and Java values. REST design adds a separate set of decisions about resources, identifiers, representations, methods, caching and failure semantics. Interviewers often change one header or introduce a retry to see whether an answer explains both layers.

**Mental model** · Follow the request from routing to conversion to validation to business work to response writing. Find the last stage that definitely ran. A failure while writing the response can occur after a successful write to the database.

## 3. Fundamentals

### Start with the resource contract

An order has a server-assigned ID, a unique client reference and a quantity. The client creates an order by posting to the collection. It can follow the returned location or page through the collection. The lab runs at the server root.

| Operation | Success | Selected failures |
|---|---|---|
| `POST /orders` with JSON | 201, `Location: /orders/1` and an order | 400 invalid input, 409 duplicate reference, 415 unsupported input |
| `GET /orders/1` | 200 with an order | 400 invalid ID, 404 absent order |
| `GET /orders?after=0&limit=10` | 200 with `items` and `nextAfter` | 400 for negative cursor or limit outside 1–50 |
| `DELETE /orders` | Unsupported | 405 with `Allow` for supported methods |

The location is a URI reference. A client resolves it against the request URI. An empty collection is a successful query with an empty array. A missing individual resource has a different contract.

### Method semantics under retries

| Method | Safe? | Idempotent by HTTP semantics? | Design implication |
|---|---|---|---|
| GET, HEAD | Yes | Yes | Read state. HEAD omits response content. Crawlers and prefetchers may issue reads. |
| POST | No | No | Process a submission. Specify a deduplication contract for retries. |
| PUT | No | Yes | Create or replace state at a known URI. Define the handling of omitted fields. |
| PATCH | No | No general guarantee | Define the patch format. Assigning a value and incrementing it have different replay behavior. |
| DELETE | No | Yes | Removing a resource twice can produce 204 and then 404 with the same final state. |
| OPTIONS | Yes | Yes | Discover communication options. Browser preflight is one use. |

Safe concerns the operation requested by the caller. Access logging can still happen. Idempotence concerns the intended effect of repeated identical requests. Status codes, timestamps and logs can differ.

Use 200 for a successful representation, 201 for creation, 202 for accepted work whose outcome is pending and 204 for success without content. With 202, give clients a way to learn the outcome. With 204, omit the JSON body. A 401 challenges an unauthenticated caller with `WWW-Authenticate`. A 403 indicates refusal. Apply a consistent disclosure policy when resource existence is sensitive.

A 409 describes a conflict with current state. A failed `If-Match` precondition normally produces 412. Some APIs use 422 for content they understand but cannot process. This lab chooses 400 for MVC input validation. Document the choice and keep clients independent of human-readable messages.

### Bind each input deliberately

| Source | MVC mechanism | Example |
|---|---|---|
| URI segment | `@PathVariable` | Convert `"17"` to `long` |
| Query or servlet request parameter | `@RequestParam` | Supply a default size and enforce bounds |
| Header | `@RequestHeader` | Read a conditional request validator |
| JSON body | `@RequestBody` | Select a message converter and deserialize one representation |
| Form or query object | `@ModelAttribute` | Bind request values to a dedicated input type |
| Multipart part | `@RequestPart` | Convert a JSON metadata part separately from an uploaded file |

A servlet request body is a stream. Reading it in a logging filter may consume the bytes the converter needs. For form data, use request parameters or form binding. For JSON, model one request body and nest values as needed.

### DTOs and serialization

The input record has no ID or approval state. The returned record adds the ID. This prevents clients from assigning server-owned fields through the input shape. The lab also rejects unknown JSON properties. That catches misspellings and costs forward compatibility when a newer client adds a field. Choose this policy explicitly.

An `Integer` can represent missing or null input. Pair `@NotNull` with numeric constraints because range checks generally permit null. A primitive introduces default-value ambiguity. For nested objects use `@Valid` to cascade and a separate presence constraint if the nested object is mandatory. For PATCH, use an explicit representation that distinguishes omission from clearing a field.

Jackson maps JSON to these records and serializes their components back to JSON. Unknown-field handling and scalar coercion are independent settings. Rejecting extra fields alone does not enforce strict JSON token types. Test your actual mapper for numeric strings, fractions and nulls. Define date offsets, money precision and large numeric IDs explicitly for heterogeneous clients.

## 4. Internal mechanics

### A synchronous request through DispatcherServlet

```mermaid
sequenceDiagram
    participant C as Client
    participant F as Servlet filter
    participant D as DispatcherServlet
    participant M as HandlerMapping
    participant I as Interceptor
    participant A as HandlerAdapter
    participant H as Controller and service
    C->>F: POST /orders
    F->>D: chain.doFilter
    D->>M: find handler and interceptors
    M-->>D: HandlerExecutionChain
    D->>I: preHandle
    D->>A: handle
    A->>A: read JSON and validate DTO
    A->>H: create(input)
    H-->>A: ResponseEntity with Location
    A->>A: write JSON through converter
    A-->>D: response handled
    D->>I: postHandle and afterCompletion
    D-->>F: dispatch returns
    F-->>C: HTTP response
```

This conceptual diagram shows the normal synchronous path. Failure and asynchronous dispatch change which callbacks run.

1. **Container and filters.** Tomcat accepts the request. A filter can wrap the request, add a header, reject it or pass it down the chain. The lab assigns a fresh ID before delegation.
2. **Mapping.** `DispatcherServlet` asks handler mappings for a match. `RequestMappingHandlerMapping` uses registered controller mappings, considering path, verb, parameters, headers, `consumes` and `produces`. A matching path with an unsupported verb can produce 405. A media condition can reject the request before an interceptor runs.
3. **Interception.** The selected chain runs `preHandle` in order. Returning false stops further handler execution. A component that short-circuits must arrange an appropriate response.
4. **Adapter and arguments.** `RequestMappingHandlerAdapter` uses argument resolvers. The conversion service handles simple typed values. The body resolver selects an `HttpMessageConverter` using the target type and media type. Malformed JSON fails before validation.
5. **Validation.** In this controller `@Valid` on the request record produces `MethodArgumentNotValidException` for field violations. Direct constraints on method parameters trigger built-in MVC method validation and can produce `HandlerMethodValidationException`. When both styles appear on a single signature, method validation can cover nested constraints too. Handle both paths.
6. **Business execution.** The controller calls the store. In a larger service, a proxied transactional service can complete its transaction before the web layer writes a single response byte.
7. **Return handling.** `@RestController` combines controller discovery with response-body semantics. A return value handler processes `ResponseEntity` status, headers and content. A converter serializes the representation. A regular MVC view name follows a different route through view resolution.
8. **Completion.** On normal synchronous completion, `postHandle` runs in reverse order and response content may already be written. Use `ResponseBodyAdvice` for supported body transformations before conversion. `afterCompletion` provides cleanup for interceptors whose `preHandle` succeeded. Filters regain control as the chain unwinds.

**Validation boundary from E03.** Spring MVC 6.2 has built-in handler method validation. Class-level `@Validated` can route method validation through a Spring proxy instead. This controller omits it. An immediately following `BindingResult` can let a handler inspect individual binding errors. Without such handling the normal exception path applies. A constraint failure on a server-generated return value is a server fault. Avoid converting every validation exception into a client error.

### Exception resolution and ProblemDetail

A dispatch exception can go through `HandlerExceptionResolver` implementations. Local `@ExceptionHandler` methods are considered before applicable global advice. Other resolvers understand response-status declarations and standard MVC failures. Unresolved failures can reach container error dispatch and Boot's error handling. An exception thrown in a filter before dispatch has no controller invocation to resolve it.

The lab extends `ResponseEntityExceptionHandler` to reuse MVC exception mappings and protocol headers. It customizes 400 responses, adds domain handlers for 404 and 409, and leaves other framework handling intact. A representative response to a duplicate submission follows.

```http
HTTP/1.1 409 Conflict
Content-Type: application/problem+json

{"type":"about:blank","title":"Conflict","status":409,
 "detail":"Duplicate reference","instance":"/orders","code":"duplicate_reference"}
```

RFC 9457 defines the standard members. `type` identifies a problem category. With `about:blank` the category has the meaning of the HTTP status. `title` summarizes it, `detail` describes this occurrence, and `instance` can identify the occurrence. The lab uses a stable extension `code`. Jackson's Spring integration places the extension at the top level. Treat the actual HTTP status as authoritative. Clients should branch on documented identifiers and tolerate new extensions.

A response can already be committed when serialization fails. Sending a second JSON document then corrupts the stream. Record the failure, terminate the response appropriately and let clients reconcile uncertain writes. Even an error response must be representable to the client. Test restrictive `Accept` headers separately.

## 5. Implementation

### Minimal example

Illustrative method inside a `@RestController` with a `GET /ping` mapping. Spring converts the query value, invokes the method and serializes its return value.

```java
@GetMapping("/ping")
Map<String, Integer> ping(@RequestParam("n") int n) {
    return Map.of("n", n);
}
```

`GET /ping?n=7` returns `{"n":7}` with a JSON converter. `n=seven` fails conversion before this method runs. The runnable application below replaces this fragment with an order resource.

### Run the complete lab

From the handbook root, check that Maven and the Java launcher both use JDK 25.

```shell
mvn -v
java -version
mvn -f examples/E04-spring-mvc-and-rest-apis/pom.xml clean verify
java -jar examples/E04-spring-mvc-and-rest-apis/target/e04-orders-1.0.0.jar --server.port=18084
```

The test suite selects an ephemeral port. The manual launch chooses a fixed loopback port for convenience. Use a free port and update the client URL if necessary. In a second PowerShell window, run the following against a fresh process.

```powershell
$base = 'http://127.0.0.1:18084'
$body = @{reference='PO-7'; quantity=2} | ConvertTo-Json
$created = Invoke-WebRequest -Uri "$base/orders" -Method Post -ContentType 'application/json' -Body $body
$created.StatusCode
$created.Content
Invoke-RestMethod -Uri "$base/orders/1"
Invoke-RestMethod -Uri "$base/orders?after=0&limit=1"
```

Expect 201, an order with ID 1 and quantity 2, then the same order and a page with one item and a null cursor. Repeating the POST yields 409. Stop the application with Ctrl+C. Restarting clears all orders. The service is intentionally local and unauthenticated.

### Complete files

The build excludes unused Mockito dependencies. Tests use a JDK HTTP client against Tomcat. The store is an in-memory teaching implementation. All mutation and page copying share the same monitor. The controller enforces the store's input preconditions. If adding other callers, enforce those invariants at the service boundary too.

#### [pom.xml](../../examples/E04-spring-mvc-and-rest-apis/pom.xml)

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
    <artifactId>e04-orders</artifactId>
    <version>1.0.0</version>
    <properties>
        <java.version>25</java.version>
    </properties>
    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-validation</artifactId>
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
    <build>
        <plugins>
            <plugin>
                <groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-maven-plugin</artifactId>
                <configuration>
                    <mainClass>handbook.orders.OrderApplication</mainClass>
                </configuration>
            </plugin>
        </plugins>
    </build>
</project>
```

#### [src/main/resources/application.properties](../../examples/E04-spring-mvc-and-rest-apis/src/main/resources/application.properties)

```properties
server.address=127.0.0.1
server.port=0
spring.jackson.deserialization.fail-on-unknown-properties=true
```

#### [src/main/java/handbook/orders/OrderApplication.java](../../examples/E04-spring-mvc-and-rest-apis/src/main/java/handbook/orders/OrderApplication.java)

```java
package handbook.orders;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class OrderApplication {
    public static void main(String[] args) {
        SpringApplication.run(OrderApplication.class, args);
    }
}
```

#### [src/main/java/handbook/orders/OrderStore.java](../../examples/E04-spring-mvc-and-rest-apis/src/main/java/handbook/orders/OrderStore.java)

```java
package handbook.orders;

import java.util.*;
import org.springframework.stereotype.Service;

@Service
class OrderStore {
    record Order(long id, String reference, int quantity) {}
    record Page(List<Order> items, Long nextAfter) {}
    static class Duplicate extends RuntimeException {}
    static class Missing extends RuntimeException {}

    private final NavigableMap<Long, Order> orders = new TreeMap<>();
    private final Set<String> references = new HashSet<>();
    private long lastId;

    synchronized Order create(String reference, int quantity) {
        if (!references.add(reference)) throw new Duplicate();
        Order order = new Order(++lastId, reference, quantity);
        orders.put(order.id(), order);
        return order;
    }

    synchronized Order get(long id) {
        Order order = orders.get(id);
        if (order == null) throw new Missing();
        return order;
    }

    synchronized Page page(long after, int limit) {
        var iterator = orders.tailMap(after, false).values().iterator();
        var items = new ArrayList<Order>();
        while (items.size() < limit && iterator.hasNext()) {
            items.add(iterator.next());
        }
        Long next = iterator.hasNext() ? items.getLast().id() : null;
        return new Page(List.copyOf(items), next);
    }
}
```

#### [src/main/java/handbook/orders/OrderController.java](../../examples/E04-spring-mvc-and-rest-apis/src/main/java/handbook/orders/OrderController.java)

```java
package handbook.orders;

import java.net.URI;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/orders")
class OrderController {
    record Create(@NotNull @Pattern(regexp = "[A-Z0-9-]{1,32}") String reference,
                  @NotNull @Min(1) @Max(100) Integer quantity) {}

    private final OrderStore store;

    OrderController(OrderStore store) {
        this.store = store;
    }

    @PostMapping(consumes = "application/json", produces = "application/json")
    ResponseEntity<OrderStore.Order> create(@Valid @RequestBody Create input) {
        var order = store.create(input.reference(), input.quantity());
        return ResponseEntity.created(URI.create("/orders/" + order.id())).body(order);
    }

    @GetMapping(value = "/{id}", produces = "application/json")
    OrderStore.Order get(@PathVariable("id") @Positive long id) {
        return store.get(id);
    }

    @GetMapping(produces = "application/json")
    OrderStore.Page list(@RequestParam(name = "after", defaultValue = "0") @Min(0) long after,
                         @RequestParam(name = "limit", defaultValue = "10") @Min(1) @Max(50) int limit) {
        return store.page(after, limit);
    }
}
```

#### [src/main/java/handbook/orders/OrderErrors.java](../../examples/E04-spring-mvc-and-rest-apis/src/main/java/handbook/orders/OrderErrors.java)

```java
package handbook.orders;

import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
class OrderErrors extends ResponseEntityExceptionHandler {
    @ExceptionHandler(OrderStore.Duplicate.class)
    ProblemDetail duplicate() {
        return problem(HttpStatus.CONFLICT, "Duplicate reference", "duplicate_reference");
    }

    @ExceptionHandler(OrderStore.Missing.class)
    ProblemDetail missing() {
        return problem(HttpStatus.NOT_FOUND, "Order unavailable", "order_missing");
    }

    private ProblemDetail problem(HttpStatus status, String detail, String code) {
        var body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setProperty("code", code);
        return body;
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        if (status.value() == 400) {
            String code = switch (ex) {
                case MethodArgumentNotValidException ignored -> "invalid_body";
                case HandlerMethodValidationException ignored -> "invalid_parameter";
                case org.springframework.http.converter.HttpMessageNotReadableException ignored ->
                        "unreadable_body";
                default -> "bad_request";
            };
            body = problem(HttpStatus.BAD_REQUEST, "Check the request values", code);
        }
        return super.handleExceptionInternal(ex, body, headers, status, request);
    }
}
```

#### [src/main/java/handbook/orders/WebHooks.java](../../examples/E04-spring-mvc-and-rest-apis/src/main/java/handbook/orders/WebHooks.java)

```java
package handbook.orders;

import java.io.IOException;
import java.util.UUID;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.context.annotation.*;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.*;

@Configuration(proxyBeanMethods = false)
class WebHooks implements WebMvcConfigurer {
    @Bean
    OncePerRequestFilter requestId() {
        return new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                            FilterChain chain) throws ServletException, IOException {
                response.setHeader("X-Request-Id", UUID.randomUUID().toString());
                chain.doFilter(request, response);
            }
        };
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response,
                                     Object handler) {
                response.setHeader("X-Orders-Handler", "selected");
                return true;
            }
        }).addPathPatterns("/orders", "/orders/**");
    }
}
```

## 6. Alternatives and trade-offs

| Decision | Good fit | Trade-off |
|---|---|---|
| Return a DTO directly | Ordinary 200 reads | Less explicit control over headers and status |
| Return `ResponseEntity` | Creation, conditional responses and cache policy | More transport details in controller code |
| Servlet filter | Early correlation, request wrapping, security filter chain | Handler metadata may be unavailable |
| MVC interceptor | Policy or diagnostics depending on the selected handler | Misses failures before selection and callers outside MVC |
| Service proxy | Transactions or method policies shared by web and non-web callers | Direct self-invocation can bypass advice |
| Offset pagination | Small tables and direct page jumps | Deep offsets and unstable positions during writes |
| Cursor pagination | Large ordered feeds with sequential traversal | Requires a stable order and careful cursor design |
| MockMvc | Fast mapping, advice and JSON contract tests | Does not exercise a real listening socket |
| Random-port tests | Container, filter and HTTP integration | Additional startup cost and explicit state management |

Use Spring Security's filter chain and appropriate service authorization for security boundaries. A path-based interceptor alone can leave gaps if its matching differs from controller mapping. A CORS policy describes browser access. It does not authenticate the caller.

## 7. Production considerations

### Protect invariants beyond one request

- **Identity and access.** Derive tenant identity from authenticated context. Include tenant and ownership predicates in reads, uniqueness constraints and page queries. A valid positive ID confers no permission.
- **Durability.** The example's monitor protects one store instance. For multiple replicas enforce uniqueness in shared storage, for example on `(tenant_id, reference)`. Translate the relevant constraint violation to 409. A preliminary existence check alone races.
- **Transaction scope.** Keep transaction ownership at the application service. Map required data to a DTO while it is available. Serializing managed entities can trigger lazy loading, cycles, accidental field disclosure and N+1 queries.
- **Resource limits.** Bound request bytes at appropriate ingress and server layers, pagination size, JSON complexity and downstream concurrency. Bean validation runs after body parsing, too late to protect against all large requests. A page size limit does not cap total stored data.
- **Observability.** Track low-cardinality route templates, outcome and duration. Put request identifiers in traces or logs. Avoid payloads, credentials and raw IDs in metric labels. The lab's handler header is a test probe to remove from public APIs.
- **Asynchronous dispatch.** A controller can release the initial servlet thread while work continues. Configure timeouts and bounded executors, propagate required context and handle redispatch deliberately. `OncePerRequestFilter` has dispatch-specific behavior. An initial filter return may occur before final response completion.
- **Caching and changes.** Choose cache directives appropriate to the sensitivity of the representation. Define a compatibility policy for optional fields, enum expansion, ordering and error extensions. If negotiated representations differ, account for `Vary` and validator scope.

### Incident checklist

1. Capture method, effective path, media headers, response status and correlation ID without copying sensitive content.
2. Determine whether the gateway, container, filter or handler produced the response. Verify that the expected instance received the request.
3. Check mapping conditions, then converters and validation. An interceptor marker proves selection only.
4. Establish whether the service ran and whether a write committed. Never infer rollback from an HTTP timeout.
5. Reproduce with the same headers using a real HTTP client. Assert status, relevant headers, body and state after the request.

## 8. Interview questions and answers

### 1. How do HandlerMapping and HandlerAdapter divide the work?

The mapping selects a handler and its interceptors using the request. The adapter knows how to invoke that kind of handler. For annotated controllers it resolves arguments, coordinates validation, invokes the method and handles the result. This separation lets the dispatcher support different handler models.

### 2. Why can a POST return 415 even when its JSON is valid?

The server selects a mapping and converter using the declared request media type. A text/plain submission fails this API's JSON consumption condition before parsing. I check Content-Type, consumes and converter availability. Accept controls the desired response representation.

### 3. What distinguishes a conversion error from a constraint violation?

For `abc` in a numeric path, Spring cannot produce a long. For `0`, conversion succeeds and the positive constraint rejects the result. Both yield 400 here. Different problem codes let a client choose between fixing syntax and correcting a value.

### 4. Why use a separate input DTO?

It limits writable fields and decouples the wire format from persistence changes. The create endpoint accepts only a reference and quantity. The service assigns the ID. Authorization and uniqueness still need independent checks.

### 5. Where should a response header be added?

A controller can return `ResponseEntity`. A filter can add a correlation header before delegation even for mapping failures. An interceptor can add handler-specific information in `preHandle`. For response bodies, waiting for `postHandle` can be too late because the converter may already have written the response.

### 6. What happens when two exception handlers could match?

Spring considers local handlers and then applicable advice beans in order. Exception specificity and cause matching matter within those candidates. A broad high-priority handler can hide a more useful mapping elsewhere. I keep domain mappings narrow and test that framework statuses and headers such as Allow survive.

### 7. How does ProblemDetail help an API consumer?

It gives a common error representation across endpoints. Clients can use a documented type or extension code and HTTP status while displaying a safe explanation. Contract tests should check identifiers and content type without depending on the exact wording of a localized title.

### 8. Is a unique order reference enough to make retries transparent?

It can prevent a second insert while leaving the client uncertain about the first result. For replay semantics, scope a key to the caller and operation, compare request fingerprints, define concurrent behavior and retain the original outcome for a documented interval. This lab returns a conflict on reuse.

### 9. How do you avoid lost updates with HTTP?

Return a strong ETag for a versioned representation. Require the client to send it in `If-Match`. Atomically compare the version and write the new state. A stale precondition yields 412. Comparing then updating in separate unprotected steps still permits a race.

### 10. What does a random-port test prove beyond a controller unit test?

It exercises real HTTP parsing, servlet registration, message conversion and advice. A direct method call can only establish the behavior of that Java method and its collaborators. A test transaction on the client thread also cannot roll back server-thread writes automatically. Plan explicit isolation.

## 9. Production scenarios

### A. The mobile client gets 400 while the browser works

Assume both reach the same deployment. Compare sanitized request headers and shapes. A missing quantity, malformed JSON and a new unknown field can share the same status. Inspect the stable error code and reproduce with the affected client version. If a strict unknown-field rule breaks an agreed extensibility contract, restore compatibility at the relevant DTO boundary. Keep server-owned fields outside the input model.

### B. A checkout timeout creates duplicate orders

Assume the service committed before the connection dropped. Reconcile the original order using a caller-scoped identifier. Before accepting automatic retries, atomically record a request key, payload fingerprint and result with the write. A replay with the same payload can return the stored result. Reject changed payloads and define an in-progress response. Coordinate external effects separately, for example with an outbox and idempotent consumers.

### C. Customers see repeated records while scrolling

Assume a feed sorted by creation time descending with many ties. An insertion shifts offset positions. Add an immutable unique tie-breaker and resume strictly after the last tuple in the same ordering. Bind cursors to the tenant, filters and sort configuration. For a reproducible export, capture a suitable snapshot or materialize the export. A cursor alone does not freeze the data.

### D. An endpoint returns 500 after inserting a row

Assume the failure occurs while serializing a lazy relationship. Confirm the commit and inspect the converter failure. Fetch the necessary projection and map to a response DTO inside the service boundary. Add a serialization test with representative related data and a real HTTP test. If headers have already gone out, the client may see a truncated success response. Reconcile before replaying the write.

## 10. Solved problems

The implementations in section 5 and the tests below form the complete solutions. Each problem identifies the path to inspect and the evidence that distinguishes the alternatives.

### Problem 1 — Locate a rejected POST without a controller breakpoint

**Input.** Send a valid order as text/plain, then submit the same reference as JSON. Separately send a JSON object missing both fields.

**Solution.** Set `X-Request-Id` in the filter before delegating. Set `X-Orders-Handler` in the interceptor before argument resolution. The `mediaType` test gets 415 with only the first marker, then 201 on the corrected request. The `invalid` test gets 400 with a handler marker. The controller body was never needed to classify either failure.

**Edge cases.** The mapping can fail on response negotiation too. `negotiation` expects 406 for XML and `method` checks 405 plus Allow. If an upstream proxy strips headers, corroborate with server traces. A missing header alone cannot identify a remote failure.

### Problem 2 — Return a stable error without leaking input

**Input.** Compare a broken JSON document, an empty object, `limit=51`, `id=abc` in a path segment, a missing order and a duplicate reference.

| Failure | Status | Code |
|---|---|---|
| JSON cannot be read | 400 | `unreadable_body` |
| DTO constraints fail | 400 | `invalid_body` |
| Numeric parameter violates bounds | 400 | `invalid_parameter` |
| Path conversion fails | 400 | `bad_request` |
| Unknown order | 404 | `order_missing` |
| Existing reference | 409 | `duplicate_reference` |

**Solution.** The advice switches on the actual exception only for status 400. It creates a safe description, forwards the framework headers and leaves unrelated statuses alone. Domain failures get dedicated handlers. The test helper asserts wire status, problem media type, body status and code. No raw exception message is exposed by these custom responses.

**Edge cases.** The same unreadable code covers an unknown property under this mapper configuration. If the API needs field errors, expose allowlisted field names and stable reason codes. Avoid echoing rejected values. Treat unexpected server exceptions separately and record details internally.

### Problem 3 — Page without skipping the first item of the next page

**Input.** Existing IDs are 4, 7 and 11. Request `after=0&limit=2`. Expect IDs 4 and 7 with cursor 7. The next page must contain 11 with a null cursor.

**Solution.** Seek to the first key strictly greater than the cursor using `tailMap(after, false)`. Consume at most the requested number. Check `hasNext()` to establish whether another item exists. Return the ID of the last delivered item when more remain. Using 11 as the cursor would skip it. The immutable copy prevents later changes to the local list affecting the result.

**Cost.** For n stored items and k returned items the tree seek and iteration take O(log n + k) time with O(k) space for page data. Each call holds the store monitor while copying. The `pages` test creates a marker followed by two orders so earlier tests cannot change its starting position. It exercises a one-item limit, an exact final page and an empty tail. Tests assume sequential execution.

**Database extension, illustrative.** For ascending unique IDs per tenant, use an index on `(tenant_id, id)` and fetch one extra row. Bind parameters through the data access layer.

```sql
SELECT id, reference, quantity
FROM orders
WHERE tenant_id = :tenant AND id > :after
ORDER BY id ASC
LIMIT :limitPlusOne;
```

Discard the extra row from the response and derive the cursor from the last delivered row. A client may see newly appended records on later pages. Validate positive limits before calling the store. With a zero limit the last-item lookup would be invalid on a nonempty tail.

### Complete HTTP tests

#### [src/test/java/handbook/orders/OrderHttpTest.java](../../examples/E04-spring-mvc-and-rest-apis/src/test/java/handbook/orders/OrderHttpTest.java)

```java
package handbook.orders;

import com.fasterxml.jackson.databind.*;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class OrderHttpTest {
    @LocalServerPort int port;
    private final ObjectMapper mapper = new ObjectMapper();

    private HttpResponse<String> send(String method, String path, String type,
                                      String accept, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5))
                .header("Content-Type", type).header("Accept", accept)
                .method(method, HttpRequest.BodyPublishers.ofString(body)).build();
        try (var client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    private HttpResponse<String> get(String path) throws Exception {
        return send("GET", path, "application/json", "*/*", "");
    }

    private HttpResponse<String> post(String body) throws Exception {
        return send("POST", "/orders", "application/json", "*/*", body);
    }

    private JsonNode json(HttpResponse<String> r) throws Exception {
        return mapper.readTree(r.body());
    }

    private void problem(HttpResponse<String> r, int status, String code) throws Exception {
        assertThat(r.statusCode()).isEqualTo(status);
        assertThat(r.headers().firstValue("Content-Type").orElseThrow())
                .startsWith("application/problem+json");
        assertThat(json(r).path("status").asInt()).isEqualTo(status);
        assertThat(json(r).path("code").asText()).isEqualTo(code);
    }

    private String order(String ref) {
        return """
                {"reference":"%s","quantity":2}
                """.formatted(ref);
    }

    @Test
    void roundTrip() throws Exception {
        var r = post(order("R-1"));
        assertThat(r.statusCode()).isEqualTo(201);
        UUID.fromString(r.headers().firstValue("X-Request-Id").orElseThrow());
        assertThat(r.headers().firstValue("X-Orders-Handler")).contains("selected");
        String path = r.headers().firstValue("Location").orElseThrow();
        assertThat(path).isEqualTo("/orders/" + json(r).get("id").asLong());
        var read = get(path);
        assertThat(read.statusCode()).isEqualTo(200);
        assertThat(json(read)).isEqualTo(json(r));
        assertThat(json(read).get("quantity").asInt()).isEqualTo(2);
    }

    @Test
    void duplicate() throws Exception {
        assertThat(post(order("DUP")).statusCode()).isEqualTo(201);
        problem(post(order("DUP")), 409, "duplicate_reference");
    }

    @Test
    void missing() throws Exception {
        problem(get("/orders/999999"), 404, "order_missing");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"reference\":\"BAD\",\"quantity\":0}",
                            "{\"reference\":\"bad\",\"quantity\":1}"})
    void invalid(String body) throws Exception {
        var r = post(body);
        problem(r, 400, "invalid_body");
        assertThat(r.headers().firstValue("X-Orders-Handler")).contains("selected");
    }

    @ParameterizedTest
    @ValueSource(strings = {"{", "{\"reference\":\"A\",\"quantity\":1,\"id\":7}"})
    void unreadable(String body) throws Exception {
        problem(post(body), 400, "unreadable_body");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/orders?limit=0", "/orders?limit=51", "/orders?after=-1", "/orders/0"})
    void bounds(String path) throws Exception {
        problem(get(path), 400, "invalid_parameter");
    }

    @Test
    void conversion() throws Exception {
        problem(get("/orders/abc"), 400, "bad_request");
    }

    @Test
    void mediaType() throws Exception {
        var r = send("POST", "/orders", "text/plain", "*/*", order("MEDIA"));
        assertThat(r.statusCode()).isEqualTo(415);
        assertThat(r.headers().firstValue("X-Request-Id")).isPresent();
        assertThat(r.headers().firstValue("X-Orders-Handler")).isEmpty();
        assertThat(post(order("MEDIA")).statusCode()).isEqualTo(201);
    }

    @Test
    void negotiation() throws Exception {
        assertThat(send("GET", "/orders", "application/json", "application/xml", "")
                .statusCode()).isEqualTo(406);
    }

    @Test
    void method() throws Exception {
        var r = send("DELETE", "/orders", "application/json", "*/*", "");
        assertThat(r.statusCode()).isEqualTo(405);
        assertThat(r.headers().firstValue("Allow").orElseThrow()).contains("GET", "POST");
    }

    @Test
    void pages() throws Exception {
        long start = json(post(order("P-0"))).get("id").asLong();
        var first = json(post(order("P-1")));
        var last = json(post(order("P-2")));
        var page = json(get("/orders?limit=1&after=" + start));
        assertThat(page.get("items").size()).isOne();
        assertThat(page.at("/items/0")).isEqualTo(first);
        assertThat(page.get("nextAfter")).isEqualTo(first.get("id"));
        var end = json(get("/orders?limit=1&after=" + page.get("nextAfter")));
        assertThat(end.at("/items/0")).isEqualTo(last);
        assertThat(end.get("nextAfter").isNull()).isTrue();
        assertThat(json(get("/orders?after=" + last.get("id"))).get("items").size()).isZero();
    }
}
```

## 11. Quick revision

| Observation | Check first |
|---|---|
| 405 | HTTP method and Allow |
| 415 | Content-Type, consumes and input converter |
| 406 | Accept, produces and output converter |
| 400 before invocation | Conversion, JSON parsing, DTO constraints and method parameters |
| 409 after a retry | Original write outcome and uniqueness policy |
| 412 on update | If-Match and current version |
| Missing handler marker | Mapping or earlier layer |
| Truncated response | Response commitment and serialization |
| Repeated page items | Stable ordering, tie-breaker and exclusive cursor |

**Interview takeaway.** “I trace the last successful stage and check the state of the resource separately. A selected handler can still fail binding. A committed order can still fail response delivery. My tests assert the HTTP contract and the business effect.”

## 12. References

- [Spring Boot 3.5 servlet applications](https://docs.spring.io/spring-boot/3.5/reference/web/servlet.html) and [DispatcherServlet](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-servlet.html) cover registration, dispatch and MVC infrastructure.
- [Servlet filters](https://docs.spring.io/spring-framework/reference/web/webmvc/filters.html) and [MVC interception](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-servlet/handlermapping-interceptor.html) explain the two hook points.
- [Request body conversion](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-controller/ann-methods/requestbody.html) and [MVC validation](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-controller/ann-validation.html) describe argument resolution and the two validation paths.
- [Spring MVC error responses](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-ann-rest-exceptions.html) covers ProblemDetail, extension properties and ResponseEntityExceptionHandler.
- [RFC 9110, HTTP semantics](https://www.rfc-editor.org/rfc/rfc9110.html) defines methods, negotiation, preconditions and status codes. [RFC 9457, Problem Details for HTTP APIs](https://www.rfc-editor.org/rfc/rfc9457.html) defines the error representation.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · E03 — AOP and proxies](E03-aop-and-proxies.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**E04 generated.** Next is **E05 — Spring Data JPA and Hibernate** (P0). Use `NEXT` to generate E05 or `READ AND NEXT` to confirm E04 as read and generate E05.

**Verification.** Maven 3.9.9 built and packaged the application on Temurin 25.0.5.1+2 without preview features. All 17 HTTP cases passed against embedded Tomcat on a random loopback port. The manual launch sequence is provided for exploration. The database query, security, conditional updates and distributed retry designs are illustrative. No external service, database or performance test was used.
