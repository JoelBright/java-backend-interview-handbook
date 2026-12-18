# G07 — Event-driven architecture and Kafka

## 1. Metadata and learning objectives

Volume G · Microservices · P0 · Java 25 LTS · Apache Kafka client 3.9.2 · Confluent Platform broker image 7.6.1 · Testcontainers 1.21.4.

Review G02 messaging contracts and G06 transactional outboxes. After this chapter you should be able to select an event key, explain the durability and ordering of a write, recover a consumer from a committed offset, migrate an event schema and reason about throughput and rebalances.

## 2. Executive overview

An order service publishes OrderCreated, OrderPaid and OrderSent. Shipping consumes these for fulfillment. Audit consumes the same history independently. Shipping restarts halfway through. Its position should survive a restart, while audit should remain free to start from its own position. These requirements fit a retained partitioned log.

A topic is a named collection of logs. Each partition is an ordered append stream with its own offsets. Replication protects the log. A consumer group divides partition ownership among consumers and stores the position needed for recovery. The partition is the unit to think about when an interviewer asks what happens to order, durability or throughput.

## 3. Fundamentals

| Term | Meaning | Design implication |
|---|---|---|
| Broker | Server hosting partition replicas and answering client requests | Bootstrap gives a way to discover the cluster. Clients subsequently use advertised broker endpoints |
| Topic | Named event stream with configuration such as retention | Choose topic boundaries by contract, data lifetime, access and throughput |
| Partition | One ordered log with a leader for writes | Kafka orders appends here. Events in two partitions lack a shared offset order |
| Offset | Position of a record within one partition | Progress is a topic-partition map, not a topic-wide sequence |
| Consumer group | Cooperating readers sharing partition assignments and committed positions | Extra consumers can be idle. Distinct groups can read the same event |
| Retention | Broker rules controlling removal of old log data | A committed offset can outlive its data. Lag must fit within retention |

Events describe facts, such as OrderPaid. Commands request work, such as ReserveStock. Both can use Kafka, but their ownership differs. A command should name an intended handler and a stable operation identity. A fact can have many unknown subscribers. Consumers should avoid using a fact's arrival as authorization.

An offset marks append order, not event time or global business order. Two producers can concurrently publish revisions for the same order in reverse revision order. A relay must preserve aggregate progression or downstream code must detect gaps and handle late events. Keep one canonical serialization of keys. Changing key bytes, partitioner or partition count can move a key and invalidate ordering assumptions for a migration.

Offset differences are useful approximations of lag. Retention, compaction, control records and aborted transactional data can produce gaps in consumed offsets. Kafka log compaction retains qualifying newer records by key over time, with deletion tombstones and cleanup rules. A compacted stream is suitable for rebuilding state if its consumer semantics fit. It may lose intermediate history needed by auditors.

## 4. Internal mechanics

### Design and event path

```text
POST /orders/{id}/payment -> order revision + outbox (same local commit)
                                   |
                             keyed producer
                                   |
          order-events: P0 [A:created, A:paid, ...]  P1 [B:created, ...]
                            leader + followers          leader + followers
                               |                              |
                         shipping group members read assigned partitions
                               |                              |
                         audit group tracks its own positions
```

Assume orders have stable tenant-scoped IDs, append-only business events and bounded replay requirements. Store order state and revision in the producing service. Return an accepted result after its durable local commit. The outbox carries event ID, aggregate ID and revision, event type, schema version, timestamp and durable payload. Publish with the canonical order identity as key. Shipping stores fulfillment progress and deduplication by business operation. Audit archives under its own retention and privacy requirements. A status API reads the owning service or documents projection delay.

### Replication and acknowledgements

The leader sequences writes. Followers fetch and replicate. The in-sync replica set (ISR) represents replicas that meet Kafka's synchronization criteria. Acknowledgement settings trade latency against the risk of losing acknowledged records.

| Producer value | Success is based on | Consequence |
|---|---|---|
| acks=0 | Producer proceeds without broker acknowledgement | Sender has no broker result and can miss lost records |
| acks=1 | Leader accepted the write locally | A leader failure before replication can lose acknowledged data |
| acks=all | Required acknowledgement from the current ISR through the leader | min.insync.replicas can force rejection when too few remain |

