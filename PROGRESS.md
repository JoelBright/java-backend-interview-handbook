# Java backend interview handbook

**31 of 68 chapters generated · 31 validated · 37 remaining · 0 read**

Next to read is [A01](chapters/A-core-java/A01-java-execution-and-language-fundamentals.md). First incomplete is [E05 — Spring Data JPA and Hibernate](chapters/E-spring-framework-and-boot/E05-spring-data-jpa-and-hibernate.md). Last completed is [E04](chapters/E-spring-framework-and-boot/E04-spring-mvc-and-rest-apis.md).

[Handbook](README.md) · [Master plan](Java_Spring_Boot_Microservices_Interview_Master_Plan.md) · [Project instructions](AGENTS.md) · [Goal and state definitions](GOALS.md) · [Java 25 updates](#java-25-lts-updates)

## Recovery checkpoint

**2026-12-17 · Preparation only · E05 IN PROGRESS.** No autonomous run started during this handoff. Resume only under an explicitly activated Goal or a direct generation request. The last completed chapter commit was `ceb63a5` on `main`. The preparation checkpoint includes the E05 draft and lab. Use `git status -sb -uall` and `git log -3 --oneline` to identify newer local work and verify sync against `origin/main`.

- **Saved text** · [E05 draft](chapters/E-spring-framework-and-boot/E05-spring-data-jpa-and-hibernate.md) contains sections 1–4 and the opening of section 5 through “Complete build, mappings and repository”. The last sentence ends “For a deployed service use reviewed migrations and schema validation.” No lab listing has been inserted yet.
- **Saved implementation** · [Maven build](examples/E05-spring-data-jpa-and-hibernate/pom.xml), [test configuration](examples/E05-spring-data-jpa-and-hibernate/src/test/resources/application.properties), four Java types in [handbook.sales](examples/E05-spring-data-jpa-and-hibernate/src/main/java/handbook/sales/) and [SalesTest](examples/E05-spring-data-jpa-and-hibernate/src/test/java/handbook/sales/SalesTest.java). All seven files exist. Reuse them.
- **Next exact edit** · Continue section 5 after its final paragraph with the existing build, properties, Sale, SaleLine, Summary and Sales listings. Use SalesTest for the worked solutions. Finish sections 6–13 with references, the future LTS marker and verification. Reconcile every E05 topic, compare all seven files and run the final full suite. Update E04 navigation, README and this tracker only when E05 is complete. E06 has no draft.
- **Environment** · Maven 3.9.9 ran with Temurin 25.0.5.1+2 selected for the process. The default Maven JVM was 21. Check the JDK again after restart. The test URL uses Testcontainers and PostgreSQL 17-bookworm. Confirm isolated Docker resources and no external datasource override before any run. Test setup recreates tables and truncates data.
- **Evidence** · `mvn -f examples/E05-spring-data-jpa-and-hibernate/pom.xml clean verify` passed 9 tests with zero failures, errors or skips on PostgreSQL 17.10. Boot 3.5.16, Spring Data JPA 3.5.13, Hibernate ORM 6.6.53.Final, pgJDBC 42.7.11 and Testcontainers 1.21.4. Checks covered identity and dirty checking, detached merge, rollback after flush, orphan and cascade deletion, detached lazy access, three read plans, stale writes, a NOWAIT lock conflict and inserts.
- **Measurements** · Lazy reads, fetch join and DTO projection prepared 4, 1 and 1 statements for line counts 2, 1 and 0. The projection loaded zero entities. The conflicting lock produced SQLSTATE `55P03`. A subsequent focused `SalesTest#chunkedInsert` run with `-Dlogging.level.org.hibernate.orm.jdbc.batch=TRACE` verified 35 inserts in three JDBC batches of 16, 16 and 3. The focused report replaces the earlier suite report locally. These are test observations, not throughput estimates.
- **Sources checked for the unfinished references** · [JPA 3.1](https://jakarta.ee/specifications/persistence/3.1/jakarta-persistence-spec-3.1), [Hibernate 6.6](https://docs.hibernate.org/orm/6.6/userguide/html_single/Hibernate_User_Guide.html), [persisting entities](https://docs.spring.io/spring-data/jpa/reference/3.5/jpa/entity-persistence.html), [locking](https://docs.spring.io/spring-data/jpa/reference/3.5/jpa/locking.html), [projections](https://docs.spring.io/spring-data/jpa/reference/repositories/projections.html), [query methods](https://docs.spring.io/spring-data/jpa/reference/3.5/jpa/query-methods.html), [PostgreSQL locking](https://www.postgresql.org/docs/17/explicit-locking.html) and [Testcontainers JDBC](https://java.testcontainers.org/modules/databases/jdbc/).

## Audit baseline

The recovery check matched all 68 IDs, titles and priorities in order, verified the 31 completed README entries and resolved 465 local references. The only unfinished links were the draft E05 anchors for sections 8, 10 and 11. Resolve these when writing the corresponding sections. Raw E05 logs remain local under the lab directory as `e05-full-build.log` and `e05-batch-trace.log`. The durable results above travel with Git.

At preparation, 31 chapters were COMPLETED AND VALIDATED, 0 COMPLETED BUT NOT VALIDATED, 1 IN PROGRESS, 36 NOT STARTED and 0 BLOCKED. The table below is the live record. Generated and Read remain separate. An activated Goal continues automatically. Manual `NEXT` still requests one chapter. Only explicit confirmation changes Read.

- **A01–D05** · Reviewed the numbered sections, embedded Java examples, LTS markers and chapter verification records. Original execution evidence is preserved in each chapter. [Java 25 maintenance evidence](LTS_UPDATES.md#java-25-verification-record) covers 40 earlier programs plus five new ones. B06 records separate preview testing.
- **E01–E04** · All 33 lab files matched their chapter listings. Recorded full suite counts were 12, 12, 10 and 17. Some local reports reflect later focused runs. Chapter verification records distinguish application runs, HTTP checks and illustrative cases.
- **Scope** · Historical validation is credited where the chapter documents successful checks. This audit did not rerun all prior programs or independently revalidate every historical claim. Reopen only specific deficiencies or stale evidence. E05 tests passed but its chapter remains incomplete.

## Volume A — Core Java and language foundations

**8 of 8 chapters generated · 0 of 8 read**

| ID | Chapter | Priority | Generated | Read | Status |
|---|---|:---:|:---:|:---:|---|
| A01 | [Java execution and language fundamentals](chapters/A-core-java/A01-java-execution-and-language-fundamentals.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| A02 | [OOP and object contracts](chapters/A-core-java/A02-oop-and-object-contracts.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| A03 | [Strings and exception handling](chapters/A-core-java/A03-strings-and-exception-handling.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| A04 | [Generics and type system](chapters/A-core-java/A04-generics-and-type-system.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| A05 | [Collections and internals](chapters/A-core-java/A05-collections-and-internals.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| A06 | [Functional Java and Streams](chapters/A-core-java/A06-functional-java-and-streams.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| A07 | [Java 8 to 25 evolution](chapters/A-core-java/A07-java-8-to-25-evolution.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| A08 | [Reflection, annotations and I/O](chapters/A-core-java/A08-reflection-annotations-and-io.md) | P1 | Yes | No | COMPLETED AND VALIDATED |

## Volume B — JVM, concurrency and performance

**7 of 7 chapters generated · 0 of 7 read**

| ID | Chapter | Priority | Generated | Read | Status |
|---|---|:---:|:---:|:---:|---|
| B01 | [JVM architecture and memory](chapters/B-jvm-concurrency/B01-jvm-architecture-and-memory.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| B02 | [Garbage collection and tuning](chapters/B-jvm-concurrency/B02-garbage-collection-and-tuning.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| B03 | [Java Memory Model and thread safety](chapters/B-jvm-concurrency/B03-java-memory-model-and-thread-safety.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| B04 | [Concurrent collections and synchronization](chapters/B-jvm-concurrency/B04-concurrent-collections-and-synchronization.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| B05 | [Executors and asynchronous programming](chapters/B-jvm-concurrency/B05-executors-and-asynchronous-programming.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| B06 | [Virtual threads and concurrency choices](chapters/B-jvm-concurrency/B06-virtual-threads-and-concurrency-choices.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| B07 | [Performance investigation](chapters/B-jvm-concurrency/B07-performance-investigation.md) | P1 | Yes | No | COMPLETED AND VALIDATED |

## Volume C — Coding interview patterns

**7 of 7 chapters generated · 0 of 7 read**

| ID | Chapter | Priority | Generated | Read | Status |
|---|---|:---:|:---:|:---:|---|
| C01 | [Complexity, arrays and hashing](chapters/C-coding-patterns/C01-complexity-arrays-and-hashing.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| C02 | [Strings, pointers and windows](chapters/C-coding-patterns/C02-strings-pointers-and-windows.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| C03 | [Linked lists, stacks and queues](chapters/C-coding-patterns/C03-linked-lists-stacks-and-queues.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| C04 | [Sorting, search, heaps and intervals](chapters/C-coding-patterns/C04-sorting-search-heaps-and-intervals.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| C05 | [Trees, graphs and backtracking](chapters/C-coding-patterns/C05-trees-graphs-and-backtracking.md) | P1 | Yes | No | COMPLETED AND VALIDATED |
| C06 | [Dynamic programming and greedy](chapters/C-coding-patterns/C06-dynamic-programming-and-greedy.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| C07 | [Java Streams coding and SQL-style aggregation](chapters/C-coding-patterns/C07-java-streams-coding-and-sql-style-aggregation.md) | P0 | Yes | No | COMPLETED AND VALIDATED |

## Volume D — Software design and low-level design

**5 of 5 chapters generated · 0 of 5 read**

| ID | Chapter | Priority | Generated | Read | Status |
|---|---|:---:|:---:|:---:|---|
| D01 | [SOLID and design principles](chapters/D-software-design/D01-solid-and-design-principles.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| D02 | [Creational and structural patterns](chapters/D-software-design/D02-creational-and-structural-patterns.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| D03 | [Behavioral patterns](chapters/D-software-design/D03-behavioral-patterns.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| D04 | [Application architecture](chapters/D-software-design/D04-application-architecture.md) | P1 | Yes | No | COMPLETED AND VALIDATED |
| D05 | [LLD interview case studies](chapters/D-software-design/D05-lld-interview-case-studies.md) | P0 | Yes | No | COMPLETED AND VALIDATED |

## Volume E — Spring Framework and Spring Boot

**4 of 11 chapters generated · 0 of 11 read**

| ID | Chapter | Priority | Generated | Read | Status |
|---|---|:---:|:---:|:---:|---|
| E01 | [Spring IoC and dependency injection](chapters/E-spring-framework-and-boot/E01-spring-ioc-and-dependency-injection.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| E02 | [Spring Boot internals](chapters/E-spring-framework-and-boot/E02-spring-boot-internals.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| E03 | [AOP and proxies](chapters/E-spring-framework-and-boot/E03-aop-and-proxies.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| E04 | [Spring MVC and REST APIs](chapters/E-spring-framework-and-boot/E04-spring-mvc-and-rest-apis.md) | P0 | Yes | No | COMPLETED AND VALIDATED |
| E05 | [Spring Data JPA and Hibernate](chapters/E-spring-framework-and-boot/E05-spring-data-jpa-and-hibernate.md) | P0 | No | No | IN PROGRESS |
| E06 | Spring transaction management | P0 | No | No | NOT STARTED |
| E07 | Spring Security | P0 | No | No | NOT STARTED |
| E08 | Scheduling, asynchronous and reactive Spring | P1 | No | No | NOT STARTED |
| E09 | Configuration and production readiness | P0 | No | No | NOT STARTED |
| E10 | Spring testing | P0 | No | No | NOT STARTED |
| E11 | Build, dependency and migration | P1 | No | No | NOT STARTED |

## Volume F — Databases and persistence

**0 of 5 chapters generated · 0 of 5 read**

| ID | Chapter | Priority | Generated | Read | Status |
|---|---|:---:|:---:|:---:|---|
| F01 | SQL interview problems | P0 | No | No | NOT STARTED |
| F02 | Indexing and query optimization | P0 | No | No | NOT STARTED |
| F03 | Transactions and database concurrency | P0 | No | No | NOT STARTED |
| F04 | Data modeling and scaling | P1 | No | No | NOT STARTED |
| F05 | Caching and NoSQL choices | P1 | No | No | NOT STARTED |

## Volume G — Microservices and distributed systems

**0 of 13 chapters generated · 0 of 13 read**

| ID | Chapter | Priority | Generated | Read | Status |
|---|---|:---:|:---:|:---:|---|
| G01 | Architecture evolution and service boundaries | P0 | No | No | NOT STARTED |
| G02 | Service communication and API design | P0 | No | No | NOT STARTED |
| G03 | Discovery, gateways and configuration | P0 | No | No | NOT STARTED |
| G04 | Resilience and failure handling | P0 | No | No | NOT STARTED |
| G05 | Distributed data and consistency | P0 | No | No | NOT STARTED |
| G06 | Distributed transactions and Sagas | P0 | No | No | NOT STARTED |
| G07 | Event-driven architecture and Kafka | P0 | No | No | NOT STARTED |
| G08 | Reliable message processing | P0 | No | No | NOT STARTED |
| G09 | Distributed security | P0 | No | No | NOT STARTED |
| G10 | Observability and incident response | P0 | No | No | NOT STARTED |
| G11 | Microservice testing and evolution | P1 | No | No | NOT STARTED |
| G12 | Scaling and reliability engineering | P1 | No | No | NOT STARTED |
| G13 | Advanced distributed architecture patterns | P2 | No | No | NOT STARTED |

## Volume H — Cloud, deployment and operations

**0 of 5 chapters generated · 0 of 5 read**

| ID | Chapter | Priority | Generated | Read | Status |
|---|---|:---:|:---:|:---:|---|
| H01 | Docker for Java services | P0 | No | No | NOT STARTED |
| H02 | Kubernetes fundamentals and troubleshooting | P0 | No | No | NOT STARTED |
| H03 | AWS microservice architecture | P1 | No | No | NOT STARTED |
| H04 | CI/CD and safe releases | P1 | No | No | NOT STARTED |
| H05 | Production troubleshooting playbook | P1 | No | No | NOT STARTED |

## Volume I — High-level design and technical leadership

**0 of 7 chapters generated · 0 of 7 read**

| ID | Chapter | Priority | Generated | Read | Status |
|---|---|:---:|:---:|:---:|---|
| I01 | System design interview framework | P0 | No | No | NOT STARTED |
| I02 | Payment service design | P0 | No | No | NOT STARTED |
| I03 | Notification platform design | P0 | No | No | NOT STARTED |
| I04 | E-commerce order and inventory system | P1 | No | No | NOT STARTED |
| I05 | Booking and reservation platform | P1 | No | No | NOT STARTED |
| I06 | Modernization and technical leadership | P1 | No | No | NOT STARTED |
| I07 | Multi-region and advanced architecture | P2 | No | No | NOT STARTED |

[Handbook contents](README.md) · A08 uses Java 25 directly. The earlier seven chapters include the updates below.

## Java 25 LTS updates

[Maintenance guide and verification record](LTS_UPDATES.md) · Select a topic to jump to its addendum. Original Java 21 examples remain available.

- [A01 · Compact programs and entry points](chapters/A-core-java/A01-java-execution-and-language-fundamentals.md#java-25-lts-addendum)
- [A02 · Constructor validation before super](chapters/A-core-java/A02-oop-and-object-contracts.md#java-25-lts-addendum)
- [A03 · String templates and unnamed catch parameters](chapters/A-core-java/A03-strings-and-exception-handling.md#java-25-lts-addendum)
- [A04 · Generic scoped values and inference](chapters/A-core-java/A04-generics-and-type-system.md#java-25-lts-addendum)
- [A05 · Compact object headers and HashMap internals](chapters/A-core-java/A05-collections-and-internals.md#java-25-lts-addendum)
- [A06 · Stream gatherers and bounded mapping](chapters/A-core-java/A06-functional-java-and-streams.md#java-25-lts-addendum)
- [A07 · Java 22–25 timeline and migration checklist](chapters/A-core-java/A07-java-8-to-25-evolution.md#java-25-lts-addendum)
