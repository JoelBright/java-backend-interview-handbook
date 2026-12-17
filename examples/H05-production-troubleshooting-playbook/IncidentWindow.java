import java.util.EnumSet;

public final class IncidentWindow {
    enum Signal { POOL_CONTENTION, RETRY_PRESSURE, BACKLOG_GROWTH, MEMORY_HEADROOM_LOW,
                  RELEASE_COHORT_REGRESSION }

    // All rates and counts refer to the same sampling interval.
    record Window(int requests, int attempts, int poolCapacity, int poolLeased, int poolWaiters,
                  int brokerProduced, int brokerCompleted, long currentMemory, long memoryLimit,
                  int stableRequests, int stableBad, int newRequests, int newBad) {
        Window {
            for (long n : new long[]{requests, attempts, poolCapacity, poolLeased, poolWaiters,
                    brokerProduced, brokerCompleted, currentMemory, memoryLimit, stableRequests,
                    stableBad, newRequests, newBad})
                if (n < 0) throw new IllegalArgumentException("negative observation");
            if (poolLeased > poolCapacity || stableBad > stableRequests || newBad > newRequests)
                throw new IllegalArgumentException("inconsistent observation");
        }
    }

    static EnumSet<Signal> signals(Window w) {
        EnumSet<Signal> result = EnumSet.noneOf(Signal.class);
        if (w.poolCapacity() > 0 && w.poolLeased() == w.poolCapacity() && w.poolWaiters() > 0)
            result.add(Signal.POOL_CONTENTION);
        if (w.requests() >= 100 && 2L * w.attempts() > 3L * w.requests())
            result.add(Signal.RETRY_PRESSURE);
        if (w.brokerProduced() > w.brokerCompleted())
            result.add(Signal.BACKLOG_GROWTH);
        if (w.memoryLimit() > 0 && w.currentMemory() >= w.memoryLimit() - w.memoryLimit() / 10)
            result.add(Signal.MEMORY_HEADROOM_LOW);
        if (w.stableRequests() >= 100 && w.newRequests() >= 100
                && (long) w.newBad() * w.stableRequests()
                   > 2L * w.stableBad() * w.newRequests())
            result.add(Signal.RELEASE_COHORT_REGRESSION);
        return result;
    }

    public static void main(String[] args) {
        if (!IncidentWindow.class.desiredAssertionStatus()) throw new IllegalStateException("use -ea");
        var incident = new Window(500, 1100, 24, 24, 17, 700, 400, 900, 1000,
            400, 4, 100, 15);
        assert signals(incident).equals(EnumSet.allOf(Signal.class));
        var recovery = new Window(500, 510, 24, 18, 0, 700, 900, 680, 1000, 400, 4, 100, 1);
        assert signals(recovery).isEmpty();
        var missing = new Window(0, 0, 0, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0);
        assert signals(missing).isEmpty();
        var smallCohort = new Window(100, 150, 24, 23, 1, 20, 20, 899, 1000,
            100, 0, 9, 9);
        assert signals(smallCohort).isEmpty();
        try {
            new Window(0, 0, 1, 2, 0, 0, 0, 0, 0, 0, 0, 0, 0);
            throw new AssertionError("inconsistent pool accepted");
        } catch (IllegalArgumentException expected) {
            System.out.println("multi-signal, recovery and sparse evidence checks passed");
        }
    }
}