With replication factor three, min.insync.replicas two and acks=all, one lagging or unavailable replica can leave writes available with two eligible replicas. With only one ISR member, the producer cannot get a successful all-ISR write under that minimum. Cluster defaults, eligible elections and correlated failures matter. Acknowledgement is not an application-level business commit or a per-record disk flush on every replica. Allowing an out-of-sync replica to lead may discard data. In KRaft clusters controller quorum manages metadata and leadership. It is distinct from each data partition's replicas.

Producers batch records, compress batches and retry eligible failures within their delivery timeout. An idempotent producer uses broker-tracked producer identity and sequence to suppress duplicate retry appends under its configuration. Kafka 3.9 requires compatible acks, retries and max in-flight settings for idempotence. A new application send of the same order event is a separate request. The broker does not infer business identity from equal payloads.

### Group progress and reassignment

A subscribed consumer discovers its coordinator and joins the group. Active members receive assignments based on their subscription and assignor. Membership, subscriptions and partition metadata can change, causing reassignment. Classic eager rebalances revoke all assignments before redistribution. Cooperative assignment can preserve unaffected assignments where supported and configured. Static membership can reduce churn for short restarts but changes how quickly departed members are replaced.

Poll advances the consumer's local position as it yields records. A commit stores the next offset for a partition. A rebalance or restart uses committed progress when available. When no valid position exists the consumer applies its offset reset policy. Earliest means earliest **available** data. Latest can intentionally skip existing records. None surfaces the missing position as an error. Poll within the configured interval and bound per-poll processing. Consumers and their commits should remain on the owning thread. If workers process asynchronously, pause partitions under pressure, maintain ownership boundaries and only advance a completed contiguous prefix for each partition.

At-most-once consumption can commit before effect and lose work after a crash. At-least-once works by retrying from an uncommitted position and allowing duplicate effects unless deduplicated. Kafka transactions can atomically combine Kafka output records and offsets for Kafka-to-Kafka processing with suitable isolation, transaction IDs and recovery. An external HTTP call or SQL commit remains an independent decision. Section G08 develops those boundaries.

### Schema evolution

Use a versioned envelope and a contract such as Avro, Protobuf or JSON Schema with an explicit compatibility mode. Backward compatibility lets a new reader consume older data. Forward compatibility makes a new writer's data readable by older readers under the format's rules. Full requires both. Transitive modes check more than the immediately previous schema. Default values, field numbers, enum changes and deleted fields behave differently across formats. Check compatibility with retained data and both rollout orders. Compatibility tooling validates structural rules. It cannot detect a change of meaning from cents to dollars in an unchanged integer field.

## 5. Implementation

### Minimal append and consume sequence

```text
send(key=A, value=OrderCreated) -> partition 0 offset 4
send(key=A, value=OrderPaid)    -> partition 0 offset 5
poll shipping -> process both -> commit next offset 6 for partition 0
poll audit    -> positions driven by audit's own commits
```

Offsets above are illustrative. Inspect metadata returned by the client rather than predicting it.

### Executable local broker exercise

Use the existing local Docker context and Maven on Java 25 from the repository root. The test creates a temporary broker and an isolated test topic, with synthetic data and a dynamically mapped endpoint. Keep the test listener local to the development environment. The broker uses replication factor one. Managed dependencies come from the Spring Boot 3.5.16 parent and the lab uses the Kafka client directly.

```shell
mvn -f examples/G07-event-driven-architecture-and-kafka/pom.xml clean verify
```

Expect one passing integration test and BUILD SUCCESS. The fixture uses simple version-prefixed strings to focus on progress and partitions. Use registered schemas and serialized event envelopes in a real deployment. The lab sends synchronously to make the append order observable. Production batching, callbacks, error handling and shutdown guarantees need a throughput-aware design.

#### [pom.xml](../../examples/G07-event-driven-architecture-and-kafka/pom.xml)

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
    <artifactId>g07-events</artifactId>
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

#### [src/main/java/handbook/events/OrderLog.java](../../examples/G07-event-driven-architecture-and-kafka/src/main/java/handbook/events/OrderLog.java)

