public final class ReleaseGate {
    enum Decision { HOLD, ROLLBACK, PROMOTE }

    record Window(long requests, long bad) {
        Window {
            if (requests < 0 || requests > 1_000_000_000 || bad < 0 || bad > requests)
                throw new IllegalArgumentException("invalid counts");
        }

        boolean aboveBudget(int basisPoints) {
            return 10_000L * bad > basisPoints * requests;
        }
    }

    static Decision evaluate(Window baseline, Window canary, boolean invariantViolation,
                             boolean evidenceFresh, boolean databaseRollbackCompatible) {
        if (invariantViolation) return Decision.ROLLBACK;
        if (!evidenceFresh || !databaseRollbackCompatible
                || baseline.requests() < 1000 || canary.requests() < 1000)
            return Decision.HOLD;
        if (baseline.aboveBudget(10)) return Decision.HOLD;
        if (canary.aboveBudget(10)) return Decision.ROLLBACK;
        // After both absolute-budget tests, each bad count is at most 10^6.
        long delta = canary.bad() * baseline.requests() - baseline.bad() * canary.requests();
        boolean excess = 2_000L * delta > canary.requests() * baseline.requests();
        return excess ? Decision.ROLLBACK : Decision.PROMOTE;
    }

    public static void main(String[] args) {
        if (!ReleaseGate.class.desiredAssertionStatus()) throw new IllegalStateException("use -ea");
        Window baseline = new Window(20_000, 10);
        assert evaluate(baseline, new Window(0, 0), false, true, true) == Decision.HOLD;
        assert evaluate(baseline, new Window(20_000, 10), false, false, true) == Decision.HOLD;
        assert evaluate(baseline, new Window(20_000, 10), false, true, false) == Decision.HOLD;
        assert evaluate(baseline, new Window(20_000, 1), true, false, false) == Decision.ROLLBACK;
        assert evaluate(new Window(20_000, 25), new Window(20_000, 25), false, true, true)
            == Decision.HOLD;
        assert evaluate(baseline, new Window(20_000, 21), false, true, true) == Decision.ROLLBACK;
        assert evaluate(baseline, new Window(20_000, 20), false, true, true) == Decision.PROMOTE;
        assert evaluate(new Window(20_000, 4), new Window(20_000, 18), false, true, true)
            == Decision.ROLLBACK;
        assert evaluate(new Window(1_000_000_000, 900_000), new Window(1_000_000_000, 0),
            false, true, true) == Decision.PROMOTE;
        Window clean = new Window(1_000_000_000, 0);
        Window edge = new Window(1_000_000_000, 1_000_000);
        assert evaluate(clean, edge, false, true, true) == Decision.ROLLBACK;
        assert evaluate(edge, clean, false, true, true) == Decision.PROMOTE;
        assert evaluate(clean, new Window(1_000_000_000, 500_000), false, true, true)
            == Decision.PROMOTE;
        try {
            new Window(4, 5);
            throw new AssertionError("invalid numerator accepted");
        } catch (IllegalArgumentException expected) {
            System.out.println("canary, minimum sample and release safety checks passed");
        }
    }
}
