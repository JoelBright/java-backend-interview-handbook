# E02 — Spring Boot internals

## 1. Metadata and learning objectives

**Volume E · Spring Framework and Spring Boot · P0 · Java 25 LTS**

- **Verified baseline** · Spring Boot 3.5.16, Spring Framework 6.2.19, embedded Tomcat 10.1.55, JUnit Jupiter 5.12.2, Maven 3.9.9 and JDK 25.
- **Background** · E01 covers container refresh, bean registration, dependency selection and lifecycle. This chapter explains which definitions Boot contributes and how to prove why they appeared.
- **Lab** · [Runnable Maven project](../../examples/E02-boot-internals/pom.xml) with a custom auto-configuration, a loopback HTTP endpoint, startup tracing and 12 tests. No database, credentials, Docker or preview flags are required.
- **Goals** · Trace startup from the classpath to a running server, separate component scanning from auto-configuration discovery, interpret conditional backoff, validate typed settings and diagnose mismatches between a focused test and a deployed JAR.

[Foundations](#3-fundamentals) · [Startup and conditions](#4-internal-mechanics) · [Run the lab](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved diagnostics](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A team supplies a default label generator for order IDs. In a small configuration test, asking for label 7 returns `ORD-7`. The packaged application returns `LAB-7`. Another deployment returns `503 labels unavailable`. A fourth team disables the default and still gets `OWN-7` from its custom implementation.

All four observations can be correct.

| Observation | Explanation | Evidence to inspect |
|---|---|---|
| ORD-7 | The isolated test uses the property record's default value | Context runner inputs |
| LAB-7 | The full application loads a packaged prefix | application.properties and the bound object |
| 503 labels unavailable | No labeler was registered and the controller accepts absence | Condition report and bean names |
| OWN-7 | An application-defined labeler remains active even with the default disabled | User bean definition and backoff condition |

Spring Boot assembles a Spring application from the classes available at runtime, configuration values, application type and definitions already registered. **A dependency can make a configuration eligible. A condition decides whether that configuration contributes definitions.** E01's injection rules then decide which available bean satisfies each client.

A useful interview answer follows that chain. “The starter pulls in MVC and the default servlet container. Boot selects a servlet context, evaluates configuration candidates and supplies a server factory if the relevant conditions match. I would verify the dependency tree, the condition report and an actual HTTP response.”

## 3. Fundamentals

### 3.1 Separate build-time dependencies from runtime behavior

| Mechanism | Role | What it cannot establish by itself |
|---|---|---|
| Maven parent | Inherits build conventions, dependency management and plugin configuration | Which conditions match at runtime |
| Boot dependency BOM | Coordinates versions for managed artifacts | That every managed artifact is on the classpath |
| Starter | Declares a practical group of dependencies for a capability | That a particular bean is guaranteed to exist |
| Auto-configuration | Registers default bean definitions when conditions match | That the selected implementation satisfies every business requirement |
| Boot Maven plugin | Repackages the application and dependencies into an executable archive | That every optional integration was discovered or initialized |

In this lab, `spring-boot-starter-web` supplies Spring MVC and the default embedded Tomcat stack. `spring-boot-starter-validation` supplies a Jakarta Bean Validation implementation. `spring-boot-starter-test` is test scoped. A test-only dependency can make a class condition pass during tests even when it fails in the packaged application.

A BOM entry controls the version chosen when the artifact is used. It does not add that artifact. If a company mandates its own parent POM, importing the Boot dependency BOM can preserve dependency management. Review compiler settings and plugin executions separately because importing a dependency BOM does not inherit the Boot parent's build configuration.

### 3.2 What @SpringBootApplication contributes

The annotation combines three responsibilities.

1. **@SpringBootConfiguration** identifies the primary Boot configuration. It specializes Spring's configuration model and helps Boot tests locate the application's configuration.
2. **@EnableAutoConfiguration** activates selection and import of auto-configuration candidates.
3. **@ComponentScan** discovers eligible components from the application's package hierarchy by default, with Boot-specific exclusion filters.

The lab deliberately uses sibling packages.

```text
handbook
├── app
│   ├── LabelApplication       scan starts here
│   ├── LabelController        scanned
│   └── StartupTrace           scanned
└── labels
    ├── Labeler                business capability
    ├── LabelProperties        explicitly enabled for binding
    └── LabelAutoConfiguration discovered through imports metadata
```

If the imports resource is missing, moving the auto-configuration under the scan root can mask the packaging defect and alter the order in which definitions are considered. Keep reusable auto-configuration outside application scanning and load it through the documented mechanism.

A broad scan such as the unnamed default package can cause an excessive search. Put the main application class in a deliberate root package. For selective additions, consider @Import or type-safe scan markers. Setting scanBasePackages adjusts component scanning. Persistence entity discovery, Spring Data repositories and @ConfigurationPropertiesScan have their own discovery rules.

### 3.3 How Boot discovers auto-configuration

In the 3.5 line, a library lists candidate class names in this classpath resource, one fully qualified name per line.

```text
META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports
```

@EnableAutoConfiguration uses a deferred import selector. In broad terms, Boot obtains candidate names from the relevant resources, accounts for exclusions, applies filters and orders configurations. Spring evaluates conditions while parsing and registering definitions. Configuration conditions can suppress an entire class. A method condition can suppress only one factory method.

A candidate name is a starting point. A class can exist in a JAR without being listed, be listed without meeting conditions, or meet a class-level condition while one of its methods backs off. The report is useful precisely because these outcomes are distinct.

For Boot 3.x auto-configuration candidates, use the imports file. Older tutorials may show an EnableAutoConfiguration entry in spring.factories. Other extension mechanisms can still use spring.factories. Do not delete unrelated metadata during migration.

**Ordering.** @AutoConfiguration supports before and after relationships for configuration processing. Those relationships influence which definitions can be seen when a bean condition is evaluated. Bean instantiation order follows the dependency graph and explicit dependencies. An auto-configuration processed first does not guarantee its objects are constructed first.

### 3.4 Read conditions as questions

| Annotation | Question asked | Common mistake |
|---|---|---|
| @ConditionalOnClass | Are the named types visible? | A library is present but no usable client or credentials exist |
| @ConditionalOnMissingClass | Is an optional type absent? | A transitive dependency changes the result unexpectedly |
| @ConditionalOnBean | Is a required bean definition visible at evaluation time? | Assuming a later configuration has already contributed it |
| @ConditionalOnMissingBean | Is there no matching candidate so far? | Using it in arbitrary application configuration and relying on scan order |
| @ConditionalOnSingleCandidate | Is there one suitable candidate or a resolvable primary among several? | Treating multiple beans as an automatic failure |
| @ConditionalOnProperty | Does an environment value match the declared rule? | Assuming any property named enabled is parsed as a strict boolean |
| @ConditionalOnWebApplication | Is this a suitable web application type? | Confusing a visible servlet class with an active servlet application |
| @ConditionalOnResource | Is the resource available? | Checking the source tree instead of the packaged classpath |

When grouping several different conditions on the same configuration, all must match for it to apply. A report can show only the first failed gate. Fixing one condition may expose another.

**Optional classes.** A class-level @ConditionalOnClass can be evaluated from annotation metadata before the guarded configuration is instantiated. A method returning a missing optional type can be inspected too early if the containing class is otherwise loaded. Isolate optional signatures behind a dedicated nested configuration with the class condition on that configuration. A composed annotation targeting an optional type can use its string name to avoid premature linkage.

**Type visibility.** If an application @Bean method declares Object while constructing a Labeler, Boot may lack the type information required by a bean condition before instantiation. Declare a sufficiently specific return type. A bean's runtime class is only part of the story when decisions occur against definition metadata.

### 3.5 @ConfigurationProperties and the environment

The Environment exposes ordered property sources. Boot's config data processing loads application files, profile-specific documents and imports. The binder converts related values into typed configuration objects.

| Input in the lab | Purpose |
|---|---|
| `handbook.labels.enabled` | Controls whether the default configuration is eligible |
| `handbook.labels.prefix` | Binds to the prefix component and must match two through eight uppercase ASCII letters |
| `handbook.labels.include-version` | Binds to the Java component includeVersion through relaxed binding |
| `server.address` | Restricts the listening interface in this lab |
| `server.port` | Zero asks the operating system to assign an available port |

For ordinary runs with command-line properties enabled, a command-line argument can override a system property, environment variable or packaged application value. External configuration can override packaged defaults. Tests can add higher-priority sources. This is a useful partial ordering, not a complete list of all property sources.

For the canonical property `handbook.labels.include-version`, the usual environment variable form is `HANDBOOK_LABELS_INCLUDEVERSION`. Replace dots with underscores, remove dashes and convert to upper case. Use canonical kebab-case in configuration keys and documentation.

**Binding versus selection.** In this design the enabled flag is read by a condition. It is deliberately absent from the properties record. The record is registered only after the class conditions pass. Consequently, a bad prefix can fail an active application and go unnoticed in a disabled deployment. If settings must be validated in every environment, register the properties independently or validate them in a separate configuration check.

## 4. Internal mechanics

### 4.1 Startup timeline

```text
main → SpringApplication.run
    → prepare listeners and bootstrap infrastructure
    → prepare Environment and load configuration data
    → create the application context for the web application type
    → apply initializers and register primary configuration
    → refresh the context
        → process configuration, scans and deferred imports
        → register post-processors and create required beans
        → create and start the embedded server in a servlet application
    → ApplicationStartedEvent
    → ordered ApplicationRunner and CommandLineRunner callbacks
    → ApplicationReadyEvent
    → readiness transitions to accepting traffic in the normal startup path
```

This is a conceptual timeline. Creation of the server and creation of application beans are interleaved during refresh. In the lab, the servlet server initialization event provides the actual listening port before ApplicationStartedEvent. The application runner follows the started event. Ready follows successful completion of the runners.

| Milestone | What is available | Diagnostic value |
|---|---|---|
| ApplicationStartingEvent | Early startup machinery | A component-scanned listener is too late to observe this |
| ApplicationEnvironmentPreparedEvent | The environment exists before the application context | Inspect configuration sources carefully without exposing secrets |
| ApplicationContextInitializedEvent | Initializers ran, sources have not yet been loaded as definitions | Check initializer effects |
| ApplicationPreparedEvent | Definitions have been loaded before refresh | Investigate context setup |
| ServletWebServerInitializedEvent | The embedded servlet server has an actual port | Discover the assigned port after requesting zero |
| ApplicationStartedEvent | Refresh completed, runners have not yet executed | Distinguish startup infrastructure from runner work |
| ApplicationReadyEvent | Runners returned successfully | A useful late milestone for readiness analysis |
| ApplicationFailedEvent | Startup encountered a failure | Inspect the cause chain and preceding events |

Register a listener on SpringApplication before run if you need the earliest events. A bean discovered inside the context cannot observe events that already occurred. ApplicationRunner receives parsed ApplicationArguments, while CommandLineRunner receives the raw string arguments. Use explicit ordering when callbacks depend on an order. An ordered runner cannot fix a missing constructor dependency during refresh.

### 4.2 From a starter to a listening socket

Boot infers the application type from the runtime classpath unless configuration explicitly overrides it. With this lab's servlet stack the default is a servlet web application. When Spring MVC and WebFlux are both present, MVC normally takes precedence. A dedicated reactive application should make the intended stack clear and verify the resulting context.

```text
spring-boot-starter-web
    ├─ Spring MVC and servlet classes
    └─ embedded Tomcat libraries
              ↓
Servlet web application context
              ↓
Servlet server factory configuration
              ↓
TomcatServletWebServerFactory when its conditions match
              ↓
Embedded Tomcat + servlet registrations
              ↓
DispatcherServlet → handler mapping → LabelController → HTTP response
```

The servlet web server application context looks for an appropriate ServletWebServerFactory. With the default embedded Tomcat stack, Boot can supply a Tomcat factory. A custom factory can replace the default. For a small customization, first consider a server property or WebServerFactoryCustomizer so the existing factory and other Boot defaults remain available.

A port binding failure and a missing server factory are different problems. The former means a server tried to listen and could not. The latter means the required infrastructure was unavailable before binding. If `spring.main.web-application-type=none` is intentional, no embedded HTTP listener is expected.

### 4.3 Predict the custom default

The label auto-configuration requires four facts. DispatcherServlet must be visible. The context must be servlet-based. The enabled flag must be absent or match true. No application Labeler may already exist. The following rows assume all unspecified conditions pass.

| Change | Default Labeler | Properties record | Result |
|---|---|---|---|
| No override in an isolated servlet runner | Created | Uses ORD | ORD-7 |
| Packaged application settings | Created | Uses LAB | LAB-7 |
| Prefix OPS and include-version true | Created | Bound to overrides | OPS-7-v1 |
| enabled=false | Absent | Absent | HTTP 503 with no user bean |
| enabled=treu | Absent | Absent | Condition fails without a boolean binding error |
| Application supplies a Labeler | Absent | Absent in this design | User implementation remains |
| Invalid prefix while enabled and no user bean | Creation fails | Validation failure | Context fails to start |
| MVC class hidden or non-web context | Absent | Absent | Default configuration does not apply |

The explicit `havingValue = "true"` matters. With the standard default havingValue, a present value other than false can satisfy the property condition. An explicit expected value narrows the match. A misspelled **key** is a different hazard. With matchIfMissing enabled, `handbook.labels.enabeld=false` leaves the real key absent and the default eligible.

### 4.4 Three mechanisms often confused in interviews

- **Backoff** prevents a conditional default from being registered once a matching user definition is visible.
- **Primary selection** chooses one eligible dependency when several beans already exist. Other beans remain registered.
- **Definition overriding** replaces a definition under the same bean name when overriding is allowed. Boot disables definition overriding by default.

The lab's replacement is named custom, while the default is named defaultLabeler. The default backs off because the application supplies the same capability type. Changing only the method name cannot solve a type-driven condition. Likewise, disabling this default does not remove an independently registered user implementation.

## 5. Implementation

### 5.1 Run the lab

The application is a small label endpoint with an optional default implementation. The minimum experiment is a single context-runner test. The complete exercise starts the packaged application and sends an HTTP request through its embedded server. The reusable configuration lives in the same module as the consumer to keep setup small. Its discovery resource is real.

```text
examples/E02-boot-internals/
  pom.xml
  src/main/java/handbook/
    app/LabelApplication.java
    app/LabelController.java
    app/StartupTrace.java
    labels/Labeler.java
    labels/LabelProperties.java
    labels/LabelAutoConfiguration.java
  src/main/resources/
    application.properties
    META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports
  src/test/java/handbook/
    labels/LabelConditionsTest.java
    app/LabelServerTest.java
```

Start from the handbook root. Ensure both Java and Maven report a JDK 25 installation. The first build requires access to a Maven repository.

```sh
cd examples/E02-boot-internals
java -version
mvn -version
mvn "-Dtest=LabelConditionsTest#absentFlagSelectsDefault" test
mvn clean package
java -jar target/e02-internals-1.0.0.jar --debug --server.address=127.0.0.1 --server.port=0
```

The complete build should report `Tests run: 12, Failures: 0, Errors: 0, Skipped: 0`. One validation test deliberately starts an invalid context. A binding warning for that test is expected. A failing assertion or a failed Maven build needs investigation.

The packaged application stays running. Look for the following four lines among the startup logs. The port varies by run.

```text
E02 server <assigned-port>
E02 started
E02 runner
E02 ready
```

In another terminal, replace PORT with the number printed after E02 server. On Windows use curl.exe to select the command-line client explicitly.

```sh
curl.exe -i http://127.0.0.1:PORT/labels/7
curl.exe -i http://127.0.0.1:PORT/labels/0
curl.exe -i http://127.0.0.1:PORT/labels/abc
```

| HTTP request | Expected status | Reason |
|---|---:|---|
| GET /labels/7 | 200 | String body LAB-7 with packaged defaults |
| GET /labels/0 | 400 | Controller rejects a nonpositive ID |
| GET /labels/abc | 400 | MVC cannot convert the path segment to long |
| GET /labels/7 with default disabled and no custom bean | 503 | Route exists but the optional capability is unavailable |

Stop the foreground application with Ctrl+C. Restart with one of these commands at a time and use the newly assigned port. The first run gives OPS-7-v1. The second returns 503 for a positive ID.

```sh
java -jar target/e02-internals-1.0.0.jar --handbook.labels.prefix=OPS --handbook.labels.include-version=true
java -jar target/e02-internals-1.0.0.jar --debug --handbook.labels.enabled=false
```

The server binds to IPv4 loopback in the packaged settings. This is an unauthenticated local exercise using synthetic identifiers. Do not expose it as a production endpoint.

### 5.2 Dependency and packaging choices

[Open pom.xml](../../examples/E02-boot-internals/pom.xml)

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
    <artifactId>e02-internals</artifactId>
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
        </dependency>
    </dependencies>
    <build>
        <plugins>
            <plugin>
                <groupId>org.springframework.boot</groupId>
                <artifactId>spring-boot-maven-plugin</artifactId>
                <configuration>
                    <mainClass>handbook.app.LabelApplication</mainClass>
                </configuration>
            </plugin>
        </plugins>
    </build>
</project>
```

The verified build used Maven Compiler Plugin 3.14.1, Surefire 3.5.6 and Spring Boot Maven Plugin 3.5.16. The release target is Java 25. Boot 3.5.16 itself supports Java 17 through 25. A Java 21 runtime would require a compatible compilation target. Java 8 cannot run Boot 3.5.

The repackage goal produces an executable archive with application classes, nested dependency JARs and Boot launcher support. Inspect what was shipped instead of inferring it from the POM.

```sh
mvn dependency:tree
jar tf target/e02-internals-1.0.0.jar
```

The verified archive included the following entries. Use a substring search for the imports filename because resource placement can vary with the packaging layout.

```text
BOOT-INF/classes/application.properties
BOOT-INF/classes/handbook/labels/LabelAutoConfiguration.class
META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports
BOOT-INF/lib/spring-boot-autoconfigure-3.5.16.jar
BOOT-INF/lib/tomcat-embed-core-10.1.55.jar
```

### 5.3 Define the capability and bind its configuration

[Open Labeler.java](../../examples/E02-boot-internals/src/main/java/handbook/labels/Labeler.java)

```java
package handbook.labels;

@FunctionalInterface
public interface Labeler {
    String label(long id);
}
```

[Open LabelProperties.java](../../examples/E02-boot-internals/src/main/java/handbook/labels/LabelProperties.java)

```java
package handbook.labels;

import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("handbook.labels")
public record LabelProperties(
        @DefaultValue("ORD") @Pattern(regexp = "[A-Z]{2,8}") String prefix,
        @DefaultValue("false") boolean includeVersion) {}
```

The functional interface keeps the controller independent of the formatting algorithm. A single-constructor record supports constructor binding when registered as configuration properties. @DefaultValue supplies a value when the property is absent. @Validated activates validation and the Jakarta constraint rejects lower-case, numeric or incorrectly sized prefixes. A supplied invalid value does not automatically revert to the default.

The prefix is a configuration value shared by all requests. A per-customer value should come from an authorized request or tenant-specific source. Replacing the singleton's properties for each request would introduce shared mutable state.

### 5.4 Register the default through Boot

[Open LabelAutoConfiguration.java](../../examples/E02-boot-internals/src/main/java/handbook/labels/LabelAutoConfiguration.java)

```java
package handbook.labels;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.web.servlet.DispatcherServlet;

@AutoConfiguration
@ConditionalOnClass(DispatcherServlet.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(prefix = "handbook.labels", name = "enabled",
        havingValue = "true", matchIfMissing = true)
@ConditionalOnMissingBean(Labeler.class)
@EnableConfigurationProperties(LabelProperties.class)
public class LabelAutoConfiguration {
    @Bean
    Labeler defaultLabeler(LabelProperties properties) {
        String suffix = properties.includeVersion() ? "-v1" : "";
        return id -> properties.prefix() + "-" + id + suffix;
    }
}
```

All four conditions guard the **class**. If a user supplies a Labeler, the default method and the @EnableConfigurationProperties registration are both skipped in this lab. Moving only @ConditionalOnMissingBean to the method would leave the class eligible and could still cause the properties object to bind and fail validation. Choose the placement based on which objects should remain active.

The classpath resource has a long, exact name. Save it under src/main/resources/META-INF/spring without a .txt extension.

[Open org.springframework.boot.autoconfigure.AutoConfiguration.imports](../../examples/E02-boot-internals/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports)

```text
handbook.labels.LabelAutoConfiguration
```

In a published library, this file travels inside the auto-configuration JAR. A starter can depend on that JAR and bring in common dependencies. The sample keeps both sides in one project and does not publish a starter artifact.

### 5.5 Assemble the application

[Open LabelApplication.java](../../examples/E02-boot-internals/src/main/java/handbook/app/LabelApplication.java)

```java
package handbook.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(proxyBeanMethods = false)
public class LabelApplication {
    public static void main(String[] args) {
        SpringApplication.run(LabelApplication.class, args);
    }
}
```

[Open application.properties](../../examples/E02-boot-internals/src/main/resources/application.properties)

```properties
server.address=127.0.0.1
server.port=0
handbook.labels.prefix=LAB
```

The explicit prefix overrides the record default. No enabled key is present, so matchIfMissing applies. Changing an environment variable in a different terminal does not reconfigure an already running process. Restart for each launch experiment.

[Open LabelController.java](../../examples/E02-boot-internals/src/main/java/handbook/app/LabelController.java)

```java
package handbook.app;

import handbook.labels.Labeler;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class LabelController {
    private final Optional<Labeler> labeler;

    LabelController(Optional<Labeler> labeler) {
        this.labeler = labeler;
    }

    @GetMapping("/labels/{id}")
    ResponseEntity<String> label(@PathVariable("id") long id) {
        if (id <= 0) return ResponseEntity.badRequest().body("positive ID required");
        return labeler.map(service -> ResponseEntity.ok(service.label(id)))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                        .body("labels unavailable"));
    }
}
```

The controller intentionally remains discoverable when Labeler is absent. Optional handles absence. It cannot resolve two conflicting unqualified implementations. Returning 503 is this lab's business decision. A mandatory capability could use a required constructor dependency and fail startup instead. An endpoint that should disappear entirely could be registered conditionally with its configuration.

The endpoint performs a pure string transformation. There is no transaction manager, persistence operation, AOP requirement or remote call. Boot auto-configuration does not make arbitrary method calls transactional. E03 considers when a call actually passes through an advised proxy.

### 5.6 Observe the startup sequence

[Open StartupTrace.java](../../examples/E02-boot-internals/src/main/java/handbook/app/StartupTrace.java)

```java
package handbook.app;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.boot.web.servlet.context.ServletWebServerInitializedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
class StartupTrace implements ApplicationRunner {
    private final List<String> steps = new CopyOnWriteArrayList<>();

    private void record(String step) {
        steps.add(step);
        System.out.println("E02 " + step);
    }

    @EventListener
    void server(ServletWebServerInitializedEvent event) {
        record("server " + event.getWebServer().getPort());
    }

    @EventListener
    void started(ApplicationStartedEvent event) { record("started"); }

    @Override public void run(ApplicationArguments args) { record("runner"); }

    @EventListener
    void ready(ApplicationReadyEvent event) { record("ready"); }

    List<String> steps() { return List.copyOf(steps); }
}
```

The listener stores only four milestone labels in this single-context application. A snapshot is exposed to the tests. The assigned port comes from the server event because the configured value remains zero. An event listener in a parent context may also see events propagated from child contexts. Applications with multiple contexts should check the source before treating every event as another startup of the same server.

The application runner is deliberately trivial. A real runner that blocks for a minute delays ApplicationReadyEvent while a port may already be listening. Use a readiness policy that reflects the application's actual dependencies. Testing TCP connection success alone cannot establish readiness.

## 6. Alternatives and trade-offs

| Requirement | Suitable approach | Cost or boundary |
|---|---|---|
| One application owns all wiring | Explicit @Configuration with @Bean or @Import | Straightforward ownership. Consumers must deliberately import it |
| A library should supply replaceable defaults | @AutoConfiguration, imports metadata and conditions | Requires compatibility tests across dependency and property combinations |
| Several related settings | Typed @ConfigurationProperties with validation | Requires registration and an agreed policy for invalid or unknown input |
| One isolated value or expression | @Value at a narrow boundary | Scattered strings become harder to document and validate as a group |
| Change a port or timeout supported by Boot | External configuration | A higher-precedence source may override the intended value |
| Change one server behavior programmatically | WebServerFactoryCustomizer | Review ordering with other customizers |
| Replace the entire server factory | Explicit factory bean | Own the consequences of backing off the default |
| Disable an unwanted Boot configuration | A documented exclusion or feature-specific switch | Removing one default can leave downstream dependencies unsatisfied |

For a property that controls whether a default is available, a condition may be enough. For a property that **must reject invalid values**, bind and validate it independently of the condition that might prevent binding. A critical operational switch deserves tests for missing, malformed, explicit true and explicit false values.

A servlet application can replace its default embedded container by excluding the default container dependency and supplying another supported server starter. Verify both the dependency tree and the running server. An enterprise deployment to an external servlet container has different packaging and startup responsibilities. This lab exercises only an executable JAR with embedded Tomcat.

## 7. Production considerations

### 7.1 A diagnostic sequence for missing beans

1. **Identify the missing capability.** Record the requested type and qualifiers. Determine whether the failure is absence, ambiguity, binding or a later initialization exception.
2. **Inspect the actual artifact.** Compare the runtime dependency tree, packaged classes and imports resources. A source file or an IDE library entry does not prove it shipped.
3. **Check the application type and discovery path.** Confirm the application package, explicit imports, web mode, exclusions and active configuration sources.
4. **Read the condition report.** Start with `--debug` in a controlled environment. Search for the fully qualified configuration or its simple class name. Inspect positive matches, negative matches and exclusions. If the candidate is entirely absent, investigate discovery first.
5. **Inspect the selected bean.** A positive class-level match does not prove every method contributed a result. Check actual bean names and types plus the deepest startup cause.
6. **Reproduce the smallest failing input.** Use a context runner for a condition or binding question. Use full startup and HTTP for classpath discovery, server initialization and request behavior.

In the verified enabled JAR, the report included `LabelAutoConfiguration matched` and a matching enabled property. With `--handbook.labels.enabled=false`, the condition reported a different value for enabled. The corresponding responses changed from 200 to 503. A negative match is often the intended result of a correct configuration.

### 7.2 Operations and security

- **Configuration provenance.** Record active profiles, artifact version and safe configuration origins. Compare actual effective values for non-sensitive settings. Avoid dumping secrets, request data or full environment mappings to shared logs.
- **Readiness.** Monitor time to context refresh, server initialization, runner completion and readiness separately. Keep startup calls bounded. Decide which external failures should stop startup and which permit degraded operation.
- **Management endpoints.** In an application that includes Actuator, the conditions endpoint can help inspect evaluation outcomes. Restrict access and exposure deliberately. This project contains no Actuator dependency or management endpoint.
- **Deployment.** Loopback and port zero suit this workstation lab. A deployed container needs an intentional network binding, service discovery and traffic routing policy. A fixed port can fail during startup if another process already owns it.
- **Upgrade testing.** A new transitive library can enable a configuration even when application code is untouched. Test both the defaults and the backoff paths on each dependency upgrade. Inspect unexpected bean count, startup duration and listening endpoints.
- **Scope of the evidence.** A local startup trace shows event ordering for this application. It supplies no throughput, latency or production availability guarantee. Use profiling or startup instrumentation against the deployed configuration before optimizing.

## 8. Interview questions and answers

### 1. What actually happens when SpringApplication.run executes?

Boot prepares its environment, determines the application context to use, registers the primary configuration and refreshes the context. During refresh, Spring processes configuration classes, discovers application components and evaluates auto-configuration candidates. A servlet application initializes its embedded server. Boot then publishes its started event, invokes runners and publishes the ready event after successful completion.

### 2. What does a starter do that the dependency BOM does not?

A starter brings a group of dependencies into the project. A BOM coordinates versions for dependencies when used. The Maven plugin handles build operations such as repackaging. I check the dependency tree when a library is missing, then inspect auto-configuration if the library is present but the service is absent.

### 3. Why can an auto-configuration outside the scan root still load?

Boot uses imports metadata for auto-configuration discovery. Component scanning is a separate path for application classes. In this example the app package contains the controller while the labels package is outside it. The full application finds LabelAutoConfiguration through its imports entry.

### 4. How does Boot back off when I provide my own bean?

A default guarded by @ConditionalOnMissingBean is eligible only when a matching bean is absent from the definitions considered so far. Application configuration is normally processed before deferred auto-configuration. I expose an accurate bean return type and test that my replacement exists while the default definition is absent.

### 5. Why can a property typo produce a healthy but incorrectly configured application?

A misspelled value can fail a condition without a binding exception. A misspelled key can make the intended property appear absent and trigger matchIfMissing. In this lab, treu disables the default while an unknown key can leave the default enabled. If invalid settings must halt startup, I arrange unconditional validation for those settings.

### 6. How does Boot know which embedded server to use?

The type of web application and the runtime classpath determine eligible server configurations. The servlet starter includes Tomcat by default. When the servlet conditions match and a suitable factory has not been supplied, Boot can register its Tomcat factory. I verify the actual server at runtime because excluding dependencies or supplying a custom factory changes the result.

### 7. How can a server listen before the application is ready?

The web server initializes during context refresh. Boot runs application and command-line runners afterwards. A slow runner can leave a listening socket while required startup work is pending. I use an application readiness signal and investigate runner duration instead of treating socket reachability as completion.

### 8. Why would an isolated context test pass while the application fails?

A context runner may register the candidate explicitly and supply its own property values. That bypasses imports discovery and may omit actual config data, unrelated beans and the embedded server. I keep the focused test for the condition and add a full launch test for the integration boundary.

### 9. Should I use @Primary to replace a default?

If the library offers a missing-bean condition, supplying the intended implementation can prevent default registration. Primary is useful when several implementations intentionally coexist and one should win single-value injection. It does not remove the others or stop them from appearing in collections.

### 10. How would you design a reusable Boot integration?

I would define a small capability interface and typed properties, isolate optional dependencies, publish an auto-configuration through the imports resource and document the user override. I would test absent libraries, web modes, property switches, invalid input and custom beans. A consumer test would verify that the packaged library is actually discovered without component scanning.

## 9. Production scenarios

### 1. A service works from the IDE but the executable JAR has no labeler. Where do you start?

Compare the artifacts and launch arguments. Inspect the JAR for the configuration class, imports metadata and dependencies. Check whether assembly excluded resources or merged several metadata files incorrectly. Launch the packaged artifact with debug reporting. A candidate missing from the report points toward discovery. A negative match points toward a specific condition.

### 2. A deployment changed the feature switch to false, yet labels still work. Is Boot ignoring the switch?

Find all Labeler definitions. The switch in this design gates only the library default. A user bean can still implement the capability. If the requirement is a global shutdown switch, enforce it at a boundary all implementations must traverse. Test with a custom bean present before promising operational disablement.

### 3. A service starts in staging but fails in production with a binding exception. What should be compared?

Check which conditions activated the configuration, which sources supplied the prefix and whether the validation provider is present. Staging may have disabled the default or supplied a replacement that skipped binding. Reproduce with sanitized values from the effective production configuration. Fix the invalid source instead of suppressing validation globally.

### 4. An orchestrator sends traffic while startup data is still loading. How would you investigate?

Correlate the assigned-port event, started event, runner timings and ready event with the first routed request. If the probe checks only an open port, replace it with a readiness check that reflects the required data. If a runner submits background work and immediately returns, Boot can consider the runner complete while the work continues. Model readiness for that background dependency explicitly.

## 10. Solved problems

### 10.1 Supply a replaceable default without bean overriding

**Problem.** Supply a default Labeler to servlet applications. A consumer that provides its own implementation must get exactly its bean. The consumer should not need to use the default's bean name or enable overriding.

**Solution.** The class-level missing-bean condition in §5.4 inspects the capability type. Register a user bean named custom before applying the auto-configuration. In the test below, custom returns OWN-7 even with invalid settings for the default. Assert both that custom works and that defaultLabeler and its bound properties are absent.

**Walkthrough.** A primary marker could cause one bean to win injection while leaving another alive. Counting definitions and checking the default's absence distinguishes true backoff from preference.

### 10.2 Separate a failed condition from a binding failure

**Problem.** An operator sets `handbook.labels.prefix=bad`. In one run startup fails. In a second run the same value causes no failure. Reproduce both outcomes and explain the difference.

**Solution.** With the default active, the regular expression rejects the lowercase prefix. The failed context contains a BindValidationException in its cause chain. With enabled=false, the entire configuration is skipped and the same prefix is never bound here. Inspect ConditionEvaluationReport to show that the configuration did not fully match. A spelling error in enabled is tested separately.

**Design follow-up.** For fail-fast validation independent of feature selection, put the typed switch and shared validation rules in a separately registered properties definition. Be explicit about whether inactive provider credentials or optional endpoints must also be valid. Unconditional registration changes what consumers with custom implementations must supply.

### 10.3 Verify an optional dependency and the web application boundary

**Problem.** Prevent the configuration from appearing in a non-web process or when MVC is missing, even though the development project's test classpath contains MVC.

**Solution.** Use a regular ApplicationContextRunner to remove the servlet context condition and a FilteredClassLoader in a WebApplicationContextRunner to hide DispatcherServlet. Verify that both contexts remain healthy without a default Labeler. These runners exercise configuration conditions without binding a real port.

The complete nine-test suite for the first three problems follows.

[Open LabelConditionsTest.java](../../examples/E02-boot-internals/src/test/java/handbook/labels/LabelConditionsTest.java)

```java
package handbook.labels;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.web.servlet.DispatcherServlet;

import static org.assertj.core.api.Assertions.assertThat;

class LabelConditionsTest {
    private final AutoConfigurations config = AutoConfigurations.of(LabelAutoConfiguration.class);
    private final WebApplicationContextRunner web =
            new WebApplicationContextRunner().withConfiguration(config);

    @Test
    void absentFlagSelectsDefault() {
        web.run(ctx -> {
            assertThat(ctx).hasSingleBean(Labeler.class);
            assertThat(ctx.getBean(Labeler.class).label(7)).isEqualTo("ORD-7");
        });
    }

    @Test
    void explicitEnableAndRelaxedBinding() {
        web.withPropertyValues("handbook.labels.enabled=true", "handbook.labels.prefix=OPS",
                "handbook.labels.include-version=true").run(ctx ->
                assertThat(ctx.getBean(Labeler.class).label(7)).isEqualTo("OPS-7-v1"));
    }

    @Test
    void disabledSkipsTheWholeConfiguration() {
        web.withPropertyValues("handbook.labels.enabled=false", "handbook.labels.prefix=bad")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed().doesNotHaveBean(Labeler.class)
                            .doesNotHaveBean(LabelProperties.class);
                    var report = ConditionEvaluationReport.get(ctx.getBeanFactory());
                    var outcomes = report.getConditionAndOutcomesBySource()
                            .get(LabelAutoConfiguration.class.getName());
                    assertThat(outcomes).isNotNull();
                    assertThat(outcomes.isFullMatch()).isFalse();
                });
    }

    @Test
    void misspelledFlagValueDoesNotMatchTrue() {
        web.withPropertyValues("handbook.labels.enabled=treu")
                .run(ctx -> assertThat(ctx).hasNotFailed().doesNotHaveBean(Labeler.class));
    }

    @Test
    void applicationBeanWinsEvenWithInvalidDefaultSettings() {
        web.withBean("custom", Labeler.class, () -> id -> "OWN-" + id)
                .withPropertyValues("handbook.labels.prefix=bad")
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(Labeler.class)
                            .doesNotHaveBean("defaultLabeler").doesNotHaveBean(LabelProperties.class);
                    assertThat(ctx.getBean(Labeler.class).label(7)).isEqualTo("OWN-7");
                });
    }

    @Test
    void explicitDisableDoesNotRemoveAnApplicationBean() {
        web.withBean("custom", Labeler.class, () -> id -> "OWN-" + id)
                .withPropertyValues("handbook.labels.enabled=false")
                .run(ctx -> assertThat(ctx.getBean(Labeler.class).label(7)).isEqualTo("OWN-7"));
    }

    @Test
    void invalidPrefixFailsValidationWhenActive() {
        web.withPropertyValues("handbook.labels.prefix=bad").run(ctx -> {
            assertThat(ctx).hasFailed();
            assertThat(ctx.getStartupFailure()).hasRootCauseInstanceOf(BindValidationException.class);
        });
    }

    @Test
    void nonWebContextBacksOff() {
        new ApplicationContextRunner().withConfiguration(config)
                .run(ctx -> assertThat(ctx).hasNotFailed().doesNotHaveBean(Labeler.class));
    }

    @Test
    void missingMvcClassBacksOff() {
        web.withClassLoader(new FilteredClassLoader(DispatcherServlet.class))
                .run(ctx -> assertThat(ctx).hasNotFailed().doesNotHaveBean(Labeler.class));
    }
}
```

Run the focused suite from the lab directory.

```sh
mvn "-Dtest=LabelConditionsTest" test
```

The isolated runner explicitly imports the candidate through AutoConfigurations.of. It does not automatically run the full SpringApplication config-data pipeline. That is why absentFlagSelectsDefault expects ORD-7. The runner avoids network startup and isolates each condition. It cannot prove that the imports resource is present.

### 10.4 Prove discovery, configuration precedence and HTTP behavior

**Problem.** A direct registration test can pass even if the imports filename is wrong. Verify the real entry point without explicitly importing the custom configuration. Confirm the port event precedes runner completion and distinguish a missing labeler from a missing HTTP route.

**Solution.** Start SpringApplication with the actual application class on IPv4 loopback at port zero. Query the assigned port from the context. Assert the bean name, event sequence, successful output, invalid inputs, command-line override and disabled response. Each run closes its own context and HTTP client.

[Open LabelServerTest.java](../../examples/E02-boot-internals/src/test/java/handbook/app/LabelServerTest.java)

```java
package handbook.app;

