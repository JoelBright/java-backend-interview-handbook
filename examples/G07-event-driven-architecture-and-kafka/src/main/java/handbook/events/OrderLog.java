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
