# E01 — Spring IoC and dependency injection

## 1. Metadata and learning objectives

**Volume E · Spring Framework and Spring Boot · P0 · Java 25 LTS**

- **Baseline** · Spring Boot 3.5.16, Spring Framework 6.2.19, JUnit Jupiter 5.12.2, JDK 25 and Maven 3.9.9. The Boot parent manages Spring and test dependency versions.
- **Background** · D01 discusses dependency inversion and D02 covers object lifetimes. The examples here start with a plain Java object and end with a working Boot application.
- **Lab** · [Maven project](../../examples/E01-spring-ioc/pom.xml) with production sources and 12 tests. No server, database, credentials, Lombok or preview features are required.
- **Goals** · Explain container startup, predict which dependency is selected, match object lifetimes to operations and diagnose a failing application context from its exception chain.

[Foundations](#3-fundamentals) · [Resolution and lifecycle](#4-internal-mechanics) · [Runnable lab](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A receipt service sends ordinary messages through email. An urgent SMS sender is introduced. The service now fails during startup because its constructor requires one Sender and the container can supply two. A developer adds @Primary to email. Startup succeeds, but urgent messages also go through email.

The first failure was visible. The second can pass a startup test. Both came from leaving an important question unanswered at the injection point. Does this client need the default sender, a specific role or the entire set of senders?

| Client requirement | Dependency declaration | Expected result in the lab |
|---|---|---|
| Use the default channel | `Sender standard` | Primary email sender |
| Use the urgent channel | `@Qualifier("urgent") Sender urgent` | SMS sender |
| Inspect every channel | `List<Sender> all` | Both email and SMS |
| Create one fresh draft per operation | `ObjectProvider<Draft> drafts` and a prototype definition | A new draft on each getObject call |

**Inversion of control (IoC)** means the application gives an external component responsibility for part of its control flow. Here the container constructs the object graph and coordinates its lifecycle. **Dependency injection (DI)** is how a client receives collaborators from outside. A constructor call in an ordinary main method can perform DI without Spring.

The mental model for this chapter is a graph. Bean definitions describe what can be created. Injection points describe required edges. Candidate resolution chooses the target of an edge. Scope determines which instance is returned. Lifecycle processing determines when it is usable and who cleans it up.

## 3. Fundamentals

### 3.1 What exactly is a bean?

A Spring bean is an object managed by the container. Its Java class may have annotations, or a configuration method may construct an ordinary third-party class. A bean definition is the recipe. An instance is a particular object produced or supplied under that recipe.

| Term | Example | Why it matters |
|---|---|---|
| Bean class or product type | Sender | The type a client can request |
| Bean name | sms | Local identity in the container |
| Qualifier | urgent | A semantic label that narrows eligible candidates |
| Scope | singleton or prototype | How long a particular instance is reused |
| Injection point | ReceiptService constructor parameter | Carries required type, generic metadata and qualifying annotations |
| Exposed reference | A direct object or proxy | What the client actually invokes |

Two beans can implement the same interface and have different names. One definition can have several aliases that resolve to the same bean. A prototype definition can produce several instances. Counting class declarations therefore tells you little about how many instances exist.

Calling `new ReceiptService(...)` directly is valid Java. The resulting object does not automatically receive Spring's injection, lifecycle callbacks or proxy-based behavior. In the lab a manually constructed service starts inactive because the container has not invoked initialize. Plain business objects are easier to unit test when their constructors establish all essential invariants.

### 3.2 BeanFactory versus ApplicationContext

BeanFactory is the core interface for obtaining and inspecting beans. ApplicationContext extends the container capabilities through interfaces including ListableBeanFactory and HierarchicalBeanFactory. A typical application context delegates bean management to an internal configurable bean factory and coordinates the larger application environment.

| Capability | BeanFactory-level view | ApplicationContext-level view |
|---|---|---|
| Lookup | Locate by name or type, inspect scope and obtain providers | Exposes factory capabilities to clients |
| Creation | Concrete factories can resolve dependencies and manage instances | Coordinates refresh, configuration processing and startup |
| Extension points | A bare factory requires deliberate registration and invocation of infrastructure | Detects and coordinates standard factory and bean post-processors during refresh |
| Resources and messages | Outside the basic BeanFactory contract | Resource loading, message resolution, environment and event publication |
| Startup timing | A bare factory can create on demand or explicitly pre-instantiate | Typical refresh pre-instantiates non-lazy singletons |
| Shutdown | Concrete implementations can destroy managed singletons | Configurable contexts expose close and coordinate shutdown |

“BeanFactory is lazy and ApplicationContext is eager” is an unreliable interview answer. The interfaces describe capabilities. The implementation, refresh process, scope, lazy configuration and dependencies determine when a bean is actually created.

**BeanFactory versus FactoryBean.** A FactoryBean is itself a managed factory that produces another object. Looking up its ordinary name normally returns the product. Looking up the name prefixed with `&` retrieves the factory itself. A method annotated @Bean is a separate way to register an object and does not need to implement FactoryBean.

### 3.3 How definitions enter the container

- **Component scanning** discovers eligible classes under configured package roots. @Component is the general stereotype. @Service, @Repository and @Controller are specialized stereotypes that also communicate the component's role.
- **Java configuration** registers objects returned by @Bean methods. This is useful for external libraries, multiple configured instances and explicit construction decisions. The default name is the method name.
- **Explicit registration** through register, @Import or programmatic definitions brings selected types into a context without relying on a broad package scan.
- **Boot auto-configuration** contributes conditional definitions based on the environment, classpath and other beans. E02 follows those decisions in detail.

@SpringBootApplication combines application configuration, auto-configuration and component scanning. Its package is the default starting point for that scan. Placing the application class in `handbook.receipts` finds the service and configuration beneath that package. A sibling package such as `handbook.minimal` is outside that root.

A class present in the JAR need not be registered. A registered class need not be instantiated yet. A created instance need not be the target selected for a particular injection point. Keep these three observations separate while debugging.

### 3.4 Constructor, setter and field injection

| Technique | Good use | Consequence |
|---|---|---|
| Constructor injection | Required dependencies and stable collaborators | Required inputs are visible and can be stored in final fields |
| Setter injection | A genuinely optional collaborator with a meaningful default or supported reconfiguration | Define behavior before the setter runs and whether later mutation is safe |
| Field injection | Existing code or narrowly scoped test infrastructure | Dependencies are less visible to ordinary callers and unavailable inside the constructor |
| Factory method parameters | Explicit assembly in configuration | Dependencies are resolved by the container before the method is invoked |

A single constructor on a Spring-managed component normally needs no @Autowired annotation. With multiple constructors, make the intended injection path explicit. Only one constructor can be marked as required for autowiring. Multiple optional candidates introduce resolution rules that a reader must understand. A focused constructor is easier to reason about.

Constructor injection exposes a coordinator that needs twelve unrelated collaborators. Replacing those parameters with field injection hides the evidence. Inspect whether the class owns several independent workflows or whether some dependencies form a cohesive service.

### 3.5 Scopes and ownership

| Scope | Instance boundary | Typical pitfall |
|---|---|---|
| singleton | One shared instance per bean definition in its owning container | Mutable request data leaks across callers |
| prototype | A new instance for each resolution of that definition | A singleton captures one instance during its own creation |
| request | One per active HTTP request in an appropriate web context | Access from a scheduled task has no active request |
| session | One per HTTP session | Concurrent requests can still reach the same object |
| application | One per ServletContext | Different lifetime from a Spring singleton when contexts share a servlet environment |
| websocket | One per relevant WebSocket session | Work after disconnection has no valid session context |

A singleton can safely hold immutable collaborators, but singleton scope supplies no locking for mutable fields. A prototype can still be shared if its recipient stores it and hands it to several threads. Scope answers when the container supplies another object. Thread safety depends on what the application does with the reference.

### 3.6 Optional, deferred and multiple dependencies

| Declaration | Resolution behavior |
|---|---|
| `Sender` | Require an unambiguous candidate when constructing the client |
| `Optional<Sender>` | Absence can produce Optional.empty. Ambiguity can still fail |
| `ObjectProvider<Sender>` | Defer target resolution until an operation on the provider |
| `provider.getObject()` | Require a resolvable candidate at that call |
| `provider.getIfAvailable()` | Return null for absence. Unresolved ambiguity can still throw |
| `provider.getIfUnique()` | Return null if no candidate can be uniquely selected. A primary candidate can resolve multiple matches |
| `List<Sender>` | Inject matching elements. Use explicit ordering metadata if order matters |
| `Map<String, Sender>` | Inject matching beans under their bean names |

Use a provider for a real lifetime or availability requirement. Passing ApplicationContext through business classes so every method can look up arbitrary dependencies hides the graph. A domain-owned factory interface can isolate business logic from Spring when creation is part of the domain vocabulary.

## 4. Internal mechanics

### 4.1 From application startup to a usable service

Conceptual startup flow for the annotation-based lab

```text
SpringApplication.run
    ↓ prepare environment and create context
Register primary configuration
    ↓ refresh context
Process configuration, imports and scanning
    ↓ register and refine bean definitions
Run factory post-processors and register bean post-processors
    ↓ instantiate remaining non-lazy singletons
Resolve ReceiptService constructor
    ├─ Sender standard             → email
    ├─ @Qualifier("urgent") Sender → sms
    └─ ObjectProvider<Draft>       → deferred lookup
    ↓ initialize service and expose final reference
Finish refresh and run startup callbacks
    ↓ application code invokes issue
Resolve a prototype Draft for this operation
```

This is a conceptual sequence. Infrastructure objects can be created earlier and individual dependencies are created as needed. A @Lazy singleton required directly by an eager singleton can still be created during startup. Applying @Lazy at an injection point can introduce a lazy-resolution proxy, which changes when the target is resolved.

**BeanFactoryPostProcessor versus BeanPostProcessor.** A factory post-processor works with definition metadata before ordinary application beans are created. A bean post-processor participates in instance processing. Infrastructure for annotation injection, lifecycle callbacks and proxy creation uses these extension points. Calling getBean on ordinary application components too early from infrastructure code can instantiate them before all intended processors are ready.

### 4.2 Predict candidate selection

Start with `Sender standard`. The lab has two type-compatible definitions, email and sms. Email is primary. A single unqualified dependency therefore receives email. Now examine `@Qualifier("urgent") Sender urgent`. Only sms carries that qualifier. The primary email bean cannot win outside the qualified set.

| Injection point | Eligible candidates in this lab | Result |
|---|---|---|
| Sender without qualifier | email, sms | email through @Primary |
| Sender qualified urgent | sms | sms |
| Sender qualified missing | None | Unsatisfied required dependency |
| List of Sender | email, sms | Both, regardless of primary |
| Map of String to Sender | email, sms | Both, keyed by bean name |

This table is a prediction aid for the lab. Spring also considers generic type information, autowire eligibility, names, priorities and other metadata. A qualifier narrows candidates and can describe a group. It need not be a unique bean name. A matching bean name can participate in fallback selection where no stronger indicator resolves the dependency. For parameter-name matching, compile with parameter metadata such as `-parameters`. Prefer an explicit semantic qualifier when renaming a variable should never change routing.

Spring Framework 6.2 introduces @Fallback. If one regular candidate remains alongside fallback candidates, it can win an unqualified single-valued injection. The fallback bean still exists and can participate in collection injection. A fallback marker does not suppress bean registration like a missing-bean condition might.

**Ordering is a separate question.** @Order or Ordered can control the ordering of injected lists. @Primary selects a preferred single candidate. Neither is a general startup ordering mechanism. Express a real dependency through a constructor parameter. Consider @DependsOn only when initialization order matters for an otherwise hidden side effect.

### 4.3 Trace a bean lifecycle

For an ordinary singleton in this annotation-enabled context, the useful lifecycle model is as follows.

```text
Resolve constructor arguments → construct instance
  → populate annotated fields and methods
  → applicable awareness callbacks
  → before-initialization processing, including @PostConstruct
  → InitializingBean.afterPropertiesSet, then configured init method
  → after-initialization processing, potentially producing a proxy
  → normal use
  → on orderly shutdown, applicable destruction callbacks
```

When distinct destruction mechanisms are combined, the usual order is @PreDestroy, DisposableBean.destroy and the custom destroy method. Avoid registering the same cleanup through several paths. Keep initialization quick and deterministic. A remote call inside @PostConstruct can delay startup, and an invocation on the initializing target may not pass through the final proxy.

Spring manages prototype creation and initialization, then hands the object to the requesting client. Ordinary prototype destruction callbacks are not automatically invoked when the context closes. If a prototype owns resources, the caller needs an explicit cleanup strategy, often try-with-resources. The lab verifies this with a test lease.

### 4.4 Full configuration versus ordinary Java calls

In an enhanced @Configuration class with proxyBeanMethods enabled, eligible calls between @Bean methods can be intercepted so that Spring supplies the managed object according to its definition. With `@Configuration(proxyBeanMethods = false)`, a direct call such as `new Service(sender())` executes sender as an ordinary Java method. It can create another object outside the managed lookup path.

The lab uses factory method parameters instead. In `Draft draft(AtomicInteger sequence)`, Spring supplies the managed sequence. This remains clear in either configuration mode and avoids relying on configuration-class interception. This feature is distinct from the AOP service proxies discussed in E03.

### 4.5 Diagnose a constructor cycle

```text
To construct A, resolve B
    To construct B, resolve A
        A is already being created and has no completed instance
```

A direct constructor cycle has no first constructible object. Boot 3.5 defaults `spring.main.allow-circular-references` to false. Allowing circular references can permit some early-reference scenarios involving singleton property injection. It cannot generally construct two objects that each require the completed other object as a constructor argument.

First identify the business decision tying the classes together. If Pricing asks Inventory for availability and Inventory asks Pricing to produce a quote, a QuoteService can coordinate both. Pricing calculates a price. Inventory checks availability. Neither needs the other. A provider or lazy proxy is justified when the interaction is genuinely deferred. Resolving it during construction can reproduce the same failure.

## 5. Implementation

### 5.1 Run the lab

The repository includes the full [E01 Maven project](../../examples/E01-spring-ioc/pom.xml). Run the following from the handbook root. Check the Java version reported by Maven as well as the version used to launch the JAR. A terminal can have Java 25 on PATH while Maven uses an older JAVA_HOME.

```sh
cd examples/E01-spring-ioc
java -version
mvn -version
mvn clean package
java -jar target/e01-ioc-1.0.0.jar --spring.main.banner-mode=off --logging.level.root=ERROR
mvn org.codehaus.mojo:exec-maven-plugin:3.5.0:java "-Dexec.mainClass=handbook.minimal.Minimal"
```

The first build needs access to a Maven repository for dependencies and plugins. The parent pins the managed release line. Boot 3.5.16 supports Java 17 through 25. This project explicitly compiles for release 25 and needs a JDK capable of that target. Java 8 cannot run this generation of Boot. The same code uses language features available in Java 21, but running the packaged Java 25 bytecode on Java 21 would require rebuilding for an appropriate target first.

```text
examples/E01-spring-ioc/
  pom.xml
  src/main/java/handbook/
    minimal/Minimal.java
    receipts/ReceiptApplication.java
    receipts/DeliveryConfig.java
    receipts/ReceiptService.java
  src/test/java/handbook/
    receipts/ReceiptServiceTest.java
    diagnostics/FailureTest.java
```

Expected application output from the packaged Boot JAR

```text
draft 1 email/P7
draft 2 email/P8
```

Expected output from the minimal entry point, excluding Maven logging

```text
Hello Spring
```

The successful test summary is `Tests run: 12, Failures: 0, Errors: 0, Skipped: 0`. Several tests deliberately create invalid contexts. Startup warnings from those contexts are expected. A failed assertion or a nonzero Maven exit code requires investigation. On the verified Maven 3.9.9 installation, Java 25 also warned about native access in Jansi and deprecated Unsafe use in Maven's Guava dependency. These launcher warnings did not prevent compilation or execution.

### 5.2 Build configuration

The complete pom.xml uses the non-web starter. No application.properties file is required. The explicit main class resolves which of the two entry points the Boot Maven plugin should package.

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
    <artifactId>e01-ioc</artifactId>
    <version>1.0.0</version>
    <properties>
        <java.version>25</java.version>
    </properties>
    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
        </dependency>
    </dependencies>
    <build>
        <plugins>
            <plugin>
                <groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-maven-plugin</artifactId>
                <configuration>
                    <mainClass>handbook.receipts.ReceiptApplication</mainClass>
                </configuration>
            </plugin>
        </plugins>
    </build>
</project>
```

The resolved build used Maven Compiler Plugin 3.14.1, Surefire 3.5.6 and Spring Boot Maven Plugin 3.5.16. The standalone command pins Exec Maven Plugin 3.5.0. The Boot starter provides the application context and Jakarta annotation support. The test starter provides the JUnit Jupiter engine, AssertJ and Spring Boot test utilities.

### 5.3 Minimal.java — see the container without Boot startup

[Open Minimal.java](../../examples/E01-spring-ioc/src/main/java/handbook/minimal/Minimal.java)

```java
package handbook.minimal;

import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

public class Minimal {
    record Greeting(String prefix) {
        String greet(String name) { return prefix + " " + name; }
    }

    @Configuration(proxyBeanMethods = false)
    static class Wiring {
        @Bean String prefix() { return "Hello"; }
        @Bean Greeting greeting(String prefix) { return new Greeting(prefix); }
    }

    public static void main(String[] args) {
        try (var context = new AnnotationConfigApplicationContext(Wiring.class)) {
            System.out.println(context.getBean(Greeting.class).greet("Spring"));
        }
    }
}
```

The record Greeting has no Spring annotation. The @Bean method registers it. Spring first resolves the String required by greeting, then invokes the method with the managed prefix. The context constructor that accepts a configuration class registers it and refreshes the container. Closing the context through try-with-resources triggers orderly shutdown.

The lookup in main is deliberate. It retrieves the root object at the application boundary. Greeting itself depends only on a String. Its business behavior can be tested with `new Greeting("Hello").greet("Spring")` in the same package, without a container. A generic String bean works for this tiny example. For a real application with several unrelated strings, prefer typed configuration or domain values.

### 5.4 ReceiptApplication.java — start and close a Boot context

[Open ReceiptApplication.java](../../examples/E01-spring-ioc/src/main/java/handbook/receipts/ReceiptApplication.java)

```java
package handbook.receipts;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(proxyBeanMethods = false)
public class ReceiptApplication {
    public static void main(String[] args) {
        try (var context = SpringApplication.run(ReceiptApplication.class, args)) {
            var receipts = context.getBean(ReceiptService.class);
            System.out.println(receipts.issue("P7"));
            System.out.println(receipts.issue("P8"));
        }
    }
}
```

This is a finite command-line program. SpringApplication.run returns a refreshed context after startup processing. Main issues two synthetic receipts and closes the context. A long-running web application would keep the context alive to serve requests. Closing it immediately after run is specific to this finite demonstration.

### 5.5 DeliveryConfig.java — register alternatives and a short-lived draft

[Open DeliveryConfig.java](../../examples/E01-spring-ioc/src/main/java/handbook/receipts/DeliveryConfig.java)

```java
package handbook.receipts;

import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Scope;

@Configuration(proxyBeanMethods = false)
class DeliveryConfig {
    @FunctionalInterface
    interface Sender {
        String accept(String paymentId);
    }

    @Bean
    @Primary
    Sender email() { return id -> "email/" + id; }

    @Bean
    @Qualifier("urgent")
    Sender sms() { return id -> "sms/" + id; }

    @Bean
    AtomicInteger sequence() { return new AtomicInteger(); }

    record Draft(int number) {}

    @Bean
    @Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
    Draft draft(AtomicInteger sequence) { return new Draft(sequence.incrementAndGet()); }
}
```

There are two Sender definitions. The method names give them identities. The urgent qualifier on the sms method is deliberately different from its bean name. A caller can express a role without using an infrastructure-specific name. A second urgent candidate would require a further selection rule for a single-valued injection.

The sequence is a singleton within this context. The draft is a prototype. Every resolution invokes draft with the shared AtomicInteger. The sequence illustrates identity only. It resets on a new context, can eventually overflow and provides no cross-replica uniqueness. Do not use this local counter as a production receipt identifier.

### 5.6 ReceiptService.java — inject by role and resolve per operation

[Open ReceiptService.java](../../examples/E01-spring-ioc/src/main/java/handbook/receipts/ReceiptService.java)

```java
package handbook.receipts;

import handbook.receipts.DeliveryConfig.Draft;
import handbook.receipts.DeliveryConfig.Sender;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

@Service
public class ReceiptService {
    private final Sender standard;
    private final Sender urgent;
    private final ObjectProvider<Draft> drafts;
    private volatile boolean ready;

    ReceiptService(Sender standard, @Qualifier("urgent") Sender urgent,
                   ObjectProvider<Draft> drafts) {
        this.standard = standard;
        this.urgent = urgent;
        this.drafts = drafts;
    }

    @PostConstruct
    void initialize() { ready = true; }

    @PreDestroy
    void stop() { ready = false; }

    public String issue(String paymentId) {
        if (!ready) throw new IllegalStateException("service inactive");
        if (paymentId.isBlank()) throw new IllegalArgumentException("payment ID");
        Draft draft = drafts.getObject();
        return "draft " + draft.number() + " " + standard.accept(paymentId);
    }

    public String alert(String paymentId) {
        if (!ready) throw new IllegalStateException("service inactive");
        if (paymentId.isBlank()) throw new IllegalArgumentException("payment ID");
        return urgent.accept(paymentId);
    }
}
```

**Execution trace.** Component scanning registers ReceiptService. During construction, Spring supplies the default email sender, the qualified SMS sender and a provider. No draft is required to construct the service. The initialization callback sets the lifecycle marker. The first issue call validates the ID and requests draft 1. The second requests draft 2. The alert path uses SMS without consuming a draft.

The volatile ready flag makes lifecycle callbacks observable in the lab. It gives no guarantee that an in-flight call finishes before shutdown. A production service that requires draining must coordinate admissions, outstanding work, timeouts and resource closure. Prefer eliminating such a marker when no lifecycle-dependent resource exists.

**Scope experiment.** Replace the provider mentally with a constructor parameter of type Draft. Spring would resolve a draft once while constructing the singleton service. The same field would be read on subsequent calls. Annotating Draft as prototype already made each lookup fresh. The missing piece would be a new lookup for each operation. The tests in §10 exercise both behaviors without modifying the application.

## 6. Alternatives and trade-offs

| Requirement | Candidate | Decision to defend |
|---|---|---|
| One stable collaborator | Constructor parameter | Visible required dependency and ordinary unit tests |
| Several implementations with one default | @Primary | Useful for unqualified clients. A change affects every such client |
| Specific role independent of a default | @Qualifier or a custom qualifier annotation | Express business meaning without hardcoding a bean name |
| Use a library implementation only when regular candidates are absent from single-value selection | @Fallback | Still registers a bean and can appear in collections |
| Choose a handler from runtime data | Inject a validated registry or map of handlers | Reject missing or duplicate business keys. Avoid treating arbitrary user input as a bean name |
| Fresh operation-specific object | Plain constructor, factory or ObjectProvider with prototype scope | A plain value with no managed dependencies often needs no Spring definition |
| Shorter-lived web dependency in a singleton | Scoped proxy or provider | Requires an active scope when the target is actually used |
| Optional feature | Optional, provider or explicit no-op implementation | Distinguish supported absence from broken required configuration |

A provider is not a cache. Resolving a singleton through a provider ordinarily returns the shared object. Resolving a prototype through it requests another instance. A scoped proxy can give a singleton a stable intermediary whose target changes with the active scope. Be careful with prototype proxies when several method calls are intended to act on the same object. An explicit local variable obtained once from a provider makes that operation boundary clear.

For business code that should compile independently of Spring, replace the provider parameter with a narrow DraftFactory interface or a Supplier. A configuration method can adapt the Spring provider to that contract. This keeps framework-specific lookup at the composition boundary discussed in D04.

## 7. Production considerations

### 7.1 Diagnose startup failures from the dependency path

Read the failed bean name and constructor parameter, then follow nested causes to the first actionable problem. A controller can fail because a service depends on a missing adapter several levels deeper. Fixing the topmost class often changes nothing.

| Evidence | Likely cause | Next check |
|---|---|---|
| NoSuchBeanDefinitionException | No qualifying bean | Scan root, imports, active profiles, conditions, type and qualifier |
| NoUniqueBeanDefinitionException | Multiple unresolved candidates | Candidate names, qualifiers, primary markers and intended multiplicity |
| BeanCurrentlyInCreationException | Re-entry while creating a bean | Trace the constructors or factory methods that form the cycle |
| BeanCreationException from initialization | Invalid configuration or callback failure | Deepest cause, initialization logs and external assumptions |
| ScopeNotActiveException | Target requested without an active scope | Thread boundary, request lifetime and asynchronous execution |
| BeanDefinitionOverrideException | Competing definitions use the same name while overriding is disabled | Registration source and duplicate configuration imports |

NoUniqueBeanDefinitionException extends NoSuchBeanDefinitionException. A broad catch can accidentally classify ambiguity as absence. The failure tests check exact root-cause types for that reason.

For a Boot application, run with `--debug` to inspect the conditions evaluation report when auto-configuration is involved. It explains conditional configuration decisions. It cannot establish that the intended business implementation was selected. Assert the selected sender and observable behavior as well.

### 7.2 Lifetimes, concurrency and startup

- **Do not retain per-request state in singleton fields.** A shared currentPaymentId field can be overwritten by another request. Use method-local values or an explicitly scoped object. Virtual threads do not change bean scope.
- **Keep startup bounded.** Validate required configuration early. Give necessary external checks timeouts and a clear readiness policy. Global lazy initialization can move configuration errors into the first request.
- **Close what you own.** Define whether the application, container or a caller owns each resource. A connection borrowed from a shared pool and the pool itself have different lifetimes. Prototype resources require deliberate disposal.
- **Protect configuration.** Avoid logging secret values or dumping the entire environment to diagnose missing beans. Restrict any management endpoint exposing bean names, configuration or conditions.
- **Measure before changing scope.** Prototype allocation, expensive initialization and a high number of context refreshes in tests can all add cost. Measure startup and steady-state behavior separately.

### 7.3 Understand transaction and proxy boundaries

This fixture has no database, transaction manager, web listener or external delivery. Its sender lambdas return synthetic strings. Adding @Transactional to a method alone would not make an external notification atomic with a database update. Proxy-based transaction advice requires the appropriate infrastructure and a call through the managed proxy. A direct call on a manually created target bypasses that advice.

In a real receipt workflow, commit the business change and durable notification intent together where required. Perform external delivery with an explicit retry and reconciliation policy. DI selects the collaborators. It provides no distributed delivery guarantee.

## 8. Interview questions and answers

### 1. What is the difference between IoC, DI and dependency inversion?

IoC describes who controls a process such as construction. DI supplies collaborators from outside the client. Dependency inversion concerns which layer owns the abstraction. Spring can inject a vendor SDK directly into a service, which demonstrates DI while leaving the service coupled to that SDK. A client-owned interface changes the dependency direction.

### 2. What does ApplicationContext add to BeanFactory?

BeanFactory provides core lookup and bean-management capabilities. ApplicationContext coordinates a complete application environment, including refresh, standard processor registration, resource loading, messages and events. I would usually use an application context for an application and a lower-level factory when deliberately assembling container infrastructure.

### 3. Why does Spring inject a constructor that has no @Autowired annotation?

For a managed component with one constructor, Spring can identify the only construction path. It resolves each argument using type and injection metadata. An unresolved required argument still fails construction. The absence of @Autowired does not make a parameter optional.

### 4. How do @Primary and @Qualifier interact?

A qualifier narrows the eligible candidates. Primary preference can resolve a single-valued dependency among eligible candidates. In the lab, email is the unqualified default and SMS is the only urgent candidate. Adding a primary marker to email cannot make it satisfy a qualifier it lacks.

### 5. What changes when a client injects a list instead of one implementation?

The list contains matching candidates, including a primary bean and other eligible implementations. I can narrow the set with a qualifier and define ordering with ordering metadata. I avoid assuming that primary means first in the list or that scan order is a business priority.

### 6. How do you create a new prototype inside a singleton for each request?

Inject an ObjectProvider and call getObject once at the intended operation boundary. Directly injecting the prototype into the singleton resolves it during singleton construction. If the object has no container-managed behavior, a plain factory or constructor can be simpler. For a resource-owning prototype I also specify cleanup.

### 7. When is a singleton created and is it thread-safe?

A typical context pre-instantiates non-lazy singletons during refresh. A lazy singleton can be created on demand or earlier because an eager dependency requires it. The scope controls sharing. It does not synchronize the object's mutable state. I keep request data local and use explicit synchronization for truly shared mutable state.

### 8. How do @Component and @Bean differ?

A scanned component declares its role on the class. A @Bean method describes construction explicitly and can configure types whose source I do not own. Both can produce managed objects with injection and lifecycle support. Registering the same implementation through both routes unintentionally can create extra candidates.

### 9. Can you start a transaction from @PostConstruct?

I would not rely on proxy-based advice on a call made during the target's own initialization. The final proxy may not yet be available. If startup work needs a transaction, I can coordinate it after initialization through a separate managed transactional collaborator or use explicit transaction management with the appropriate infrastructure. I also decide whether failure should block readiness.

### 10. How would you resolve a circular dependency under interview pressure?

I draw the constructor graph and identify the decision each direction represents. Often one class is asking another to coordinate the same workflow in reverse. I extract a coordinator or a smaller capability and retest startup. A lazy proxy is appropriate only when the dependency is genuinely needed later and deferred failure is acceptable.

## 9. Production scenarios

### 1. A second channel was deployed and urgent alerts still go to email. Why?

Confirm that the urgent constructor parameter has its own qualifier and that the SMS bean carries matching metadata. Check the active configuration, then exercise the actual alert method. An application that starts successfully can still choose the wrong default. Retain a regression test for both normal and urgent paths.

### 2. A scheduled job throws a scope error after reusing a web service. What changed?

A request-scoped collaborator is now resolved outside an HTTP request. A scoped proxy can defer the failing lookup until a method call. Extract the necessary request values into an explicit command before scheduling work and re-establish the appropriate authorization context in the worker. Avoid retaining the live request after its lifetime.

### 3. A processor leaks resources even though every prototype has @PreDestroy. What do you investigate?

Find the creation path and determine who receives each instance. A prototype does not automatically join singleton destruction tracking. Give the caller a closeable handle, use try-with-resources and test cleanup after exceptions. If creation is expensive, consider a managed pool with a clearly documented borrowing contract.

### 4. Tests pass locally but a production profile creates two primary beans. How do you prevent recurrence?

Reproduce the combination of enabled profiles, properties and imported configuration. Inspect definition names and bean origins. Make the alternatives mutually exclusive if only one should exist, or assign separate semantic roles. Add a focused context test for the supported configuration matrix. A mock-only unit test cannot detect competing registrations.

## 10. Solved problems

### 10.1 Preserve deterministic channel routing

**Problem.** Two beans implement Sender. Choose email for standard receipts, SMS for urgent alerts and expose both to an administrative client. Prove that changing the default does not silently erase a channel from a collection.

**Solution.** Use the primary and qualified definitions in DeliveryConfig. The Selection fixture below requests all three views in a single constructor. It deliberately calls its qualified argument selected, which differs from the bean name sms and the qualifier urgent. This isolates the qualifier's effect from parameter-name matching.

The test compares references using assertSame for individual beans and checks membership without assuming list order. The component test calls issue and alert as well. A candidate can have the right identity but still produce an incorrect business result.

### 10.2 Prove scope and cleanup instead of inferring them from annotations

**Problem.** A team expects a prototype to be created on every call to a method on a singleton. Another team assumes closing the application context releases all prototype resources. Verify both assumptions.

**Solution.** A singleton Captured holds one Draft obtained through direct injection. Repeated lookups of the holder expose the same draft. Two provider calls give different identities. A prototype Lease remains open after context closure and is closed explicitly. The singleton service, by contrast, receives its shutdown callback and rejects work after close.

The following is the complete [ReceiptServiceTest.java](../../examples/E01-spring-ioc/src/test/java/handbook/receipts/ReceiptServiceTest.java) for both exercises.

```java
package handbook.receipts;

import handbook.receipts.DeliveryConfig.Draft;
import handbook.receipts.DeliveryConfig.Sender;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.SpringBootVersion;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Scope;
import org.springframework.core.SpringVersion;

import static org.junit.jupiter.api.Assertions.*;

class ReceiptServiceTest {
    record Selection(Sender standard, @Qualifier("urgent") Sender selected, List<Sender> all) {}
    record Captured(Draft draft) {}

    @Test
    void resolvesPrimaryQualifiedAndCollection() {
        try (var context = new AnnotationConfigApplicationContext(DeliveryConfig.class, Selection.class)) {
            var selected = context.getBean(Selection.class);
            assertSame(context.getBean("email"), selected.standard());
            assertSame(context.getBean("sms"), selected.selected());
            assertEquals(2, selected.all().size());
            assertTrue(selected.all().containsAll(List.of(selected.standard(), selected.selected())));
        }
    }

    @Test
    void directPrototypeIsCapturedButProviderResolvesEachTime() {
        try (var context = new AnnotationConfigApplicationContext(DeliveryConfig.class, Captured.class)) {
            var holder = context.getBean(Captured.class);
            assertSame(holder.draft(), context.getBean(Captured.class).draft());
            var provider = context.getBeanProvider(Draft.class);
            assertNotSame(provider.getObject(), provider.getObject());
        }
    }

    @Test
    void componentScanAndLifecycle() {
        ReceiptService service;
        try (var context = new AnnotationConfigApplicationContext()) {
            context.scan("handbook.receipts");
            context.refresh();
            service = context.getBean(ReceiptService.class);
            assertSame(service, context.getBean(ReceiptService.class));
            assertThrows(IllegalArgumentException.class, () -> service.issue(" "));
            assertEquals("draft 1 email/P7", service.issue("P7"));
            assertEquals("draft 2 email/P8", service.issue("P8"));
            assertEquals("sms/P7", service.alert("P7"));
        }
        assertThrows(IllegalStateException.class, () -> service.issue("P9"));
    }

    @Test
    void separateContextsOwnSeparateSingletons() {
        try (var a = new AnnotationConfigApplicationContext(DeliveryConfig.class);
             var b = new AnnotationConfigApplicationContext(DeliveryConfig.class)) {
            assertNotSame(a.getBean(AtomicInteger.class), b.getBean(AtomicInteger.class));
            assertEquals(1, a.getBean(Draft.class).number());
            assertEquals(1, b.getBean(Draft.class).number());
        }
    }

    @Scope("prototype")
    static class Lease implements AutoCloseable {
        boolean closed;
        @PreDestroy @Override public void close() { closed = true; }
    }

    @Test
    void callerOwnsPrototypeCleanup() {
        Lease lease;
        try (var context = new AnnotationConfigApplicationContext(Lease.class)) {
            lease = context.getBean(Lease.class);
        }
        assertFalse(lease.closed);
        lease.close();
        assertTrue(lease.closed);
    }

    @Test
    void runtimeHasExpectedReleaseLines() {
        assertTrue(Runtime.version().feature() >= 25);
        assertTrue(SpringBootVersion.getVersion().startsWith("3.5."));
        assertTrue(SpringVersion.getVersion().startsWith("6.2."));
        System.out.println("Lab versions | Java " + Runtime.version() + " | Boot "
                + SpringBootVersion.getVersion() + " | Framework " + SpringVersion.getVersion());
    }
}
```

**Why two contexts?** The separate-context test compares the two AtomicInteger instances. Comparing stateless lambda identities across contexts would be unreliable because Java can reuse a stateless lambda object. Each sequence starts at one independently, which also demonstrates the effect of separate ownership.

**What is verified?** The service is discovered by scanning, its initialization callback enables use, invalid input consumes no draft, normal and urgent calls reach the expected senders, and shutdown disables subsequent use. The lease test checks a different lifecycle contract. None of these tests needs a network server.

### 10.3 Diagnose missing and ambiguous dependencies

**Problem.** A Checkout record requires one Gateway. Run it with no gateway, with Bank and Wallet, with two primary gateways and with one regular candidate plus a fallback.

| Configuration | Expected outcome | Appropriate repair |
|---|---|---|
| No gateway | NoSuchBeanDefinitionException at the root | Register the required capability or correct the scan or condition |
| Two ordinary candidates | NoUniqueBeanDefinitionException | Declare a meaningful preference or qualifier |
| Two primary candidates | NoUniqueBeanDefinitionException | Remove the contradictory defaults or narrow the candidate set |
| One regular and one fallback | Bank is selected, two gateways remain registered | Preserve the distinction if the fallback is intentional |

**Solution.** ApplicationContextRunner creates an isolated context per scenario and exposes its startup failure to assertions. The invalid fixtures live in a sibling test package outside the Boot application's scan root. The production application can start independently of these deliberate failures.

### 10.4 Break a constructor cycle by moving coordination

**Problem.** A requires B and B requires A. A representative business version occurs when Inventory asks Pricing to quote an available quantity while Pricing calls Inventory to verify availability. Both classes are trying to own the same use case.

**Solution.** Put the sequence in QuoteService. Inventory answers whether a requested quantity is available. Pricing computes the total. The coordinator requests a quote only for an available quantity.

```text
Before       Inventory ──► Pricing ──► Inventory

After                    QuoteService
                          /        \
                         ▼          ▼
                     Inventory    Pricing
```

For two available units at 500 minor units each, the repaired graph returns 1000. The cycle test uses the smallest possible pair A and B to reproduce the constructor failure. The coordinator test verifies the repaired business graph. This failure is inherent to a direct constructor cycle regardless of whether a container permits some other forms of circular references.

Complete [FailureTest.java](../../examples/E01-spring-ioc/src/test/java/handbook/diagnostics/FailureTest.java) for the two diagnostics exercises

```java
package handbook.diagnostics;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCurrentlyInCreationException;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.beans.factory.UnsatisfiedDependencyException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Fallback;
import org.springframework.context.annotation.Primary;

import static org.assertj.core.api.Assertions.assertThat;

class FailureTest {
    interface Gateway {}
    static class Bank implements Gateway {}
    static class Wallet implements Gateway {}
    record Checkout(Gateway gateway) {}
    record A(B b) {}
    record B(A a) {}

    static class Inventory {
        boolean available(int count) { return count > 0 && count <= 2; }
    }
    static class Pricing {
        long quote(int count) { return 500L * count; }
    }
    record QuoteService(Inventory inventory, Pricing pricing) {
        long total(int count) {
            if (!inventory.available(count)) throw new IllegalArgumentException("unavailable");
            return pricing.quote(count);
        }
    }

    @Test
    void coordinatorRemovesTheCycle() {
        runner.withBean(Inventory.class).withBean(Pricing.class).withBean(QuoteService.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(QuoteService.class).total(2)).isEqualTo(1000L);
                });
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner();

    @Test
    void noCandidate() {
        runner.withBean(Checkout.class).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).isInstanceOf(UnsatisfiedDependencyException.class)
                    .hasRootCauseExactlyInstanceOf(NoSuchBeanDefinitionException.class);
        });
    }

    @Test
    void twoCandidates() {
        runner.withBean(Checkout.class).withBean(Bank.class).withBean(Wallet.class)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseExactlyInstanceOf(NoUniqueBeanDefinitionException.class);
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class Defaults {
        @Bean @Fallback Gateway backup() { return new Wallet(); }
        @Bean Gateway regular() { return new Bank(); }
    }

    @Test
    void regularWinsOverFallback() {
        runner.withUserConfiguration(Defaults.class).withBean(Checkout.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(Checkout.class).gateway()).isInstanceOf(Bank.class);
                    assertThat(context.getBeansOfType(Gateway.class)).hasSize(2);
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class TwoDefaults {
        @Bean @Primary Gateway bank() { return new Bank(); }
        @Bean @Primary Gateway wallet() { return new Wallet(); }
    }

    @Test
    void twoPrimaryBeansConflict() {
        runner.withUserConfiguration(TwoDefaults.class).withBean(Checkout.class)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseExactlyInstanceOf(NoUniqueBeanDefinitionException.class);
                });
    }

    @Test
    void constructorCycle() {
        runner.withBean(A.class).withBean(B.class).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .hasRootCauseExactlyInstanceOf(BeanCurrentlyInCreationException.class);
        });
    }
}
```

Run individual suites from the lab directory.

```sh
mvn "-Dtest=ReceiptServiceTest" test
mvn "-Dtest=FailureTest" test
```

Each class has six tests. The diagnostic class expects four failed context startups and two successful contexts. The tests themselves should all pass. If a test fails, inspect the first differing cause or assertion in target/surefire-reports. The negative tests demonstrate missing, ambiguous and cyclic dependencies without leaving broken components in the application.

## 11. Quick revision

| Interview cue | Answer to remember | Check |
|---|---|---|
| IoC and DI | Container manages construction. Client receives collaborators | Can the business decision be tested with ordinary objects? |
| Bean discovery | Definitions come from scanning, registration, configuration or imports | Is the class inside the actual scan root? |
| Candidate selection | Type and qualifiers define eligibility. Primary can choose one | Test both the default and urgent roles |
| Multiple candidates | A collection receives eligible matches | Do not infer priority from iteration order |
| Prototype in singleton | Direct injection captures one resolution | Compare identities across provider calls |
| Startup callbacks | Initialization occurs after dependency population | Avoid relying on the final service proxy during initialization |
| Shutdown | Managed singleton cleanup differs from prototype ownership | Close the context and inspect both cases |
| Circular constructors | No first completed instance exists | Draw the graph and extract coordination |

**Opening answer.** “I separate definition registration, dependency selection, instance lifetime and lifecycle callbacks. A failure in each phase produces different evidence.”

**Design defense.** “The standard sender is a default. Urgency is a required role, so I qualify that dependency explicitly. The draft is created per operation through a provider.”

**Diagnostic answer.** “I follow the failing constructor parameter to the deepest actionable cause and reproduce it with a focused context test. I then verify the selected object and its observable behavior.”

## 12. References

- Spring Boot 3.5 [system requirements](https://docs.spring.io/spring-boot/3.5/system-requirements.html) and [managed dependencies](https://docs.spring.io/spring-boot/3.5/appendix/dependency-versions/coordinates.html) document the Java compatibility range and dependency versions. The [application properties appendix](https://docs.spring.io/spring-boot/3.5/appendix/application-properties/index.html) lists circular reference and lazy initialization defaults.
- Spring Framework documents the [IoC container](https://docs.spring.io/spring-framework/reference/core/beans/introduction.html), [BeanFactory API](https://docs.spring.io/spring-framework/reference/core/beans/beanfactory.html) and [dependency injection and circular dependencies](https://docs.spring.io/spring-framework/reference/core/beans/dependencies/factory-collaborators.html).
- The injection reference covers [@Autowired](https://docs.spring.io/spring-framework/reference/core/beans/annotation-config/autowired.html), [@Primary and @Fallback](https://docs.spring.io/spring-framework/reference/core/beans/annotation-config/autowired-primary.html) and [qualifiers](https://docs.spring.io/spring-framework/reference/core/beans/annotation-config/autowired-qualifiers.html).
- See [component scanning](https://docs.spring.io/spring-framework/reference/core/beans/classpath-scanning.html), [bean scopes](https://docs.spring.io/spring-framework/reference/core/beans/factory-scopes.html), [lifecycle callbacks](https://docs.spring.io/spring-framework/reference/core/beans/factory-nature.html) and [Java configuration](https://docs.spring.io/spring-framework/reference/core/beans/java/configuration-annotation.html) for creation and lifecycle details.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · D05 — LLD interview case studies](../D-software-design/D05-lld-interview-case-studies.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**E01 generated.** Next is **E02 — Spring Boot internals** (P0). Use `NEXT` to generate E02 or `READ AND NEXT` to confirm E01 as read and generate E02.

**Verification.** Maven 3.9.9 built the project on Temurin 25.0.5.1+2 with release 25 and no preview flags. The test runtime reported Spring Boot 3.5.16 and Spring Framework 6.2.19. All 12 JUnit Jupiter tests passed. The packaged Boot application and the standalone annotation context both ran successfully. The senders are local simulations. No real email, SMS, database or HTTP traffic was used.