import handbook.labels.Labeler;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootVersion;
import org.springframework.core.SpringVersion;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

class LabelServerTest {
    private static HttpResponse<String> get(int port, String id) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/labels/" + id))
                .timeout(Duration.ofSeconds(5)).GET().build();
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    private static ServletWebServerApplicationContext start(String... args) {
        return (ServletWebServerApplicationContext) SpringApplication.run(LabelApplication.class, args);
    }

    @Test
    void discoversImportsAndListensOnLoopback() throws Exception {
        try (var context = start("--server.address=127.0.0.1", "--server.port=0")) {
            int port = context.getWebServer().getPort();
            assertThat(context.getBeansOfType(Labeler.class)).containsOnlyKeys("defaultLabeler");
            assertThat(context.getBean(StartupTrace.class).steps())
                    .containsExactly("server " + port, "started", "runner", "ready");
            var result = get(port, "7");
            assertThat(result.statusCode()).isEqualTo(200);
            assertThat(result.body()).isEqualTo("LAB-7");
            assertThat(get(port, "0").statusCode()).isEqualTo(400);
            assertThat(get(port, "abc").statusCode()).isEqualTo(400);
            System.out.println("Lab runtime " + Runtime.version() + " Boot "
                    + SpringBootVersion.getVersion() + " Framework " + SpringVersion.getVersion());
        }
    }

