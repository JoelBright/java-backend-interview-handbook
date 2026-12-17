import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public final class OrderDeliveryModel {
    record Event(String id, String order, long cents) {
        Event {
            if (id.isBlank() || order.isBlank() || cents <= 0) throw new IllegalArgumentException();
        }
    }
    record Delivery(Event event, int count) {}

    static final class Writer {
        private final Set<String> accepted = new HashSet<>();
        private final Map<String,Event> outbox = new HashMap<>();

        void commit(Event event) {
            if (accepted.contains(event.order())) throw new IllegalStateException("duplicate order");
            if (outbox.containsKey(event.id())) throw new IllegalStateException("duplicate event");
            accepted.add(event.order());
            outbox.put(event.id(), event);
        }
    }

    static final class Consumer {
        private final Map<String,Event> seen = new HashMap<>();
        private final Map<String,Long> ledger = new HashMap<>();

        boolean commit(Delivery delivery) {
            var event = delivery.event();
            var prior = seen.get(event.id());
            if (prior != null) {
                if (!prior.equals(event)) throw new IllegalArgumentException("conflicting event");
                return false;
            }
            Long existing = ledger.get(event.order());
            if (existing != null && existing != event.cents())
                throw new IllegalArgumentException("conflicting amount");
            ledger.putIfAbsent(event.order(), event.cents());
            seen.put(event.id(), event);
            return existing == null;
        }
    }

    static int replicas(int zones, long peak, long usablePerReplica) {
        if (zones < 2 || peak <= 0 || usablePerReplica <= 0) throw new IllegalArgumentException();
        long usablePerSlot = Math.multiplyExact((long) zones - 1, usablePerReplica);
        return Math.toIntExact(Math.ceilDiv(peak, usablePerSlot));
    }

    public static void main(String[] args) {
        if (!OrderDeliveryModel.class.desiredAssertionStatus())
            throw new IllegalStateException("use -ea");
        var writer = new Writer();
        var event = new Event("created-41", "order-41", 1200);
        writer.commit(event);
        assert writer.accepted.contains(event.order()) && writer.outbox.get(event.id()).equals(event);
        var audit = new Consumer();
        var fulfillment = new Consumer();
        assert audit.commit(new Delivery(event, 1));
        assert fulfillment.commit(new Delivery(event, 1));
        // The fulfillment worker committed but lost the delete acknowledgement.
        assert !fulfillment.commit(new Delivery(event, 2));
        assert !fulfillment.commit(new Delivery(new Event("repair-41", "order-41", 1200), 1));
        try {
            fulfillment.commit(new Delivery(new Event("created-41", "order-41", 999), 3));
            throw new AssertionError("conflicting event accepted");
        } catch (IllegalArgumentException expected) {
            assert fulfillment.ledger.get("order-41") == 1200;
        }
        assert audit.ledger.size() == 1 && fulfillment.ledger.size() == 1;
        assert replicas(3, 480, 80) == 3;
        assert replicas(3, 481, 80) == 4;
        assert replicas(2, 480, 80) == 6;
        System.out.println("fanout, idempotent delivery and AZ capacity checks passed");
    }
}
