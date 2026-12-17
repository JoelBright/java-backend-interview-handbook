# G08 — Reliable message processing

## 1. Metadata and learning objectives

Volume G · Microservices · P0 · Java 25 LTS · Kafka client 3.9.2 · Testcontainers 1.21.4 · RabbitMQ comparison.

Review G06 local inbox/outbox transactions and G07 group offsets. Design commit-after-success around concrete effects, handle poison records and ordered retries, plan safe replay and explain Kafka's transactional boundary using the executable test.

## 2. Executive overview

A paid order reaches shipping. The worker books a courier and crashes before committing the offset. The next worker receives the same order. Replaying the message is desirable. Booking another courier is costly. Reliable processing needs separate definitions for delivery, processing progress and externally visible effects.

A notification projection stored in Kafka has a different recovery mechanism from a courier API. Kafka can coordinate Kafka output and consumed offsets. A SQL ledger can couple an inbox record with SQL writes. A remote API requires a provider-supported operation key or another method of resolving an uncertain response.

## 3. Fundamentals

| Failure window | Outcome after restart | Prevention or recovery |
|---|---|---|
| Commit before effect | Offset advances while the effect may be absent | Acknowledge only after a successful durable boundary |
| Effect succeeds before offset commit | Record may return | Make the effect safely repeatable by identity |
| Timeout after external dispatch | Effect uncertain | Resolve by original provider reference and idempotency key |
| Malformed payload retried forever | A partition can stop progressing | Classify permanent faults and quarantine durably |
| Poison skipped before durable quarantine | Evidence and replay opportunity can be lost | Commit after recording transferable recovery state |

Deduplication needs stable identity across producer repair, broker replay and application restart. Use event identity to recognize retransmission and command identity to protect business effects. Hash the canonical inputs to detect conflicting payloads under the same key. Scope the uniqueness constraint by tenant and handler. Retain identities for at least the replay horizon, including restored snapshots. A revocable business operation may require permanent state transitions even after transport dedupe expires.

Store an inbox row and SQL effects in one transaction. If the transaction fails, the inbox insert must roll back too. After commit attempt the offset update. If that fails, redelivery discovers the previously committed effect. If the listener asynchronously passes records to workers, commits must cover only the completed contiguous prefix per partition. A poll's returned position can extend beyond that prefix.

### Retry classification

Temporary network unavailability can justify bounded backoff and jitter. Rate limiting may need a server-directed delay. A bad contract version or malformed encoding needs investigation or an updated decoder. Certain business outcomes, such as a declined order, are valid data to persist and advance. A system-wide handler bug may make every message fail. Pause or roll back the release before flooding a dead-letter queue.

Short delay on the owned partition can retain order. Continue polls with bounded paused assignments to maintain membership as appropriate, and track due retries. Delays longer than process lifetime require durable scheduling. A retry topic can unblock unrelated traffic but allows order 8 to overtake order 7. Put workflow revision and retry identity into the envelope and enforce the chosen ordering policy.

## 4. Internal mechanics

### System contract and state

Assume one logical shipment for each confirmed order generation. The event key is tenant/order, with a monotonic order revision. Shipping keeps `(tenant, order, generation, state, provider_key, provider_ref)` and an inbox keyed by handler and event ID. A support status API reads the durable shipment state. A replay facility requires scoped authorization, reasons and rate controls.

```text
Kafka order partition -> shipping listener
  -> SQL tx: claim inbox + conditionally create booking intent + outbox
  -> SQL commit -> commit offset
                    |
              effect dispatcher -> courier with stable key
                    |
              status query / callback -> resolve durable state
```

Use a relay for any follow-up event from SQL. Never hold the SQL transaction while waiting on the courier. A lost callback keeps the operation pending until reconciliation. To prevent an order cancellation being overtaken, check the current generation and permitted transition before dispatch and before resolving a late callback. Business cancellation after courier acceptance may need a separate operation.

Kafka transactions use a stable transactional.id for a logical producer, fencing an obsolete producer instance on initialization of its replacement. Active independent workers need distinct IDs. Begin a transaction, produce output and call sendOffsetsToTransaction with the consumer group metadata and next offsets of processed inputs. Commit the transaction. A transaction abort leaves the group's prior committed offsets. It does not rewind the current consumer's local fetch position. Seek or rejoin under an appropriate recovery policy before processing more. On fatal fencing retire the producer. For an uncertain commit consult the documented API rules and recover positions under the same transaction identity. Avoid blindly starting a new business effect.