```java
package handbook.events;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.clients.producer.*;
import org.apache.kafka.common.serialization.*;

final class OrderLog {
    static final String TOPIC = "order-events";
    private final String broker;

    OrderLog(String broker) { this.broker = broker; }

    void create() throws Exception {
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", broker))) {
            admin.createTopics(List.of(new NewTopic(TOPIC, 2, (short) 1)))
                .all().get(20, TimeUnit.SECONDS);
        }
    }

    KafkaProducer<String,String> publisher() {
        return new KafkaProducer<>(Map.of(
            "bootstrap.servers", broker, "acks", "all",
            "enable.idempotence", true, "max.block.ms", 15000,
            "request.timeout.ms", 10000, "delivery.timeout.ms", 20000),
            new StringSerializer(), new StringSerializer());
    }

    KafkaConsumer<String,String> reader(String group) {
        var client = new KafkaConsumer<>(Map.of(
            "bootstrap.servers", broker, "group.id", group,
            "enable.auto.commit", false, "auto.offset.reset", "earliest",
            "default.api.timeout.ms", 20000),
            new StringDeserializer(), new StringDeserializer());
        client.subscribe(List.of(TOPIC));
        return client;
    }

    static List<ConsumerRecord<String,String>> collect(
            KafkaConsumer<String,String> reader, int minimum) {
        if (minimum < 1) throw new IllegalArgumentException();
        var result = new ArrayList<ConsumerRecord<String,String>>();
        long start = System.nanoTime();
        while (result.size() < minimum) {
            if (System.nanoTime() - start >= Duration.ofSeconds(25).toNanos())
                throw new IllegalStateException("received " + result.size());
            reader.poll(Duration.ofMillis(250)).forEach(result::add);
        }
        return result;
    }
}
```

## 6. Alternatives and trade-offs

| Choice | Strength | Cost |
|---|---|---|
| One partition | Total append order in the topic and simple assignment | One leader path and one active reader per group |
| Key by order | Order-local sequencing and parallel processing | A hot key remains confined to one partition |
| Key by tenant | All events for a tenant share placement under stable mapping | Large tenants can saturate a partition |
| Dedicated consumer group | Independent replay, position and deployment | Additional fetch and processing load |
| Several consumers in one group | Parallel instances share work | Rebalances and no benefit past assigned partitions |
| HTTP query | Immediate result from the owner when reachable | Temporal coupling and burst load on the owner |
| Retained events and projection | Local reads and replayable history | Projection lag, evolving contracts and recovery cost |

Choose keys from the invariant. Tenant isolation can be enforced with authentication, topic authorization and consumer checks while using a more granular order key for distribution. If aggregate ordering spans multiple input streams, collect revisions at a stateful processor or enforce order at the source.

## 7. Production considerations

Measure age of oldest unprocessed event, lag by partition, group rebalance rate and duration, active assignment, processing time, producer error rate, ISR changes, under-replicated partitions, controller health and disk runway. Aggregate lag can conceal one hot partition. Time to catch up depends on processing throughput minus incoming rate. Stop a replay job before it consumes capacity needed for fulfillment.

Broker authentication and encrypted transport should accompany per-topic produce and consume permissions and appropriately scoped group permissions. Avoid storing unnecessary private data in retained events. Treat audit retention, redaction, tombstones and archive access as contract decisions. A tombstone alone does not instantly erase storage copies.

Watch the gap between processing and committing. Commit only the highest completed contiguous prefix per partition. A late async commit retry can regress a position if carelessly applied. During revocation stop admitting work for the revoked shards, bound the drain and commit completed progress while still eligible. Any uncertainty can lead to replay. The effect should tolerate it.

Design expansion deliberately. Adding partitions can send a key's next event to a different log. A migration can publish to a versioned topic, drain the old input to a verified boundary, seed consumer state and switch producers in a coordinated sequence. Preserve deduplication across transitions. Review requirements for old and new clients before changing retention, group IDs or schemas.

## 8. Interview questions and answers

