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