A read_committed consumer filters aborted transactional records and reads below the last stable offset. An unresolved earlier transaction can delay later visibility in that partition. A read_uncommitted consumer can see records from an aborted attempt. Nontransactional records remain readable under read_committed subject to that boundary. Logs can still contain physical copies of aborted writes. The guarantee concerns committed visibility and group progress when the processing protocol is followed.

### Partition order and RabbitMQ

Kafka commits a position per partition and group. Retained data supports replay with an isolated group or reset. RabbitMQ classic messaging uses delivery acknowledgements on channels, and publisher confirms report broker-side acceptance according to queue and message semantics. These mechanisms are independent. A negative acknowledgement can requeue or dead-letter according to settings. Repeated immediate requeue can spin. Prefetch bounds outstanding deliveries. Multiple consumers, redelivery and priority can change observed processing order. Use a suitable RabbitMQ queue mode and consumer strategy if order is required.

For a dead-letter path, publish diagnostic metadata and immutable original identity, then advance the source only with durable evidence. Kafka can use the same transaction for dead-letter records and offsets when they share the cluster and required transaction context. Otherwise use durable quarantine state. RabbitMQ dead-letter guarantees depend on queue type and policy. Verify forwarding and missing-target behavior before relying on it for evidence retention.

## 5. Implementation

### Minimal inbox and acknowledgement

```text
begin local database transaction
    insert inbox identity and compare payload on conflict
    apply legal transition only for a new operation
    persist response or outgoing intent
commit transaction
acknowledge message progress
```

For Kafka-only transformation the runnable test writes output and stages the consumed offset within one producer transaction. It first aborts, restarts the consumer, reads the same source offset, then commits output with the offset. The implementation deliberately terminates the processing path on exceptions. Production loops need the full producer exception taxonomy, backoff and explicit consumer recovery.

### Executable Kafka transaction test

Run against a disposable local Docker broker from the repository root with JDK 25 and Maven.

```shell
mvn -f examples/G08-reliable-message-processing/pom.xml clean verify
```

The test configures transaction metadata replication and minimum ISR of one solely for the disposable single broker. A production cluster needs suitable fault tolerance. Expect one integration test passing. Raw and read_committed readers compare offsets to distinguish two physically identical output payloads.

#### [pom.xml](../../examples/G08-reliable-message-processing/pom.xml)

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
    <artifactId>g08-delivery</artifactId>
    <version>1.0.0</version>
    <properties>
        <java.version>25</java.version>
    </properties>
    <dependencies>
        <dependency>
            <groupId>org.apache.kafka</groupId>
            <artifactId>kafka-clients</artifactId>
        </dependency>
        <dependency>
            <groupId>org.testcontainers</groupId>
            <artifactId>kafka</artifactId>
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

#### [src/main/java/handbook/delivery/TransactionalWorker.java](../../examples/G08-reliable-message-processing/src/main/java/handbook/delivery/TransactionalWorker.java)

```java
package handbook.delivery;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.clients.producer.*;
import org.apache.kafka.common.TopicPartition;

final class TransactionalWorker {
    // Caller owns both clients, has initialized transactions and exits its loop on failure.
    static void forward(KafkaProducer<String,String> writer, KafkaConsumer<String,String> reader,
                        ConsumerRecord<String,String> input, String destination, boolean abort)
            throws Exception {
        writer.beginTransaction();
        writer.send(new ProducerRecord<>(destination, input.key(), input.value()))
              .get(15, TimeUnit.SECONDS);
        writer.sendOffsetsToTransaction(Map.of(new TopicPartition(input.topic(), input.partition()),
            new OffsetAndMetadata(input.offset() + 1)), reader.groupMetadata());
        if (abort) writer.abortTransaction();
        else writer.commitTransaction();
    }

    static ConsumerRecord<String,String> readOne(KafkaConsumer<String,String> reader) {
        long start = System.nanoTime();
        do {
            var batch = reader.poll(Duration.ofMillis(200));
            if (batch.count() == 1) return batch.iterator().next();
            if (batch.count() > 1) throw new IllegalStateException("use max.poll.records=1");
        } while (System.nanoTime() - start < Duration.ofSeconds(20).toNanos());
        throw new IllegalStateException("no record within poll budget");
    }
}
```