1. **Why do Kafka clients need advertised addresses after bootstrap?** Bootstrap yields cluster metadata. Clients connect to leaders and coordinators from that metadata. A reachable bootstrap IP cannot repair unreachable advertised endpoints.
2. **Can offsets across two partitions be compared?** Each belongs to a different log. Use a domain revision or explicit coordination if the business requires cross-partition order.
3. **Can two groups both process the same record?** Yes. Positions and assignments are scoped to a group. Both can read the event while it remains available.
4. **What if there are six consumers and four partitions?** At most four consumers can own work for a single-topic subscription. The assignor may balance differently across heterogeneous subscriptions.
5. **Why combine acks=all with min.insync.replicas?** The former waits for in-sync replication according to broker semantics. The latter stops the broker from treating an insufficient ISR as durable enough for those writes.
6. **Can a crash after send produce duplicates with an idempotent producer?** Retransmission of the recognized producer sequence can be deduplicated. Sending the same business operation anew after restart is a distinct request. Preserve business identity.
7. **What exactly does a committed offset represent?** The next offset the group should fetch at recovery for that partition. Commit after an appropriate effect boundary.
8. **How does a rebalance cause duplicate processing?** The previous owner may have performed effects while its offset is still uncommitted. The successor starts from the older committed position.
9. **Does an older event timestamp make a record appear earlier in the partition?** The leader's append order sets offsets. Event-time processing requires its own policy for out-of-order data.
10. **Can changing a field's units pass schema validation?** Yes if its declared type stays unchanged. Add a new field or version and test mixed-version behavior and domain meaning.

## 9. Production scenarios

### Rolling deployments cause repeated rebalances

Compare instance restarts, member IDs, processing duration and max.poll.interval.ms failures. Slow handlers can delay polling even while a process is alive. Reduce batch work, remove blocking external calls or design bounded handoff. Consider cooperative assignment and static membership with a tested upgrade strategy. Verify that reduced churn still permits prompt recovery after an actual death.

### All broker disks look healthy but one tenant is behind

Inspect per-partition append rate, lag age and key distribution. A tenant key may concentrate all traffic. If only order-local ordering is required, migrate to an order key with a cutover boundary. If tenant-wide order is required, optimize that sequential path or redesign the invariant. Adding consumers alone leaves one owner for the hot partition.

### Producer errors increase after broker maintenance

Inspect ISR shrinkage, expected replication factor and the minimum. With acks=all, failure can mean the durability policy is working. Recover replica progress before restoring full ingress. For uncertain sends use stable event identity and let the outbox relay resume. Unilaterally weakening the minimum trades away a durability requirement that should be evaluated explicitly.

### A stricter event deploy breaks replay

Pin the consumer to the last compatible build or pause it at the affected offset. Identify producer schema ID and retained writer versions. Reintroduce tolerant decoding with test fixtures for old, new and missing fields. Repair the affected consumer locally and resume from checked positions under deduplication. Resetting to latest discards pending work.

## 10. Solved problems

### 1. Size a group and estimate catch-up

Assume eight evenly loaded partitions, each member processes 250 records/s with sufficient I/O, arrivals are 1,400/s and the backlog is 180,000. Six members provide about 1,500/s under an ideal divisible-load model, leaving 100/s and taking roughly 1,800 seconds. Eight members provide about 2,000/s, leaving 600/s and taking roughly 300 seconds. A ninth member has no ninth partition.

With six members, some own two partitions. A balanced input of 175/s per partition makes a two-partition owner's 350/s exceed its 250/s. Consequently those partitions cannot drain with that assignment despite positive aggregate spare capacity. With eight members each assigned partition has 75/s spare. If the entire backlog is on partition 0, it takes roughly 2,400 seconds for that partition alone. Use per-owner and per-partition calculations before quoting a fleet estimate. With zero or negative residual rate, there is no finite catch-up time. Summing load by assignment takes O(P) time and O(C) member totals.

### 2. Compute safe commit points

Partition 0 yields offsets 20, 21 and 22. Workers complete effects for 20 and 22 while 21 is running. Partition 1 completes offset 10. Assuming the prior positions were 20 and 10, commit {P0:21, P1:11}. P0 offset 22 must remain eligible for replay if the consumer dies. Once 21 completes, P0 can advance to 23. Committing local fetch position 23 immediately would skip 21 on restart.

