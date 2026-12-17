import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

public final class NotificationQueue {
    enum Channel { EMAIL, SMS, PUSH }
    enum State { QUEUED, RETRY, SUBMITTED, DEAD }
    enum Result { ACCEPTED, TEMPORARY, PERMANENT }
    record Request(String tenant, String key, Channel channel, String recipientRef) {
        Request {
            if (tenant.isBlank() || key.isBlank() || channel == null || recipientRef.isBlank())
                throw new IllegalArgumentException("invalid request");
        }
    }
    record Key(String tenant, String id) {}
    record Job(Request request, State state, int attempts, long due) {}

    static final class Dispatcher {
        private final Map<Key,Job> jobs = new LinkedHashMap<>();
        private final Map<String,Integer> spent = new HashMap<>();
        private long tick = -1;

        void ingest(Request request) {
            var key = new Key(request.tenant(), request.key());
            Job existing = jobs.get(key);
            if (existing != null && !existing.request().equals(request))
                throw new IllegalArgumentException("conflicting identity");
            jobs.putIfAbsent(key, new Job(request, State.QUEUED, 0, 0));
        }

        void dispatch(long time, java.util.function.Function<Request,Result> adapter) {
            if (time < 0 || time < tick) throw new IllegalArgumentException("invalid tick");
            if (time != tick) {
                spent.clear();
                tick = time;
            }
            for (var entry : jobs.entrySet()) {
                var job = entry.getValue();
                var request = job.request();
                if (job.due() > time || job.state() == State.DEAD || job.state() == State.SUBMITTED)
                    continue;
                if (spent.getOrDefault(request.tenant(), 0) == 1) continue;
                long nextTick = Math.incrementExact(time);
                spent.put(request.tenant(), 1);
                int attempts = job.attempts() + 1;
                State next = switch (adapter.apply(request)) {
                    case ACCEPTED -> State.SUBMITTED;
                    case TEMPORARY -> attempts < 2 ? State.RETRY : State.DEAD;
                    case PERMANENT -> State.DEAD;
                };
                entry.setValue(new Job(request, next, attempts, nextTick));
            }
        }

        Job status(String tenant, String key) { return jobs.get(new Key(tenant,key)); }
    }

    public static void main(String[] args) {
        if (!NotificationQueue.class.desiredAssertionStatus()) throw new IllegalStateException("use -ea");
        var d = new Dispatcher();
        var east = new Request("east","receipt",Channel.EMAIL,"account-1");
        var west = new Request("west","receipt",Channel.PUSH,"account-2");
        var eastNext = new Request("east","shipment",Channel.SMS,"account-1");
        d.ingest(east);
        d.ingest(east);
        d.ingest(eastNext);
        d.ingest(west);
        d.dispatch(0, r -> r.equals(east) ? Result.TEMPORARY : Result.ACCEPTED);
        assert d.status("east","receipt").state() == State.RETRY;
        assert d.status("east","shipment").state() == State.QUEUED;
        assert d.status("west","receipt").state() == State.SUBMITTED;
        d.dispatch(0, r -> { throw new AssertionError("ran without budget"); });
        d.dispatch(1, r -> Result.TEMPORARY);
        assert d.status("east","receipt").state() == State.DEAD;
        d.dispatch(2, r -> Result.PERMANENT);
        assert d.status("east","shipment").state() == State.DEAD;
        assert d.status("east","shipment").attempts() == 1;
        assert d.status("wrong","receipt") == null;
        try {
            d.ingest(new Request("east","receipt",Channel.EMAIL,"different"));
            throw new AssertionError("conflict accepted");
        } catch (IllegalArgumentException expected) {
            assert d.status("east","receipt").attempts() == 2;
        }
        System.out.println("tenant quotas, dedupe and terminal delivery states passed");
    }
}