## 6. Alternatives and trade-offs

| Method | Suitable for | Main cost |
|---|---|---|
| Local inbox with unique constraint | SQL-owned effect | Additional durable state and retention planning |
| Conditional business transition | Naturally versioned aggregate | Requires a stable identity and explicit transition rules |
| Kafka transaction | Kafka input and output in one cluster | Coordinator overhead, fencing and aborted output visibility rules |
| Provider idempotency | External operation with supported key lookup | Contract limits and reconciliation after key expiry |
| Partition blocking retry | Short failures requiring strict partition order | Head-of-line delay for unrelated keys |
| Delayed retry topic | Long failures with independent progress | Ordering, new offsets and cross-topic identity |
| Dead-letter routing | Permanent failure and operator review | Replay, privacy and retention obligations |

Combine methods at real transaction boundaries. A Kafka transaction can carry a command to a courier adapter, whose own local transaction and provider recovery still enforce the booking effect.

## 7. Production considerations

Measure retry rates by reason, oldest outstanding effect age, poison volume, dead-letter publication errors, commit failures, producer fencing and transaction aborts. Lag near zero can coexist with thousands of unresolved provider operations. Alert on business deadlines. Cap attempts and total elapsed age. Keep retry and replay budgets separate from fresh customer work to protect current service levels.

Capture original topic, partition, offset, message identity, schema identifier, attempted processing version, classification and trace reference on quarantine. Store raw payload only when authorized and needed, with access controls and retention. Redrive uses explicit affected ranges or identities, the corrected handler and an auditable reason. Start with a bounded cohort and compare effects against the expected result before widening.

Exercise commit failures, duplicate response messages, process loss, group movement and invalid data. Broker views and database views need a common business identifier for reconciliation. When a broker outage suppresses commits, keep an upper bound on unsettled processing. When a database is inaccessible, prefer admission reduction and preserve broker retention runway. Monitor an open Kafka transaction's age against timeout and downstream lag.

## 8. Interview questions and answers

1. **What does commit-after-success buy?** If progress advances, the selected effect is already durable. A crash before progress advances may repeat work, so the effect needs safe replay.
2. **Can a dedupe record be inserted before performing the effect?** Yes inside the same atomic transaction. If it commits separately, a failed effect may become permanently suppressed.
3. **Why keep both event and effect IDs?** Different event IDs may request the same business effect. One event may also create several named effects that need distinct identities.
4. **Can Kafka exactly-once include a remote debit?** Kafka transactions can coordinate participating Kafka records and offsets. Name and reconcile the debit separately through the provider contract.
5. **Why does read_committed occasionally lag when the leader is healthy?** Earlier open transactions can hold back the last stable offset. Observe transaction age and coordinator health.
6. **Does abort rewind poll position?** The group's committed position is preserved. The local consumer may already be ahead. Reposition or recreate it before retry.
7. **What if one poison record breaks five newer revisions for the same order?** Preserve the ordered dependency. Quarantine the original and park dependent records or stop that key until repaired. Unrelated keys may proceed if isolated properly.
8. **Why is retry topic order different?** Records travel through distinct logs and delays. Key equality doesn't give a shared append order across topics.
9. **How do RabbitMQ confirms differ from acknowledgements?** Publisher confirms concern broker acceptance. Consumer acknowledgements report completed handling of a delivery. Each side has its own failure window.
10. **How would you safely replay a week of data?** Verify retention and schema support, bound the range, use an isolated group or explicit recovery plan, preserve effect identities, monitor errors and compare outputs before switching any live projection.

## 9. Production scenarios

### A consumer commits a full poll after a partial failure

Stop the faulty consumer, identify the affected partition ranges and reconcile durable effects with source identities. Replay from a verified boundary using idempotent handlers. Correct commit tracking to advance only through processed records. Avoid treating the post-poll position as success evidence.

### A dead-letter queue floods after a deployment

