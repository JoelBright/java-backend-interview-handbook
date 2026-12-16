# Java, Spring Boot & Microservices — Interview Preparation Handbook

**Purpose:** syllabus and generation contract for a reusable collection of interview preparation reading materials, not a test-driven course.

**Audience:** Senior Java Developer, Senior Backend Engineer, Technical Lead, Staff Engineer and Solution Architect candidates. Assumed background: 10+ years in software engineering, 6+ years in Java/Spring, professional exposure to Java 8 and 21, SQL, Kafka, AWS and Kubernetes.

**Technical baseline:** Java 25 LTS for new content, with Java 8 and 21 comparisons where helpful. Use a verified Java 25-compatible Spring Boot 3.5.x / Spring Framework 6.2.x combination for Spring examples, Maven, JUnit 5, PostgreSQL, Kafka, Docker and Kubernetes as relevant. Identify compatible patch and plugin versions when needed. Do not infer professional experience from a syllabus or release target. Java 8 examples are standalone or explicitly legacy. Prefer permanent features and isolate any previews with their exact release and flags.

## 1. How to use this plan

- Generate one chapter at a time in the recommended order, or select a specific chapter ID.
- P0 = essential; P1 = important senior-level material; P2 = specialist / architecture depth. Priorities are editorial guidance, not prerequisites for permission to advance.
- A chapter is reading material, not homework. Include questions and problems together with their answers and solutions.
- Generate a downloadable Markdown file for each chapter by default. The chat can contain a short summary and the file link, rather than duplicating the whole chapter. On request, show the complete chapter inline instead.
- Advance only when the user asks. Never automatically quiz, evaluate, grade, or gate progress. If an assessment is explicitly requested, treat it as a separate activity and do not alter the chapter sequence.
- Keep a progress record distinguishing generated from read; mark read only when the user confirms it. Resume from the last confirmed state, not from assumed completion.
- Verify version-sensitive claims and official API behavior against primary documentation when needed. Distinguish verified facts, illustrative examples and assumptions. Do not claim code was executed unless it actually was.

## 2. Required syllabus and chapter sequence

### Module A — Core Java and language foundations

| ID | Priority | Chapter | Required coverage |
|---|---|---|---|
| A01 | P0 | Java execution and language fundamentals | JDK/JRE/JVM, source to bytecode, primitives, wrappers, pass-by-value, stack/heap basics, scope, static/final, initialization order, autoboxing traps |
| A02 | P0 | OOP and object contracts | Encapsulation, inheritance, abstraction, polymorphism, interfaces vs abstract classes, overloading/overriding, composition, equals/hashCode, Comparable/Comparator, immutability, records |
| A03 | P0 | Strings and exception handling | String pool, immutability, StringBuilder, checked/unchecked exceptions, try-with-resources, suppressed exceptions, custom exception design |
| A04 | P0 | Generics and type system | Bounds, wildcards, PECS, invariance, type erasure, generic methods, raw types, heap pollution |
| A05 | P0 | Collections and internals | List/Set/Map/Queue, ArrayList, LinkedList, HashMap collision handling and resizing, TreeMap, HashSet, PriorityQueue, iteration, complexity, mutable keys |
| A06 | P0 | Functional Java and Streams | Functional interfaces, lambdas, method references, lazy operations, map/flatMap, reduce, collectors, groupingBy, partitioningBy, parallel streams, side effects, Optional |
| A07 | P0 | Java 8 to 25 evolution | Java 8 baseline, Java 9 modules, Java 10 var, Java 11 APIs, Java 17 LTS context, records, sealed classes, switch expressions, pattern matching, text blocks, sequenced collections, virtual threads; Java 22–25 changes including gatherers, scoped values, flexible constructors, module imports, compact source files and monitor pinning improvements. Distinguish release dates, preview rounds and withdrawals |
| A08 | P1 | Reflection, annotations and I/O | Reflection, annotation retention/targets, explicit annotation processor configuration since JDK 23, Java 25 module access, dynamic proxies, serialization risks, NIO, files, streams, date/time, BigDecimal, money and timezone correctness |