Track work in delivered order per partition with a completion flag. Mark finished work and retire completed entries from the front. At a stable ownership boundary commit one past the most recent retired record. Gaps created by the broker do not represent missing worker completions. Revocation discards the ownership context. Replayed 22 must see a durable effect identity. An ordered deque and offset lookup give amortized O(1) insertion, marking and retirement per record, with storage bounded by configured in-flight work. Test reverse completion, duplicate completion notifications and revocation before the gap closes.

### 3. Repair a rolling schema change

Input v1 has required integer amount in cents. v2 needs currency. Keep cents unchanged and introduce a currency field with a default only if historical currency was genuinely fixed. For example all retained payments are USD, so the new reader maps v1 {amount:1200} to USD 12.00. If history mixes currencies, look up the authoritative currency or declare v1 unsupported for operations requiring it. Guessing corrupts amounts.

Register the proposed schema under a mode appropriate to simultaneous deployments and retained versions. Deploy readers tolerant of both shapes, observe missing-field handling, then deploy writers. Check the old reader against v2 and the new reader against each retained version. Test zero amounts, high values, missing and unsupported currency. When changing representation, use an additive field and compare both during a migration. The fixed-shape conversion has constant work per event. Replay cost scales with records retained.

### 4. Reproduce partition, group and restart behavior

Append created and paid under key A. Explicitly route B to the other partition to make both testable. Shipping reads three records and verifies the order of A. After committing, append sent. Restart shipping, read sent and close before committing. Now append delivered for A and paid for B. The retry collects all three pending records. Only the first A record (sent) completes. The minimum passed to collect is a lower bound because each poll can return more. A no-argument commit here would checkpoint both poll positions. Commit only A's processed prefix at sent.offset() + 1, leaving B unchanged. The initial full-batch commit is safe because every record was checked. Close and reopen before continuing so unchecked records return from the committed offsets. A long-lived consumer must retain pending work or seek back before polling ahead. This requires stable ownership and ordered processing per partition. Audit uses a new group and receives all six retained records, with A in producer order. Invalid collection limits fail immediately. The fixture accumulates O(n) results. A production listener should process bounded batches.

#### [src/test/java/handbook/events/OrderLogTest.java](../../examples/G07-event-driven-architecture-and-kafka/src/test/java/handbook/events/OrderLogTest.java)