Compare event shape and handler version for the earliest failures. Pause the bad version and restore a compatible consumer. Preserve unique identities and distinguish genuine poison events from failures of that release. Drain quarantine at a bounded rate once the normal path is healthy.

### Retry delays reorder shipment and cancellation

If cancellation arrives first, persist a terminal decision or version-aware marker under the shipment generation. A delayed booking must check it. If booking already reached the provider, resolve the actual outcome and issue the provider cancellation under its own key. For stricter sequencing, park later commands until the missing revision resolves.

### A restarted worker appears to send the same Kafka output twice

Check the isolation level and transaction IDs. Read_uncommitted can expose aborted copies. A new application attempt using the wrong group or reprocessing already committed offsets can also produce another committed event. Compare transactional offsets and source identity before changing producer configuration.

## 10. Solved problems

### 1. Decide the next commit under concurrent processing

Input for one partition is offsets 31, 32 and 33. Workers finish 33 and then 31. Keep a deque of delivered records and a lookup for completions. Mark 33 complete but leave it behind 31 and 32. After 31 succeeds, retire it and commit 32. After 32 succeeds, retire both 32 and 33 and commit 34. If 32 fails temporarily, retain the gap and retry or commit durable quarantine under the applicable order rule.

If the owner dies after committing 32, both 32 and 33 can return. The same effect key prevents repeating 33's mutation. Ignore completion signals from a revoked ownership epoch. The deque consumes O(k) memory for k in-flight records and each record is enqueued and retired once. Test out-of-order completions, empty batches, duplicate callbacks and a revoke while the gap remains.

### 2. Move poison without losing either the record or progress

Input is offset 70 with invalid encoding and offset 71 for an unrelated order. Consume bytes so the application can preserve the failed envelope. For a Kafka-only path on one cluster, begin a transaction, publish the dead-letter record keyed by original stream and identity, stage source progress 71 and commit together. If quarantine publication or the transaction fails, recover at 70. If it succeeds, 71 is next. For SQL quarantine, commit its unique identity and diagnostic data locally before attempting the offset commit.

Test death before publication, death after staging progress, abort, success and a repeat into the dedupe path. Expected recovery is either a retained source record eligible for processing or a durable quarantine record plus advanced progress. Avoid routing arbitrary bytes into logs. Serialization and storage scale with payload size. If 71 is a dependent revision, persist it in an ordered holding path instead of applying it.

### 3. Inspect aborted and committed output

The lab consumes one paid event from incoming. It sends accepted output and stages the next offset, then aborts. The first consumer confirms the absent commit. A new consumer reads the same input and completes a second transaction. A raw output reader finds two records with increasing offsets. The committed reader sees only the later one. The final empty poll checks that no additional user record is visible in that short bounded interval. A successful send alone does not establish commit.

The example processes one record at a time, using constant working state at the application layer. A wider transaction can amortize overhead but increases abort cost, waiting time and replay size. Use transaction sizing, poll timing and recovery tests before adopting batching.

#### [src/test/java/handbook/delivery/TransactionalWorkerTest.java](../../examples/G08-reliable-message-processing/src/test/java/handbook/delivery/TransactionalWorkerTest.java)

