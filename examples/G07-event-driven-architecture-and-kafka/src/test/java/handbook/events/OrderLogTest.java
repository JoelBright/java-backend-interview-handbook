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
                try (var retried = log.reader("shipping")) {
                    assertEquals("v1:sent", OrderLog.collect(retried, 1).getFirst().value());
                    retried.commitSync();
                }
                try (var audit = log.reader("audit")) {
                    var all = OrderLog.collect(audit, 4);
                    assertEquals(4, all.size());
                    assertEquals(List.of("v1:created", "v1:paid", "v1:sent"), all.stream()
                        .filter(r -> r.key().equals("A")).map(ConsumerRecord::value).toList());
                    assertThrows(IllegalArgumentException.class, () -> OrderLog.collect(audit, 0));
                }
            }
        }
    }
}
