import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.LongSupplier;

public final class RouteTable {
    record Endpoint(String name, boolean ready, boolean draining) {
        Endpoint {
            if (name == null || !name.matches("[a-z][a-z0-9-]{0,31}")) {
                throw new IllegalArgumentException("invalid endpoint ID");
            }
        }
    }

    record Snapshot(long revision, long received, List<String> eligible) {
        Snapshot {
            if (revision <= 0) throw new IllegalArgumentException("revision");
            eligible = List.copyOf(eligible);
        }
    }

    record Decision(int status, long revision, Optional<String> target) {}

    private final AtomicReference<Snapshot> current = new AtomicReference<>();
    private final AtomicLong cursor = new AtomicLong();
    private final LongSupplier nanos;
    private final long maxAge;

    RouteTable(LongSupplier nanos, Duration lease) {
        this.nanos = Objects.requireNonNull(nanos);
        maxAge = lease.toNanos();
        if (maxAge <= 0) throw new IllegalArgumentException("lease");
    }

    boolean publish(long revision, List<Endpoint> endpoints) {
        var seen = new HashSet<String>();
        var eligible = new ArrayList<String>();
        for (Endpoint endpoint : List.copyOf(endpoints)) {
            if (!seen.add(endpoint.name())) throw new IllegalArgumentException("duplicate");
            if (endpoint.ready() && !endpoint.draining()) eligible.add(endpoint.name());
        }
        var next = new Snapshot(revision, nanos.getAsLong(), eligible);
        for (;;) {
            Snapshot before = current.get();
            if (before != null && revision <= before.revision()) return false;
            if (current.compareAndSet(before, next)) return true;
        }
    }

    Decision choose(String method, String canonicalPath) {
        Snapshot view = current.get();
        long revision = view == null ? 0 : view.revision();
        if (!"GET".equals(method) || !"/quotes".equals(canonicalPath)) {
            return new Decision(404, revision, Optional.empty());
        }
        if (view == null || view.eligible().isEmpty() ||
                nanos.getAsLong() - view.received() >= maxAge) {
            return new Decision(503, revision, Optional.empty());
        }
        int index = Math.floorMod(cursor.getAndIncrement(), view.eligible().size());
        return new Decision(200, revision, Optional.of(view.eligible().get(index)));
    }

    private static Endpoint up(String name) { return new Endpoint(name, true, false); }

    public static void main(String[] args) {
        if (!RouteTable.class.desiredAssertionStatus()) throw new IllegalStateException("use -ea");
        var clock = new AtomicLong();
        var router = new RouteTable(clock::get, Duration.ofSeconds(5));
        assert router.choose("GET", "/quotes").status() == 503;
        assert router.publish(1, List.of(up("a"), up("b"),
                new Endpoint("c", false, false), new Endpoint("d", true, true)));
        for (String name : List.of("a", "b", "a", "b")) {
            assert router.choose("GET", "/quotes").target().orElseThrow().equals(name);
        }
        Decision inFlight = router.choose("GET", "/quotes");
        assert router.publish(3, List.of(up("b")));
        assert !router.publish(2, List.of(up("a")));
        assert inFlight.target().orElseThrow().equals("a");
        assert router.choose("GET", "/quotes").target().orElseThrow().equals("b");
        try {
            router.publish(4, List.of(up("a"), up("a")));
            throw new AssertionError("duplicate accepted");
        } catch (IllegalArgumentException expected) {
            assert router.choose("GET", "/quotes").revision() == 3;
        }
        assert router.choose("POST", "/quotes").status() == 404;
        assert router.choose("GET", "/quotes/private").status() == 404;
        assert router.publish(5, List.of());
        assert router.choose("GET", "/quotes").status() == 503;
        assert router.publish(6, List.of(up("c")));
        clock.set(Duration.ofSeconds(5).toNanos());
        assert router.choose("GET", "/quotes").status() == 503;
        assert !router.publish(6, List.of(up("c")));
        assert router.publish(7, List.of(up("c")));
        assert router.choose("GET", "/quotes").target().orElseThrow().equals("c");
        System.out.println("routing, drain, revision, expiry and recovery verified");
    }
}
