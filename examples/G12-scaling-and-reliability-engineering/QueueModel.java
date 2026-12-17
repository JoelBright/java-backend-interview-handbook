import java.util.ArrayDeque;

public final class QueueModel {
    record Job(String id, long deadline) {}
    record Tick(int done, int expired, int waiting) {}

    static final class Partition {
        private final int limit;
        private final ArrayDeque<Job> waiting = new ArrayDeque<>();
        private long now;

        Partition(int limit) {
            if (limit < 1) throw new IllegalArgumentException("positive queue limit required");
            this.limit = limit;
        }

        boolean offer(String id, long deadline) {
            if (deadline <= now || waiting.size() == limit) return false;
            waiting.addLast(new Job(id, deadline));
            return true;
        }

        Tick drain(long time, int capacity) {
            if (time < now || capacity < 0) throw new IllegalArgumentException();
            now = time;
            int expired = 0;
            int done = 0;
            int jobs = waiting.size();
            for (int i = 0; i < jobs; i++) {
                Job job = waiting.removeFirst();
                if (job.deadline() <= now) expired++;
                else if (done < capacity) done++;
                else waiting.addLast(job);
            }
            return new Tick(done, expired, waiting.size());
        }
    }

    static long backlog(long queued, long arrivals, long capacity) {
        if (queued < 0 || arrivals < 0 || capacity < 0)
            throw new IllegalArgumentException("negative volume");
        long offered = Math.addExact(queued, arrivals);
        return offered > capacity ? offered - capacity : 0;
    }

    public static void main(String[] args) {
        if (!QueueModel.class.desiredAssertionStatus())
            throw new IllegalStateException("enable assertions with -ea");
        Partition hot = new Partition(3);
        Partition other = new Partition(3);
        assert hot.offer("A", 2);
        assert hot.offer("B", 10);
        assert hot.offer("C", 1);
        assert !hot.offer("D", 5);
        assert other.offer("E", 10);
        assert hot.drain(1, 0).equals(new Tick(0, 1, 2));
        assert other.drain(1, 1).equals(new Tick(1, 0, 0));
        assert hot.offer("D", 5);
        assert hot.drain(2, 1).equals(new Tick(1, 1, 1));
        assert !hot.offer("stale", 2);
        assert hot.drain(3, 1).equals(new Tick(1, 0, 0));
        assert backlog(500, 700, 600) == 600;
        assert backlog(600, 700, 1000) == 300;
        assert backlog(300, 700, 1100) == 0;
        try {
            hot.drain(2, 1);
            throw new AssertionError("accepted elapsed time regression");
        } catch (IllegalArgumentException expected) {
            assert hot.drain(3, 0).waiting() == 0;
        }
        System.out.println("bounded admission, expiry, isolation and backlog passed");
    }
}
