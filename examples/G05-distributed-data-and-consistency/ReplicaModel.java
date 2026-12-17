import java.util.Optional;

public final class ReplicaModel {
    record Price(long version, int cents) {
        Price {
            if (version < 0 || cents < 0) throw new IllegalArgumentException();
        }
    }

    static final class Replica {
        private Price current = new Price(0, 900);

        void install(Price snapshot) {
            if (snapshot.version() == current.version() && !snapshot.equals(current))
                throw new IllegalStateException("conflicting snapshot");
            if (snapshot.version() > current.version()) current = snapshot;
        }

        Optional<Price> read(long minimum) {
            if (minimum < 0) throw new IllegalArgumentException();
            return current.version() >= minimum ? Optional.of(current) : Optional.empty();
        }
    }

    static Optional<Price> route(Replica local, Optional<Replica> leader, long minimum) {
        return local.read(minimum).or(() -> leader.flatMap(r -> r.read(minimum)));
    }

    // One complete replacement per token. Equality allows identical replay only.
    static final class Resource {
        private long fence;
        private String report;

        synchronized boolean publish(long token, String replacement) {
            if (token <= 0 || replacement == null) throw new IllegalArgumentException();
            if (token == fence) return replacement.equals(report);
            if (token < fence) return false;
            fence = token;
            report = replacement;
            return true;
        }
    }

    static void rejects(Class<? extends RuntimeException> type, Runnable action) {
        try {
            action.run();
            throw new AssertionError("expected rejection");
        } catch (RuntimeException e) {
            if (!type.isInstance(e)) throw e;
        }
    }

    public static void main(String[] args) {
        if (!ReplicaModel.class.desiredAssertionStatus())
            throw new IllegalStateException("use -ea");
        Replica primary = new Replica();
        Replica follower = new Replica();
        Price v1 = new Price(1, 950);
        Price v2 = new Price(2, 980);
        primary.install(v1);
        assert follower.read(0).orElseThrow().cents() == 900;
        assert route(follower, Optional.of(primary), 1).orElseThrow().equals(v1);
        assert route(follower, Optional.empty(), 1).isEmpty();
        primary.install(v2);
        follower.install(v1);
        assert route(follower, Optional.of(primary), 1).orElseThrow().equals(v1);
        assert route(follower, Optional.of(primary), 2).orElseThrow().equals(v2);
        follower.install(v2);
        follower.install(v1);
        follower.install(v2);
        assert route(follower, Optional.empty(), 2).orElseThrow().equals(v2);
        assert route(follower, Optional.of(primary), 3).isEmpty();
        rejects(IllegalStateException.class, () -> follower.install(new Price(2, 999)));
        rejects(IllegalArgumentException.class, () -> follower.read(-1));

        Resource resource = new Resource();
        assert resource.publish(42, "new");
        assert !resource.publish(41, "late");
        assert resource.publish(42, "new");
        assert !resource.publish(42, "different");
        assert resource.publish(43, "next");
        assert !resource.publish(42, "new");
        rejects(IllegalArgumentException.class, () -> resource.publish(0, "bad"));
        System.out.println("session floor, convergence and fencing passed");
    }
}
