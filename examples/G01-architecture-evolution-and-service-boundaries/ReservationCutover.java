import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

public final class ReservationCutover {
    record Command(String key, int seats) {
        Command {
            if (key == null || key.isBlank() || seats <= 0) throw new IllegalArgumentException();
        }
    }

    record Receipt(int requested, boolean accepted, int remainingAtDecision) {}

    record Snapshot(int initial, int remaining, Map<String, Receipt> receipts) {
        Snapshot {
            receipts = Map.copyOf(receipts);
            if (remaining < 0 || remaining > initial) {
                throw new IllegalArgumentException("inventory mismatch");
            }
            var accepted = new HashMap<Integer, Integer>();
            for (var entry : receipts.entrySet()) {
                Receipt r = entry.getValue();
                new Command(entry.getKey(), r.requested());
                int after = r.remainingAtDecision();
                if (after < remaining || after > initial) {
                    throw new IllegalArgumentException("impossible balance");
                }
                if (r.accepted() && accepted.put(after, r.requested()) != null) {
                    throw new IllegalArgumentException("duplicate balance");
                }
            }
            // Positive reservations strictly decrease stock. Walk the chain backwards.
            int balance = remaining;
            int visited = 0;
            while (balance < initial) {
                Integer amount = accepted.get(balance);
                if (amount == null || amount > initial - balance) {
                    throw new IllegalArgumentException("broken reservation history");
                }
                balance += amount;
                visited++;
            }
            if (visited != accepted.size()) throw new IllegalArgumentException("orphan receipt");
            for (Receipt r : receipts.values()) {
                int after = r.remainingAtDecision();
                if (!r.accepted() && (r.requested() <= after
                        || (after != initial && !accepted.containsKey(after)))) {
                    throw new IllegalArgumentException("impossible rejection");
                }
            }
        }
    }

    interface Inventory {
        Receipt reserve(long epoch, Command command);
    }

    static final class Owner implements Inventory {
        private final int initial;
        private int remaining;
        private final Map<String, Receipt> receipts;
        private final long epoch;
        private boolean active = true;

        Owner(long epoch, Snapshot snapshot) {
            this.epoch = epoch;
            initial = snapshot.initial();
            remaining = snapshot.remaining();
            receipts = new HashMap<>(snapshot.receipts());
        }

        @Override
        public synchronized Receipt reserve(long expected, Command command) {
            if (!active || expected != epoch) throw new IllegalStateException("stale route");
            Receipt prior = receipts.get(command.key());
            if (prior != null) {
                if (prior.requested() != command.seats()) {
                    throw new IllegalArgumentException("key reused with changed payload");
                }
                return prior;
            }
            boolean accepted = remaining >= command.seats();
            if (accepted) remaining -= command.seats();
            var receipt = new Receipt(command.seats(), accepted, remaining);
            receipts.put(command.key(), receipt);
            return receipt;
        }

        synchronized Snapshot freeze(long expected) {
            if (!active || expected != epoch) throw new IllegalStateException("stale route");
            active = false;
            return new Snapshot(initial, remaining, receipts);
        }
    }

    record Route(long epoch, Inventory destination) {
        Receipt submit(Command command) { return destination.reserve(epoch, command); }
    }

    private static void expect(Class<? extends RuntimeException> type, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException failure) {
            if (type.isInstance(failure)) return;
            throw failure;
        }
        throw new AssertionError("missing " + type.getSimpleName());
    }

    public static void main(String[] args) {
        if (!ReservationCutover.class.desiredAssertionStatus()) throw new IllegalStateException("use -ea");
        var old = new Owner(1, new Snapshot(5, 5, Map.of()));
        var cached = new Route(1, old);
        var request = new Command("trip-1", 3);
        var original = cached.submit(request);
        assert original.equals(new Receipt(3, true, 2));
        var rejected = cached.submit(new Command("trip-2", 4));
        assert !rejected.accepted();

        Snapshot state = old.freeze(1);
        assert state.receipts().size() == 2;
        expect(IllegalStateException.class, () -> cached.submit(new Command("late", 1)));
        expect(IllegalArgumentException.class, () -> new Snapshot(5, 2, Map.of()));

        expect(IllegalArgumentException.class, () -> new Snapshot(1, 2,
                Map.of("x", new Receipt(-1, true, 2))));
        expect(IllegalArgumentException.class, () -> new Snapshot(1, 1,
                Map.of("x", new Receipt(0, false, 1))));
        expect(IllegalArgumentException.class, () -> new Snapshot(1, 0,
                Map.of(" ", new Receipt(1, true, 0))));
        expect(IllegalArgumentException.class, () -> new Snapshot(2, 0,
                Map.of("x", new Receipt(1, true, 0), "y", new Receipt(1, true, 0))));
        expect(IllegalArgumentException.class, () -> new Snapshot(2, 0,
                Map.of("x", new Receipt(2, true, 0), "y", new Receipt(2, false, 1))));
        expect(IllegalArgumentException.class, () -> new Snapshot(2, 2,
                Map.of("x", new Receipt(2, false, 2))));
        new Snapshot(Integer.MAX_VALUE, 0,
                Map.of("max", new Receipt(Integer.MAX_VALUE, true, 0)));

        var replacement = new Owner(2, state);
        var current = new Route(2, replacement);
        expect(IllegalStateException.class, () -> replacement.reserve(1, request));
        assert Objects.equals(current.submit(request), original);
        assert current.submit(new Command("trip-2", 4)).equals(rejected);
        expect(IllegalArgumentException.class, () -> current.submit(new Command("trip-1", 1)));
        assert current.submit(new Command("trip-3", 2)).equals(new Receipt(2, true, 0));
        assert !current.submit(new Command("trip-4", 1)).accepted();

        // A reverse migration must include writes accepted at the replacement.
        var back = new Route(3, new Owner(3, replacement.freeze(2)));
        expect(IllegalStateException.class, () -> current.submit(request));
        assert back.submit(request).equals(original);
        assert !back.submit(new Command("trip-5", 1)).accepted();
        expect(IllegalArgumentException.class, () -> new Command("invalid", 0));
        System.out.println("migration, retry, stale routes and reverse migration verified");
    }
}