```java
package handbook.delivery;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.clients.producer.*;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.*;
import org.junit.jupiter.api.*;
import org.testcontainers.kafka.ConfluentKafkaContainer;
import static org.junit.jupiter.api.Assertions.*;

class TransactionalWorkerTest {
    static KafkaConsumer<String,String> consumer(String broker, String group, String isolation) {
        return new KafkaConsumer<>(Map.of("bootstrap.servers", broker, "group.id", group,
            "auto.offset.reset", "earliest", "enable.auto.commit", false,
            "isolation.level", isolation, "max.poll.records", 1, "default.api.timeout.ms", 20000),
            new StringDeserializer(), new StringDeserializer());
    }

    @Test @Timeout(150)
    void abortedOutputAndOffsetAreExcludedTogether() throws Exception {
        try (var kafka = new ConfluentKafkaContainer("confluentinc/cp-kafka:7.6.1")
                .withEnv("KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR", "1")
                .withEnv("KAFKA_TRANSACTION_STATE_LOG_MIN_ISR", "1")) {
            kafka.start();
            String broker = kafka.getBootstrapServers();
            try (Admin admin = Admin.create(Map.of("bootstrap.servers", broker))) {
                admin.createTopics(List.of(new NewTopic("incoming", 1, (short) 1),
                    new NewTopic("accepted", 1, (short) 1))).all().get(20, TimeUnit.SECONDS);
            }
            var tp = new TopicPartition("incoming", 0);
            try (var writer = new KafkaProducer<>(Map.of("bootstrap.servers", broker,
                    "transactional.id", "worker-0", "max.block.ms", 20000),
                    new StringSerializer(), new StringSerializer())) {
                writer.initTransactions();
                writer.beginTransaction();
                writer.send(new ProducerRecord<>("incoming", "order-1", "paid"))
                      .get(15, TimeUnit.SECONDS);
                writer.commitTransaction();

                long original;
                try (var first = consumer(broker, "worker", "read_committed")) {
                    first.subscribe(List.of("incoming"));
                    var input = TransactionalWorker.readOne(first);
                    original = input.offset();
                    TransactionalWorker.forward(writer, first, input, "accepted", true);
                    assertNull(first.committed(Set.of(tp)).get(tp));
                }
                try (var retry = consumer(broker, "worker", "read_committed")) {
                    retry.subscribe(List.of("incoming"));
                    var input = TransactionalWorker.readOne(retry);
                    assertEquals(original, input.offset());
                    TransactionalWorker.forward(writer, retry, input, "accepted", false);
                    assertEquals(original + 1, retry.committed(Set.of(tp)).get(tp).offset());
                }
                long abortedOffset;
                long committedOffset;
                var output = new TopicPartition("accepted", 0);
                try (var raw = consumer(broker, "diagnostic", "read_uncommitted")) {
                    raw.assign(List.of(output));
                    abortedOffset = TransactionalWorker.readOne(raw).offset();
                    committedOffset = TransactionalWorker.readOne(raw).offset();
                    assertTrue(abortedOffset < committedOffset);
                }
                try (var visible = consumer(broker, "downstream", "read_committed")) {
                    visible.assign(List.of(output));
                    var only = TransactionalWorker.readOne(visible);
                    assertEquals(committedOffset, only.offset());
                    assertEquals("order-1", only.key());
                    assertEquals("paid", only.value());
                    assertTrue(visible.poll(Duration.ofMillis(500)).isEmpty());
                }
            }
        }
    }
}
```



## 11. Quick revision

- Draw the durable effect and progress boundaries.
- Persist inbox identity and SQL effects together.
- Classify business outcomes, transient failures and poison separately.
- Preserve per-key ordering across retry hops or verify versions before applying.
- Kafka transactions coordinate Kafka data and offsets. Consumers must select the intended isolation.
- Enforce replay windows and authorization. Measure unresolved effects alongside lag.

## 12. References

- [Kafka 3.9 design](https://kafka.apache.org/39/design/design/)
- [Kafka producer configuration](https://kafka.apache.org/39/configuration/producer-configs/)
- [Kafka consumer configuration and isolation](https://kafka.apache.org/39/configuration/consumer-configs/)
- [KafkaConsumer API](https://kafka.apache.org/39/javadoc/org/apache/kafka/clients/consumer/KafkaConsumer.html)
- [KafkaProducer transaction API](https://kafka.apache.org/39/javadoc/org/apache/kafka/clients/producer/KafkaProducer.html)
- [RabbitMQ publisher confirms and delivery acknowledgements](https://www.rabbitmq.com/docs/confirms)
- [RabbitMQ dead-letter exchanges](https://www.rabbitmq.com/docs/dlx)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · G07 — Event-driven architecture and Kafka](G07-event-driven-architecture-and-kafka.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**G08 generated.** Next is **G09 — Distributed security** (P0). Manual continuation uses `NEXT`.

**Verification.** Java 25 Maven clean verify passed one integration test with zero failures, errors or skips against a disposable cp-kafka:7.6.1 broker. The test verified abort, redelivery, commit, offset advancement and isolation-dependent visibility. SQL, courier, retry topic and RabbitMQ paths are worked designs. The broker exercise does not simulate a lost commit response or multi-broker recovery.
