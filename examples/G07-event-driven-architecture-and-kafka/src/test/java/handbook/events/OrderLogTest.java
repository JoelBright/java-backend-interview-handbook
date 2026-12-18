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