### Module B — JVM, concurrency and performance

| ID | Priority | Chapter | Required coverage |
|---|---|---|---|
| B01 | P0 | JVM architecture and memory | Class loading, linking/initialization, runtime memory areas, Metaspace, JIT, escape analysis, references, memory leaks |
| B02 | P0 | Garbage collection and tuning | Reachability, GC roots, generational concepts, G1, ZGC, Parallel GC, pauses vs throughput, heap sizing, GC logs, allocation pressure |
| B03 | P0 | Java Memory Model and thread safety | Happens-before, visibility, atomicity, ordering, volatile, synchronized, safe publication, race conditions, deadlocks |
| B04 | P0 | Concurrent collections and synchronization | ConcurrentHashMap, atomic classes, CAS, ReentrantLock, read/write locks, semaphores, latches, blocking queues, producer-consumer |
| B05 | P0 | Executors and asynchronous programming | ExecutorService, pool sizing, bounded queues, rejection policies, Future, CompletableFuture, cancellation, timeouts, exception propagation |
| B06 | P0 | Virtual threads and concurrency choices | Java 25 virtual threads, blocking I/O, CPU-bound limits, Java 21 pinning vs JDK 24+ monitor improvements, resource pools, ThreadLocal vs ScopedValue, platform threads vs virtual threads vs reactive; preview structured concurrency clearly labelled |
| B07 | P1 | Performance investigation | Thread dumps, heap dumps, JFR, jcmd, profiling, deadlock diagnosis, latency percentiles, JMH basics, load testing, evidence-driven tuning |

### Module C — Coding interview patterns

| ID | Priority | Chapter | Required coverage |
|---|---|---|---|
| C01 | P0 | Complexity, arrays and hashing | Big-O, Two Sum, frequency maps, prefix sums, subarray sum K, edge cases |
| C02 | P0 | Strings, pointers and windows | Two pointers, sliding window, longest unique substring, palindrome, Unicode considerations |
| C03 | P0 | Linked lists, stacks and queues | Reverse list, middle, cycle detection, valid parentheses, monotonic stack, BFS queue |
| C04 | P0 | Sorting, search, heaps and intervals | Binary search, comparators, merge intervals, top-K, priority queues, time/space trade-offs |
| C05 | P1 | Trees, graphs and backtracking | Traversals, BST, BFS/DFS, visited states, topological sorting, grid traversal, combinations |
| C06 | P0 | Dynamic programming and greedy | State, recurrence, base case, memoization/tabulation, coin change, knapsack, greedy counterexamples |
| C07 | P0 | Java Streams coding and SQL-style aggregation | Highest and second-highest salary per department, grouping, counting, ties, nulls, duplicate handling, imperative vs Streams solutions |

### Module D — Software design and low-level design

| ID | Priority | Chapter | Required coverage |
|---|---|---|---|
| D01 | P0 | SOLID and design principles | SRP, OCP, LSP, ISP, DIP, DRY, KISS, YAGNI, coupling/cohesion, refactoring calculator/payment examples |
| D02 | P0 | Creational and structural patterns | Factory, Abstract Factory, Builder, Singleton safety, Adapter, Decorator, Facade, Proxy |
| D03 | P0 | Behavioral patterns | Strategy, Observer, Template Method, Chain of Responsibility, State, Command; payment and notification examples |
| D04 | P1 | Application architecture | Layered, hexagonal, clean architecture, ports/adapters, DDD entities/value objects/aggregates, bounded contexts, dependency direction |
| D05 | P0 | LLD interview case studies | Payment processor, notification dispatcher, order lifecycle, rate limiter; requirements, class design, APIs, concurrency, extensibility, tests |

### Module E — Spring Framework and Spring Boot

