import java.util.Map;
import java.util.Objects;

public final class MigrationGate {
    enum Owner { LEGACY, NEW }
    record Snapshot(long revision, Map<String,String> values) {
        Snapshot {
            if (revision < 0) throw new IllegalArgumentException("invalid revision");
            values = Map.copyOf(values);
        }
    }
    record Route(long epoch, Owner owner) {}

    static final class Gate {
        private Route route = new Route(1, Owner.LEGACY);

        synchronized Route current() { return route; }

        synchronized boolean transfer(long expectedEpoch, Owner successor,
                Snapshot source, Snapshot target, boolean quiesced, boolean targetCompatible) {
            if (expectedEpoch != route.epoch() || successor == route.owner()
                    || !quiesced || !targetCompatible || !source.equals(target)) return false;
            route = new Route(Math.incrementExact(route.epoch()), Objects.requireNonNull(successor));
            return true;
        }

        synchronized boolean accepts(Owner writer, long epoch) {
            return writer == route.owner() && epoch == route.epoch();
        }
    }

    public static void main(String[] args) {
        if (!MigrationGate.class.desiredAssertionStatus()) throw new IllegalStateException("use -ea");
        var authority = new Gate();
        var legacy = new Snapshot(10, Map.of("C","active"));
        var lagging = new Snapshot(9, Map.of("C","active"));
        var drift = new Snapshot(10, Map.of("C","disabled"));
        assert authority.accepts(Owner.LEGACY,1);
        assert !authority.transfer(1,Owner.NEW,legacy,lagging,true,true);
        assert !authority.transfer(1,Owner.NEW,legacy,drift,true,true);
        assert !authority.transfer(1,Owner.NEW,legacy,legacy,false,true);
        assert authority.transfer(1,Owner.NEW,legacy,legacy,true,true);
        assert !authority.accepts(Owner.LEGACY,1);
        assert authority.accepts(Owner.NEW,2);
        var updated = new Snapshot(11, Map.of("C","inactive"));
        assert !authority.transfer(2,Owner.LEGACY,updated,legacy,true,true);
        assert !authority.transfer(2,Owner.LEGACY,updated,updated,true,false);
        assert !authority.transfer(1,Owner.LEGACY,updated,updated,true,true);
        assert authority.transfer(2,Owner.LEGACY,updated,updated,true,true);
        assert authority.current().equals(new Route(3,Owner.LEGACY));
        assert !authority.accepts(Owner.LEGACY,1);
        System.out.println("parity, cutover, stale writer and rollback gates passed");
    }
}