    @Test
    void commandLineOverridesPackagedPrefix() throws Exception {
        try (var context = start("--server.address=127.0.0.1", "--server.port=0",
                "--handbook.labels.prefix=OPS", "--handbook.labels.include-version=true")) {
            int port = context.getWebServer().getPort();
            assertThat(get(port, "7").body()).isEqualTo("OPS-7-v1");
        }
    }

    @Test
    void disabledDefaultKeepsRouteButReturnsUnavailable() throws Exception {
        try (var context = start("--server.address=127.0.0.1", "--server.port=0",
                "--handbook.labels.enabled=false")) {
            assertThat(context.getBeansOfType(Labeler.class)).isEmpty();
            var result = get(context.getWebServer().getPort(), "7");
            assertThat(result.statusCode()).isEqualTo(503);
            assertThat(result.body()).isEqualTo("labels unavailable");
        }
    }
}
```

Run the integration suite from the lab directory.

```sh
mvn "-Dtest=LabelServerTest" test
```

**Walkthrough.** The first context loads LAB from the packaged settings. The second supplies OPS and enables the version suffix. The third disables the default. The same mapping still responds with 503 because the controller accepts an empty Optional. A 404 would suggest a different problem, such as a missing route or an incorrect path. The two 400 checks cover separate stages of request handling.

The integration test starts the application from the Maven test classpath. A separate packaged-JAR run is still useful because resource processing and dependency scopes can change the runtime artifact. The archive and HTTP checks in §5 covered that extra boundary.

## 11. Quick revision

| Interview cue | Key distinction | Evidence |
|---|---|---|
| Starter versus BOM | Dependencies versus managed versions | Maven dependency tree |
| Scan versus auto-configuration | Package discovery versus imports metadata | Main package and archive contents |
| Missing bean versus ambiguous bean | Registration versus selection | Condition report and candidate names |
| Backoff versus primary | Skip a definition versus prefer one candidate | Check bean count and names |
| Binding versus condition | Validating typed values versus deciding eligibility | Active class and deepest validation cause |
| Configured port versus actual port | Zero requests allocation | Server initialization event |
| Started versus ready | Runners execute in between | Ordered event trace |
| Focused versus integrated test | Explicit candidate versus actual discovery | Context runner, real HTTP test and packaged JAR |

**Opening answer.** “I separate the build-time classpath, definition discovery, condition evaluation, dependency injection and startup lifecycle. Each stage has a different diagnostic tool.”

**Design defense.** “The default backs off by type. A replacement can have its own name. I keep auto-configuration outside the application scan and test discovery from the actual entry point.”

**Failure argument.** “A missing default can be intentional. I first establish whether the candidate was discovered, then which condition failed, then whether the consuming API still has a valid contract.”

## 12. References

- Spring Boot 3.5 [system requirements](https://docs.spring.io/spring-boot/3.5/system-requirements.html) and [build systems and starters](https://docs.spring.io/spring-boot/3.5/reference/using/build-systems.html) document the compatible platform and dependency model.
- [Structuring application code](https://docs.spring.io/spring-boot/3.5/reference/using/structuring-your-code.html), [@SpringBootApplication](https://docs.spring.io/spring-boot/3.5/reference/using/using-the-springbootapplication-annotation.html) and [auto-configuration](https://docs.spring.io/spring-boot/3.5/reference/using/auto-configuration.html) cover application discovery and diagnostics.
- [Creating auto-configuration](https://docs.spring.io/spring-boot/3.5/reference/features/developing-auto-configuration.html) explains imports metadata, conditions and context runners. The API documents [@ConditionalOnProperty](https://docs.spring.io/spring-boot/3.5/api/java/org/springframework/boot/autoconfigure/condition/ConditionalOnProperty.html) and [@ConditionalOnMissingBean](https://docs.spring.io/spring-boot/3.5/api/java/org/springframework/boot/autoconfigure/condition/ConditionalOnMissingBean.html).
- [SpringApplication](https://docs.spring.io/spring-boot/3.5/reference/features/spring-application.html) and [externalized configuration](https://docs.spring.io/spring-boot/3.5/reference/features/external-config.html) describe the startup timeline, precedence and binding. The [application properties appendix](https://docs.spring.io/spring-boot/3.5/appendix/application-properties/index.html) lists Boot defaults.
- [Servlet web applications](https://docs.spring.io/spring-boot/3.5/reference/web/servlet.html), [embedded servers](https://docs.spring.io/spring-boot/3.5/how-to/webserver.html) and [executable JAR layout](https://docs.spring.io/spring-boot/3.5/specification/executable-jar/nested-jars.html) cover runtime assembly.
- [Testing Boot applications](https://docs.spring.io/spring-boot/3.5/reference/testing/spring-boot-applications.html) and [Actuator endpoints](https://docs.spring.io/spring-boot/3.5/reference/actuator/endpoints.html) cover additional verification and operational choices.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · E01 — Spring IoC and dependency injection](E01-spring-ioc-and-dependency-injection.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**E02 generated.** Next is **E03 — AOP and proxies** (P0). Use `NEXT` to generate E03 or `READ AND NEXT` to confirm E02 as read and generate E03.

**Verification.** Maven 3.9.9 built the project using Temurin 25.0.5.1+2 with release 25 and no preview features. The runtime reported Boot 3.5.16, Framework 6.2.19 and Tomcat 10.1.55. Nine focused tests and three real servlet-server tests passed. The executable JAR was inspected and launched separately with debug reporting. Loopback requests returned 200 with LAB-7 when explicitly enabled and 503 with labels unavailable when disabled. No remote services, production endpoints or performance benchmarks were used.