| ID | Priority | Chapter | Required coverage |
|---|---|---|---|
| E01 | P0 | Spring IoC and dependency injection | BeanFactory/ApplicationContext, constructor injection, bean discovery, scopes, qualifiers, primary, lifecycle, circular dependencies |
| E02 | P0 | Spring Boot internals | Starters, auto-configuration, conditional annotations, configuration properties, component scanning, embedded server, startup, auto-configuration debugging |
| E03 | P0 | AOP and proxies | Cross-cutting concerns, JDK/CGLIB proxies, advice/pointcuts, self-invocation, proxy limitations, logging/security/transaction use cases |
| E04 | P0 | Spring MVC and REST APIs | DispatcherServlet flow, controllers, binding, validation, HTTP methods/status, DTOs, serialization, pagination, filters/interceptors, exception handling, ProblemDetail |
| E05 | P0 | Spring Data JPA and Hibernate | Entity lifecycle, persistence context, dirty checking, relationships, cascades, fetch strategies, N+1, joins, projections, batching, optimistic/pessimistic locking |
| E06 | P0 | Spring transaction management | ACID, @Transactional, propagation, isolation, rollback rules, self-invocation, transaction boundaries, DB vs external side effects, outbox |
| E07 | P0 | Spring Security | Filter chain, authentication/authorization, password hashing, method security, CORS/CSRF, OAuth 2.0, OIDC, JWT validation, access/refresh token boundaries |
| E08 | P1 | Scheduling, asynchronous and reactive Spring | @Async, @Scheduled, executor setup, failure handling, WebClient, RestClient (Boot 3.2+), WebFlux, backpressure, blocking boundaries |
| E09 | P0 | Configuration and production readiness | Profiles, property precedence, secrets, Actuator, health/readiness, metrics, graceful shutdown, connection/thread pool configuration |
| E10 | P0 | Spring testing | JUnit 5, Mockito, unit vs integration, MockMvc, test slices, @SpringBootTest, Testcontainers, transaction rollback pitfalls, contract tests |
| E11 | P1 | Build, dependency and migration | Maven lifecycle, Gradle basics, BOMs, dependency conflicts, Boot 2 to 3, javax to jakarta, security configuration migration, compatibility and upgrades |

### Module F — Databases and persistence

| ID | Priority | Chapter | Required coverage |
|---|---|---|---|
| F01 | P0 | SQL interview problems | Joins, grouping, HAVING, CTE, subqueries, EXISTS, window functions, highest salary, January-not-February, null semantics |
| F02 | P0 | Indexing and query optimization | B-tree, composite indexes, selectivity, covering indexes, EXPLAIN, execution plans, sargability, pagination, query tuning |
| F03 | P0 | Transactions and database concurrency | ACID, anomalies, MVCC, isolation, locking, deadlocks, optimistic versioning, constraints, retries; PostgreSQL/MySQL differences |
| F04 | P1 | Data modeling and scaling | Normalization, denormalization, replication, partitioning, sharding, connection pools, migration tools, zero-downtime schema changes |
| F05 | P1 | Caching and NoSQL choices | Cache-aside, TTL, invalidation, stampede, Redis fundamentals, document vs wide-column vs relational stores, Elasticsearch basics; distinguish conceptual knowledge from hands-on experience |

### Module G — Microservices and distributed systems

