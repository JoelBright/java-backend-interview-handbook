import java.util.HashMap;
import java.util.Map;

public final class RegionalRights {
    record Transfer(String id, String from, String to, int units) {}
    record Authority(String region, long epoch) {}

    static final class Rights {
        private final Map<String,Integer> free;
        private final Map<String,Transfer> sent = new HashMap<>();
        private final Map<String,Transfer> received = new HashMap<>();
        private int sold;

        Rights(Map<String,Integer> allocations) {
            free = new HashMap<>(allocations);
            if (free.values().stream().anyMatch(n -> n < 0)
                    || free.values().stream().mapToLong(Integer::longValue).sum() > Integer.MAX_VALUE)
                throw new IllegalArgumentException("unsupported stock total");
        }

        boolean sell(String region, int units) {
            if (units < 1 || !free.containsKey(region)) throw new IllegalArgumentException();
            if (free.get(region) < units) return false;
            free.put(region, free.get(region) - units);
            sold = Math.addExact(sold, units);
            return true;
        }

        boolean debit(Transfer t) {
            if (t.units() < 1 || t.from().equals(t.to())
                    || !free.containsKey(t.from()) || !free.containsKey(t.to()))
                throw new IllegalArgumentException("invalid transfer");
            if (sent.containsKey(t.id())) return existing(sent, t);
            if (free.get(t.from()) < t.units()) return false;
            free.put(t.from(), free.get(t.from()) - t.units());
            sent.put(t.id(), t);
            return true;
        }

        boolean credit(Transfer t) {
            if (!t.equals(sent.get(t.id()))) throw new IllegalArgumentException("no matching debit");
            if (received.containsKey(t.id())) return existing(received,t);
            free.put(t.to(), Math.addExact(free.get(t.to()), t.units()));
            received.put(t.id(), t);
            return true;
        }

        private static boolean existing(Map<String,Transfer> map, Transfer attempted) {
            if (!map.get(attempted.id()).equals(attempted))
                throw new IllegalArgumentException("conflicting transfer identity");
            return false;
        }

        int total() {
            int transit = sent.values().stream().filter(t -> !received.containsKey(t.id()))
                .mapToInt(Transfer::units).sum();
            return free.values().stream().mapToInt(Integer::intValue).sum() + sold + transit;
        }
    }

    static final class WriterFence {
        private Authority holder = new Authority("east",1);

        boolean promote(Authority expected, String successor, long required, long applied,
                        boolean quorumAuthorized) {
            if (!holder.equals(expected) || successor.equals(holder.region()) || !quorumAuthorized
                    || applied < required) return false;
            holder = new Authority(successor,Math.incrementExact(holder.epoch()));
            return true;
        }

        boolean accepts(Authority attempt) { return holder.equals(attempt); }
    }

    public static void main(String[] args) {
        if (!RegionalRights.class.desiredAssertionStatus()) throw new IllegalStateException("use -ea");
        var stock = new Rights(Map.of("east",6,"west",4));
        assert !stock.sell("west",5);
        var move = new Transfer("transfer-1","east","west",2);
        assert stock.debit(move);
        assert stock.total() == 10;
        assert !stock.debit(move);
        assert !stock.sell("west",5);
        assert stock.credit(move);
        assert !stock.credit(move);
        assert stock.sell("west",5);
        assert stock.sell("east",4);
        assert !stock.sell("east",1);
        try {
            stock.credit(new Transfer("transfer-1","east","west",3));
            throw new AssertionError("unmatched debit credited");
        } catch (IllegalArgumentException expected) {
            assert stock.free.get("west") == 1;
        }
        assert stock.total() == 10;

        var fence = new WriterFence();
        var original = new Authority("east",1);
        assert !fence.promote(original,"west",8,7,true);
        assert !fence.promote(original,"west",8,8,false);
        assert fence.promote(original,"west",8,8,true);
        assert !fence.accepts(original);
        assert fence.accepts(new Authority("west",2));
        assert !fence.promote(original,"north",8,8,true);
        System.out.println("escrow conservation and failover fence checks passed");
    }
}