```java
package handbook.events;

import java.util.*;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.clients.producer.*;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.*;
import org.testcontainers.kafka.ConfluentKafkaContainer;
import static org.junit.jupiter.api.Assertions.*;

class OrderLogTest {
    static RecordMetadata send(KafkaProducer<String,String> p, String key, String value)
            throws Exception {
        return p.send(new ProducerRecord<>(OrderLog.TOPIC, key, value))
                .get(25, TimeUnit.SECONDS);
    }

    @Test @Timeout(150)
    void groupProgressAndIndependentReplay() throws Exception {
        try (var kafka = new ConfluentKafkaContainer("confluentinc/cp-kafka:7.6.1")) {
            kafka.start();
            var log = new OrderLog(kafka.getBootstrapServers());
            log.create();
            try (var p = log.publisher()) {
                var first = send(p, "A", "v1:created");
                var second = send(p, "A", "v1:paid");
                assertEquals(first.partition(), second.partition());
                assertTrue(second.offset() > first.offset());
                var tp = new TopicPartition(OrderLog.TOPIC, first.partition());
                var other = 1 - first.partition();
                p.send(new ProducerRecord<>(OrderLog.TOPIC, other, "B", "v1:created"))
                    .get(25, TimeUnit.SECONDS);
                try (var c = log.reader("shipping")) {
                    var batch = OrderLog.collect(c, 3);
                    assertEquals(3, batch.size());
                    assertEquals(2, c.assignment().size());
                    assertEquals(List.of("v1:created", "v1:paid"), batch.stream()
                        .filter(r -> r.key().equals("A")).map(ConsumerRecord::value).toList());
                    assertTrue(batch.stream().anyMatch(r ->
                        r.key().equals("B") && r.partition() == other));
                    assertNull(c.committed(Set.of(tp)).get(tp));
                    c.commitSync();
                    assertEquals(second.offset() + 1, c.committed(Set.of(tp)).get(tp).offset());
                }
                send(p, "A", "v1:sent");
                try (var restarted = log.reader("shipping")) {
                    var next = OrderLog.collect(restarted, 1);
                    assertEquals(List.of("v1:sent"),
                        next.stream().map(ConsumerRecord::value).toList());
                    // Close before commit to simulate lost progress.
                }
                var delivered = send(p, "A", "v1:delivered");
                var paid = p.send(new ProducerRecord<>(OrderLog.TOPIC, other, "B", "v1:paid"))
                    .get(25, TimeUnit.SECONDS);
                var otherTp = new TopicPartition(OrderLog.TOPIC, other);
                try (var retried = log.reader("shipping")) {
                    var pending = OrderLog.collect(retried, 3);
                    assertEquals(3, pending.size());
                    var sent = pending.stream().filter(r -> r.partition() == tp.partition())
                        .findFirst().orElseThrow();
                    assertEquals("v1:sent", sent.value());
                    // Only the first delivered record of this partition completed.
                    retried.commitSync(Map.of(tp, new OffsetAndMetadata(sent.offset() + 1)));
                    var positions = retried.committed(Set.of(tp, otherTp));
                    assertEquals(delivered.offset(), positions.get(tp).offset());
                    assertEquals(paid.offset(), positions.get(otherTp).offset());
                }
                try (var resumed = log.reader("shipping")) {
                    var remaining = OrderLog.collect(resumed, 2);
                    assertEquals(2, remaining.size());
                    assertTrue(remaining.stream().anyMatch(r ->
                        r.key().equals("A") && r.value().equals("v1:delivered")));
                    assertTrue(remaining.stream().anyMatch(r ->
                        r.key().equals("B") && r.value().equals("v1:paid")));
                }
                try (var audit = log.reader("audit")) {
                    var all = OrderLog.collect(audit, 6);
                    assertEquals(6, all.size());
                    assertEquals(List.of("v1:created", "v1:paid", "v1:sent", "v1:delivered"), all.stream()
                        .filter(r -> r.key().equals("A")).map(ConsumerRecord::value).toList());
                    assertThrows(IllegalArgumentException.class, () -> OrderLog.collect(audit, 0));
                }
            }
        }
    }
}
```



## 11. Quick revision

- Partition keys select placement and constrain ordering. Offsets belong to one partition.
- Replication protects append state. Configure acknowledgement and ISR requirements together.
- Poll position and committed position serve different purposes.
- A group enables parallel ownership. Independent groups enable independent progress.
- Schema compatibility preserves readable shapes. Semantic changes need domain tests.
- Rebalance and crash recovery can repeat effects. Use stable business identity.

## 12. References

- [Apache Kafka 3.9 design and delivery semantics](https://kafka.apache.org/39/design/design/)
- [Kafka 3.9 producer configuration](https://kafka.apache.org/39/configuration/producer-configs/)
- [Kafka 3.9 consumer configuration](https://kafka.apache.org/39/configuration/consumer-configs/)
- [KafkaConsumer 3.9.2 API and group progress](https://kafka.apache.org/39/javadoc/org/apache/kafka/clients/consumer/KafkaConsumer.html)
- [Testcontainers Kafka module](https://java.testcontainers.org/modules/kafka/)
- [Confluent schema evolution and compatibility](https://docs.confluent.io/platform/current/schema-registry/fundamentals/schema-evolution.html)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · G06 — Distributed transactions and Sagas](G06-distributed-transactions-and-sagas.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**G07 generated.** Next is [G08 — Reliable message processing](G08-reliable-message-processing.md) (P0).

**Remediation verification.** One expanded test passed with zero skips. After processing sent, shipping resumed with A delivered and B paid. Independent replay saw six records.

**Original verification.** Maven 3.9.9 clean verify on Temurin Java 25.0.5.1 passed the single multi-stage integration test with zero failures, errors or skips. Kafka client 3.9.2 and Testcontainers 1.21.4 used a disposable cp-kafka:7.6.1 broker. Transient coordinator discovery recovered during startup. The test covered keyed partition ordering, a second partition, offset commit and restart, uncommitted replay and an independent group. Multi-broker failover, schema registry and concurrent group reassignment are design discussions.