| ID | Priority | Chapter | Required coverage |
|---|---|---|---|
| G01 | P0 | Architecture evolution and service boundaries | Monolith, modular monolith, SOA, microservices, decomposition, bounded contexts, database per service, strangler migration, trade-offs |
| G02 | P0 | Service communication and API design | REST vs gRPC vs messaging, sync/async, API contracts, versioning, backward compatibility, timeouts, correlation IDs |
| G03 | P0 | Discovery, gateways and configuration | DNS/Kubernetes discovery, load balancing, API gateways, BFF, centralized configuration, secrets, routing, service mesh concepts |
| G04 | P0 | Resilience and failure handling | Timeouts, retries with jitter, idempotency, circuit breakers, bulkheads, rate limiting, fallback, retry amplification, Resilience4j |
| G05 | P0 | Distributed data and consistency | CAP under partition, PACELC, eventual consistency, consistency models, read-your-writes, replication, distributed locks and fencing concepts |
| G06 | P0 | Distributed transactions and Sagas | Local transactions, choreography/orchestration, compensation, transactional outbox, inbox/deduplication, CDC, 2PC trade-offs |
| G07 | P0 | Event-driven architecture and Kafka | Topics, partitions, offsets, brokers, consumer groups, ordering, replication, producer acknowledgments, rebalancing, schemas, delivery semantics |
| G08 | P0 | Reliable message processing | Commit-after-success, idempotent consumer, retries/DLQ, poison messages, replay, ordering keys, Kafka transactions and exactly-once boundaries, RabbitMQ comparison |
| G09 | P0 | Distributed security | OAuth/OIDC flows, service identity, JWT audience/issuer, gateway vs service authorization, mTLS, least privilege, secrets rotation, threat modeling |
| G10 | P0 | Observability and incident response | Structured logging, metrics, traces, OpenTelemetry, correlation IDs, RED/USE, SLIs/SLOs, alerts, debugging cross-service failures |
| G11 | P1 | Microservice testing and evolution | Consumer-driven contracts, integration tests, Testcontainers, service virtualization, schema evolution, chaos testing, deployment compatibility |
| G12 | P1 | Scaling and reliability engineering | Stateless services, load balancing, backpressure, queues, autoscaling, hot partitions, capacity estimates, availability, disaster recovery, RTO/RPO |
| G13 | P2 | Advanced distributed architecture patterns | CQRS, event sourcing, event replay, materialized views, change data capture, service mesh, multi-region design, when not to use these patterns |

### Module H — Cloud, deployment and operations

| ID | Priority | Chapter | Required coverage |
|---|---|---|---|
| H01 | P0 | Docker for Java services | Images/layers, multi-stage builds, non-root execution, JVM container limits, networking, Compose, graceful termination |
| H02 | P0 | Kubernetes fundamentals and troubleshooting | Pods, Deployments, Services, ConfigMaps, Secrets, ingress, probes, resources, HPA, rollouts, logs/events, CrashLoopBackOff, OOMKilled |
| H03 | P1 | AWS microservice architecture | VPC, IAM, EC2, ECS/EKS, Lambda, S3, RDS, ALB, SQS/SNS, CloudWatch, availability zones, security/cost trade-offs |
| H04 | P1 | CI/CD and safe releases | Jenkins/GitHub Actions, quality gates, artifacts, image scanning, rolling/blue-green/canary, feature flags, rollback, database compatibility |
| H05 | P1 | Production troubleshooting playbook | High latency, DB exhaustion, memory pressure, Kafka lag, retry storms, failed deployments, incident triage, root cause analysis |

### Module I — High-level design and technical leadership

| ID | Priority | Chapter | Required coverage |
|---|---|---|---|
| I01 | P0 | System design interview framework | Functional/nonfunctional requirements, estimates, APIs, data models, architecture, bottlenecks, failure modes, trade-offs, communication |
| I02 | P0 | Payment service design | Idempotency, ledger, transaction states, external provider, webhook verification, outbox, reconciliation, failure recovery |
| I03 | P0 | Notification platform design | Kafka ingestion, validation, dedupe, rate limits, channel dispatch, retry/DLQ, delivery status, tenant isolation |
| I04 | P1 | E-commerce order and inventory system | Order saga, reservation, overselling, concurrency, fulfillment, compensation, consistency |
| I05 | P1 | Booking and reservation platform | Availability search, reservation expiry, concurrent bookings, locking, payment, high traffic, cache correctness |
| I06 | P1 | Modernization and technical leadership | Legacy migration, strangler pattern, ADRs, code review, mentoring, technical debt, quality gates, stakeholder trade-offs, evidence-based project stories |
| I07 | P2 | Multi-region and advanced architecture | Failover, active-active vs active-passive, replication conflicts, data locality, resilience, cost, operational complexity |

## 3. Chapter generation contract

Each chapter must be self-contained and use the following Markdown structure, adapting depth to the topic without omitting applicable sections.

