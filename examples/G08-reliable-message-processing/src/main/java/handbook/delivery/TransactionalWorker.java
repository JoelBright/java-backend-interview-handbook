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
