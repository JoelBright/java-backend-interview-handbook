import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

public final class TrackingProjection {
    enum State { RECEIVED, IN_TRANSIT, DELIVERED }
    record Scan(String parcel, long revision, State state) {
        Scan {
            if (parcel.isBlank() || revision <= 0 || state == null) throw new IllegalArgumentException();
        }
    }

    static final class Projection {
        private final Map<String,Scan> current = new HashMap<>();

        void receive(Scan incoming) {
            Scan old = current.get(incoming.parcel());
            if (old != null) {
                if (incoming.revision() < old.revision()) return;
                if (incoming.revision() == old.revision()) {
                    if (!old.equals(incoming)) throw new IllegalArgumentException("revision conflict");
                    return;
                }
                if (incoming.state().compareTo(old.state()) < 0)
                    throw new IllegalArgumentException("state regression");
            }
            current.put(incoming.parcel(), incoming);
        }

        Optional<Scan> read(String parcel, long minimum) {
            if (minimum < 0) throw new IllegalArgumentException("invalid minimum revision");
            return Optional.ofNullable(current.get(parcel)).filter(scan -> scan.revision() >= minimum);
        }
    }

    static long storedBytes(long eventsPerDay, long bytesPerEvent, long days) {
        if (eventsPerDay < 0 || bytesPerEvent < 1 || days < 1) throw new IllegalArgumentException();
        return Math.multiplyExact(Math.multiplyExact(eventsPerDay, bytesPerEvent), days);
    }

    public static void main(String[] args) {
        if (!TrackingProjection.class.desiredAssertionStatus())
            throw new IllegalStateException("enable assertions");
        var projection = new Projection();
        assert projection.read("p1", 0).isEmpty();
        var transit = new Scan("p1", 2, State.IN_TRANSIT);
        var delivered = new Scan("p1", 4, State.DELIVERED);
        projection.receive(transit);
        assert projection.read("p1", 3).isEmpty();
        projection.receive(delivered);
        projection.receive(new Scan("p1", 1, State.RECEIVED));
        projection.receive(delivered);
        assert projection.read("p1", 4).orElseThrow().equals(delivered);
        for (Scan invalid : new Scan[]{new Scan("p1", 4, State.IN_TRANSIT),
                new Scan("p1", 5, State.IN_TRANSIT)}) {
            try {
                projection.receive(invalid);
                throw new AssertionError("accepted " + invalid);
            } catch (IllegalArgumentException expected) {
                assert projection.read("p1", 4).orElseThrow().equals(delivered);
            }
        }
        projection.receive(new Scan("p2", 1, State.RECEIVED));
        assert projection.read("p2", 1).orElseThrow().state() == State.RECEIVED;
        assert storedBytes(8_000_000, 600, 30) == 144_000_000_000L;
        System.out.println("projection, freshness and storage estimates passed");
    }
}