1. **Title and metadata:** ID, module, priority, prerequisites, learning objectives, applicable versions.
2. **Executive overview:** definition, why the concept exists, why interviewers ask about it, and a concise mental model.
3. **Fundamentals:** terminology, rules, guarantees, misconceptions, simple examples.
4. **Internal mechanics:** lifecycle, execution flow, implementation details, limitations; Mermaid sequence/class/flow diagrams or readable ASCII when useful. Label conceptual diagrams as such.
5. **Implementation:** minimal example, then realistic enterprise example. Include imports, dependencies, configuration, file layout and run commands when needed. Identify complete runnable code vs intentionally abbreviated snippets. Show expected outputs, edge cases and test examples. Use Java 25 LTS and a compatible Boot 3.5.x patch unless the subject requires another version. Use Java 8 comparisons where materially relevant.
6. **Alternatives and trade-offs:** comparison table, when to choose or avoid each approach, performance and correctness implications.
7. **Production considerations:** security, failure modes, concurrency, observability, scalability, anti-patterns and diagnostic steps where applicable.
8. **Interview Q&A:** approximately 8–12 representative questions, basic through senior level, with answers immediately below each question. Include concise 30–90 second responses and deeper follow-up reasoning where helpful. Do not invent employer-specific question provenance.
9. **Scenario-based Q&A:** approximately 3–5 realistic scenarios with suggested answers, assumptions, alternatives and failure handling.
10. **Solved problems:** approximately 2–4 appropriate coding, SQL, debugging, design or configuration exercises. Include problem statement, sample inputs/outputs where applicable, approach, complete solution, walkthrough, complexity when meaningful, edge cases and tests. These are worked examples, not assignments to be submitted.
11. **Quick revision:** key facts, common pitfalls, comparison table or short cheat sheet, and a few interview-ready talking points.
12. **References:** official Java/OpenJDK, Spring, Kafka, database or other primary documentation relevant to the topic. Verify version-sensitive URLs/claims when possible; do not invent citations.
13. **Navigation:** chapter generated, next recommended chapter ID/title, and a short command to continue. Never claim the chapter has been read without confirmation.

### Coding and explanation quality rules

- Prefer understandable, idiomatic code to clever tricks. Show a straightforward solution before optimized alternatives where useful.
- For algorithms, state complexity assumptions (including auxiliary space and output space when relevant); include empty inputs, duplicates, boundary conditions and invalid inputs as appropriate.
- For SQL, include schema and sample rows, expected results, null/tie handling and dialect differences where relevant.
- For Spring, identify dependency versions or compatible version family, imports, bean configuration, transaction/proxy boundaries, HTTP contracts, and test strategy. Avoid insecure defaults such as hardcoded credentials or indiscriminate CSRF disabling.
- For distributed designs, explicitly discuss guarantees and boundaries (e.g., Kafka exactly-once does not automatically cover external HTTP or database effects), retries, idempotency, failure and recovery.
- For architecture chapters, include requirements, assumptions, data model, APIs, component/sequence diagrams, scaling, consistency, failure handling and trade-offs. Do not invent measured production metrics.
- Use examples across payments, notifications, booking, e-commerce and legacy migration. Keep fictional examples separate from the learner's actual employment history. Never inflate real experience in an interview answer.
- Do not pad chapters to a fixed word count. Split an especially large chapter into labelled parts if necessary; preserve the same chapter ID, and do not silently skip sections. Deliver available material in the current response rather than promising future background work.

### Maintaining chapters across LTS releases

Use [the LTS update guide](LTS_UPDATES.md). Write the current baseline into each new chapter, keep the next-update marker before section 13 and link any later addenda from the chapter heading and progress index. Updating a chapter never advances the reading or generation sequence.

## 4. Suggested repository organization

```text
java-backend-interview-handbook/
  README.md
  STUDY_PLAN.md
  PROMPT.md
  PROGRESS.md
  chapters/
    A-core-java/
      A01-java-execution-and-fundamentals.md
    B-jvm-concurrency/
    C-coding-patterns/
    D-design-lld/
    E-spring-boot/
    F-databases/
    G-microservices/
    H-cloud-operations/
    I-system-design/
  examples/                 # Optional extracted runnable code
```

Suggested filenames: `<chapter-id>-<topic-slug>.md`. Keep code in fenced blocks in the chapter; extract separate source files only when requested. `PROGRESS.md` can use columns ID, title, generated, read, notes. No remote repository is created automatically.

