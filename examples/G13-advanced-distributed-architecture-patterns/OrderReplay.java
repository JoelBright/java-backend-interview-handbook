import java.util.ArrayList;
import java.util.List;

public final class OrderReplay {
    sealed interface Event permits Placed, Paid, Cancelled {}
    record Placed(long cents) implements Event {}
    record Paid() implements Event {}
    record Cancelled() implements Event {}
    record Entry(int revision, Event event) {}
    enum State { ABSENT, PENDING, PAID, CANCELLED }
    record View(int revision, State state, long cents) {
        static View empty() { return new View(0, State.ABSENT, 0); }

        View apply(Entry entry) {
            if (entry.revision() != revision + 1)
                throw new IllegalArgumentException("revision gap");
            return switch (entry.event()) {
                case Placed p when state == State.ABSENT && p.cents() > 0 ->
                    new View(entry.revision(), State.PENDING, p.cents());
                case Paid ignored when state == State.PENDING ->
                    new View(entry.revision(), State.PAID, cents);
                case Cancelled ignored when state == State.PENDING ->
                    new View(entry.revision(), State.CANCELLED, cents);
                default -> throw new IllegalStateException("invalid order transition");
            };
        }
    }

    static final class Stream {
        private final List<Entry> history = new ArrayList<>();
        private View state = View.empty();

        synchronized Entry append(int expectedRevision, Event event) {
            if (expectedRevision != state.revision())
                throw new IllegalStateException("concurrent revision");
            var entry = new Entry(Math.incrementExact(expectedRevision), event);
            View next = state.apply(entry);
            history.add(entry);
            state = next;
            return entry;
        }

        synchronized List<Entry> history() { return List.copyOf(history); }
    }

    static final class Projection {
        private final List<Entry> applied = new ArrayList<>();
        private View view = View.empty();

        void deliver(Entry entry) {
            if (entry.revision() < 1) throw new IllegalArgumentException("invalid revision");
            if (entry.revision() <= view.revision()) {
                if (!applied.get(entry.revision() - 1).equals(entry))
                    throw new IllegalStateException("conflicting replay");
                return;
            }
            View next = view.apply(entry);
            applied.add(entry);
            view = next;
        }
    }

    static void fails(Class<? extends RuntimeException> type, Runnable action) {
        try {
            action.run();
            throw new AssertionError("expected rejection");
        } catch (RuntimeException failure) {
            if (!type.isInstance(failure)) throw failure;
        }
    }

    public static void main(String[] args) {
        if (!OrderReplay.class.desiredAssertionStatus()) throw new IllegalStateException("use -ea");
        var source = new Stream();
        fails(IllegalStateException.class, () -> source.append(0, new Paid()));
        Entry placed = source.append(0, new Placed(1200));
        fails(IllegalStateException.class, () -> source.append(0, new Cancelled()));
        Entry paid = source.append(1, new Paid());
        fails(IllegalStateException.class, () -> source.append(2, new Cancelled()));
        assert source.history().size() == 2;

        var live = new Projection();
        fails(IllegalArgumentException.class, () -> live.deliver(paid));
        assert live.view.equals(View.empty());
        live.deliver(placed);
        live.deliver(placed);
        fails(IllegalStateException.class, () -> live.deliver(new Entry(1, new Placed(999))));
        live.deliver(paid);
        live.deliver(placed);
        var rebuild = new Projection();
        source.history().forEach(rebuild::deliver);
        assert live.view.equals(new View(2, State.PAID, 1200));
        assert rebuild.view.equals(live.view);
        System.out.println("revision, duplicate, gap and replay checks passed");
    }
}