## 5. Recommended reading paths

- **Full handbook:** A → B → C → D → E → F → G → H → I, following IDs within each module.
- **Immediate Java/Spring interview:** A02, A05, A06, A07, B03–B06, C01–C04, C07, E01–E07, E10, F01–F03, G01–G08.
- **Technical Lead / Architect:** D01–D05, E05–E10, F02–F05, G01–G13, H02–H05, I01–I07. Revisit Java/concurrency gaps as needed.
- **Kafka/backend reliability:** B03–B06, E06, F03, G04–G08, G10, I02–I03.

These are suggested priorities, not fixed schedules. Reading pace is controlled by the learner.

## 6. Reusable prompt for a new or continuing chat

Copy the text below into a new chat with this study plan attached. In the same chat, short commands are sufficient. For a new chat after progress has been made, also supply the last generated/read chapter IDs or attach your progress record.

---

Act as my Senior Java Backend, Spring Boot, Microservices and System Design interview handbook author.

Use the attached `Java_Spring_Boot_Microservices_Interview_Master_Plan.md` as the authoritative syllabus and chapter generation contract. I have 10+ years of software engineering experience and 6+ years of Java/Spring experience. Target Senior Developer, Technical Lead and Architect interview depth. Use Java 25 LTS by default, Java 8 and 21 comparisons where appropriate, a verified Java 25-compatible Spring Boot 3.5.x patch and practical enterprise examples. Do not assume I have professional experience with technologies merely because they appear in the syllabus.

Follow [LTS_UPDATES.md](LTS_UPDATES.md) for version maintenance. New chapters teach Java 25 directly and include `<!-- next-lts-addendum -->` immediately before navigation. Preserve earlier release examples and verification records. Add a linked, versioned section only for material changes. Verify claims against official sources, and distinguish compilation from execution.

This is a document-generation and self-study session, NOT an interactive training or assessment session. Generate complete reading material one chapter at a time. Follow all applicable sections in the chapter contract: theory, internals, examples, diagrams, production concerns, trade-offs, interview questions with answers, scenario questions with answers, and solved implementation/coding/design problems with explanations, edge cases and tests. Include a quick revision sheet and reliable references. Do not withhold answers, ask me to solve problems before showing solutions, or require a quiz to progress.

By default, create a downloadable Markdown file named using the chapter ID and topic slug, and return its link with a brief summary and the next recommended chapter. If I request inline material, show the chapter in the chat. Label runnable versus illustrative examples and be honest about verification. Do not generate future chapters automatically. Assess me only if I explicitly request an assessment; keep that activity separate from document generation.

Commands:
- `START` — generate A01, or resume at the next ungenerated chapter if progress is supplied.
- `NEXT` — generate the next chapter in syllabus order, based on the last generated chapter. Do not infer that the previous chapter has been read.
- `READ AND NEXT` — mark the current chapter read and generate the next one.
- `GENERATE <ID>` — generate the specified chapter directly; the next command continues from that chapter unless I specify otherwise.
- `DEEP DIVE <topic>` — expand a specific concept as a supplemental document without advancing the main sequence.
- `REVISE <ID>` — revise or expand an existing chapter; preserve its ID and request the existing file only if necessary.
- `UPDATE LTS <version> [ID or module]` — review the specified scope or all generated chapters if omitted. Follow the LTS update guide, preserve read and generation progress, and update the shared baseline only on a full handbook upgrade to a released LTS.
- `CHEAT SHEET <ID or module>` — generate a concise revision document without advancing the sequence.
- `ASSESS <ID or topic>` — begin an optional assessment only on my explicit instruction; do not advance the sequence.
- `STATUS` — report known generated/read chapters, unknown progress and the recommended next chapter.

If no previous progress is available, start at A01 when I say START. If I specify an ID, follow it. Never repeat a chapter unless requested. If a new chat lacks progress, use my supplied last chapter ID or progress file rather than guessing.

My current instruction: [START / NEXT / GENERATE <ID> / other command]

---
