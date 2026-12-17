# I07 — Multi-region and advanced architecture

## 1. Metadata and learning objectives

Volume I · System design · P2 · Java 25 LTS.

Review G05 consistency and fencing, G12 recovery and capacity, H03 Availability Zones and I04 stock authority. Compare active-active and active-passive deployments, design safe failover and failback, formulate locality and conflict policies and quantify resilience and cost. The lab uses synthetic rights and no external infrastructure.

## 2. Executive overview

A retailer serves customers in two regions and must never sell one ticket twice. Local read latency matters, and a region outage should not take down the site. A team proposes active-active replicas with last-write-wins. Agreeing after a partition on which sale to keep does not make both checkout responses valid.

Define which operations remain local under isolation and which require coordination. Use a single fenced writer for strict shared state or allocate disjoint rights so each region can decide certain work locally. Place data deliberately, including backups and telemetry. Failover involves ownership, state and routing, and success must be demonstrated for each.

## 3. Fundamentals

| Topology | Implication | Typical failure behavior |
|---|---|---|
| Active-passive | One traffic and write authority, standby prepared at a chosen readiness level | Promote eligible replica, fence old writer and reroute |
| Active-active reads, single writer | Local read replicas with common write authority | Limited or deferred writes when owner is unreachable |
| Active-active with home partitions | Regions each own certain assets or tenants | Healthy local keys continue while isolated ones wait for recovery |
| Multi-writer with merge | Concurrent updates reconcile under domain-specific semantics | Conflicts or coordination for non-commutative effects |
| Escrow allocation | Split bounded rights across regions | Local acceptance until capacity is exhausted, with coordinated transfers |

Synchronous remote acknowledgement can reduce data loss within the stated fault model while adding round-trip latency and partition unavailability. Asynchronous copying can serve fast local reads and reduce write latency but risks stale data or acknowledged changes lost on promotion. RPO measures allowable data loss. RTO measures expected time to restore a defined service level. A read-only experience may be available earlier than safe writes. Specify both.

Data locality includes primary data, replicas, backups, exports, support tools, cache and telemetry. Document placement constraints by data class and tenant before deployment. Review with responsible privacy and compliance owners when requirements apply. For global routing use opaque identifiers and bounded metadata rather than copying protected payloads everywhere. An identity or cryptographic key control plane can remain a shared dependency even if data planes are regional.

## 4. Internal mechanics

### Ticket sales and locality

| Operation | Contract |
|---|---|
| GET /events/{id}/inventory | Local indicative availability with view revision and freshness |
| POST /events/{id}/orders | Authenticated idempotent attempt, consumes home-region ticket right or rejects if unavailable |
| GET /orders/{id} | Authorized status read with optional minimum accepted revision |
| Internal transfer | Identified donor debit followed by recipient credit, durable and idempotent |
| Authority promotion | Verifies committed state, obtains a new epoch and fences former writer |

Assume ten fungible admission rights for one event, rather than ten independently sellable assigned seats. For assigned seating allocate individual seat IDs. Each customer order consumes local rights atomically with its sale record. A regional database stores remaining quota, sold operations, transfers and outbox/inbox state. A global view aggregates them asynchronously. Ten is an event invariant, not a consistency claim for every status read. During a partition one region can sell all rights assigned there and refuse additional orders even if another region has rights free.

```text
DNS or global LB -> regional API -> local eligibility and routing
                                  |-> local reads (scoped projection)
                                  |-> sales -> local rights & ledger
             east donor debit -> durable transfer record -> west credit
                                  |
                     authority quorum and epoch fence
                     for resource ownership changes
```

Donor debit atomically reserves transfer units and records an immutable transfer ID and payload. Only a verified accepted debit can authorize recipient credit. The recipient applies it once. Rights in flight remain unavailable locally. If the sender loses a response, query or retry the same transfer. Do not restore the donor rights after timeout while the recipient may still credit them. Cancellation needs a protocol that proves the credit can no longer occur. Both regions retain transfer records through replay and recovery.

### Failover and failback

Detect failure through independent checks, not one unreachable process. Determine which operations and regions are affected. Obtain a decision from the selected quorum or authority, check candidate applied/committed state and non-reused epoch, install fencing at every protected mutation boundary and then route measured traffic. A quorum witness helps elect a sole authority only with durable voting and the protocol's required membership. It does not create missing application data. If no eligible writer exists under the chosen durability contract, hold affected writes.

DNS and load balancer steering converge asynchronously. Resolver caching, existing connections, egress and control-plane restrictions affect real cutover. Traffic steering has no ability to revoke an old process's writes on its own. Rejoin a former primary as an untrusted historical copy until compared and resynchronized. Never merge divergent payment or stock operations by last timestamp. Reconcile accepted IDs, replay only compatible operations and move authority back through a fresh epoch and validated cutover.

### Conflicts and user experience

Classify data by invariants. Monotonic merge counters or sets can reconcile certain commutative updates under a carefully chosen model. Concurrent renames can require version vectors and human resolution. Ordering by clock timestamp can drop a valid update when clocks differ. Last-write-wins may be suitable for a reversible preference where product semantics accept a winner. It is unsuitable for acknowledging two purchases of the same scarce unit.

A client traveling between regions can bring its session read token. Serve a local replica only if it can establish appropriate lineage and revision. Redirect or wait within the deadline when permissible. Tenant residence policy can forbid that route. Keep statuses honest about local view delay and route inability. Use geographic routing, safe region-local failover within policy and explicitly authorized control-plane emergency procedures.

### Cost and resilience

Estimate regional spare capacity, replication bytes, added cross-region round trips, extra database and support infrastructure, and operational simulation time. At 4,000 changes/s and 800 bytes/change, one remote stream moves about 3.2 MB/s raw or 276.5 GB/day decimal before metadata, retransmission and compression. RPO targets may need synchronous protection for a subset, such as accepted payments, while caches rebuild asynchronously. Test recovery including tenant restrictions, secret and identity availability, controller failures and double faults.

## 5. Implementation

### Minimal rights and ownership example

```text
initial rights: East 6, West 4, sold 0
debit transfer of 2 in East -> East 4, West 4, in transit 2
credit once in West          -> East 4, West 6, in transit 0
West sells 5                 -> East 4, West 1, sold 5
```

The model stores both regions in one program to make the conservation invariant inspectable. In production donor and recipient operations are separate durable transactions with validated immutable transfer evidence. Local sales need durable request identity and a shared local stock owner. The writer fence models an authorized promotion with an already verified committed prefix. The boolean authorization and supplied positions are assumptions, not a consensus implementation. Persist authority and validate it atomically with protected writes.

### Runnable Java 25 example

Run the [complete program](../../examples/I07-multi-region-and-advanced-architecture/RegionalRights.java) from the repository root with JDK 25.

```shell
javac -encoding UTF-8 --release 25 -Xlint:all -Werror -d examples/I07-multi-region-and-advanced-architecture/target examples/I07-multi-region-and-advanced-architecture/RegionalRights.java
java -ea -cp examples/I07-multi-region-and-advanced-architecture/target RegionalRights
```

Expect `escrow conservation and failover fence checks passed`. The fixture checks isolation before transfer credit, idempotent debit and credit, rejection of changed transfer input, conservation, insufficient applied state and stale epoch after promotion.

```java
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
```

## 6. Alternatives and trade-offs

| Decision | Advantage | Cost |
|---|---|---|
| Backup and restore | Lower running footprint | Restore time and time since usable backup |
| Pilot light or warm standby | Quicker restoration with known topology | Standby costs, readiness checks and version skew |
| Regional active-passive | Clear writer authority | Promotion and routing delay, standby capacity and data gap |
| Active-active by home shard | Local writes for each assigned ownership scope | Rebalancing ownership and isolated-shard behavior |
| Multi-writer merge | Works for explicitly mergeable data | Conflict semantics, audits and correctness constraints |
| Synchronous cross-region replication | Stronger durability under stated failures | Added latency and restricted writes during partitions |
| Escrow rights | Bounded local stock decisions | Stranded capacity and transfer recovery |

Match topology to required operations. One system can use active-active search, single-writer order ledgers and region-local notification jobs. Avoid treating a single letter or topology label as a complete architecture decision.

## 7. Production considerations

Protect availability from correlated failures. Run infrastructure changes region by region and verify control plane, certificates, registries, identity providers and shared policy dependencies. Keep a tested break-glass decision mechanism under approved governance. Document DNS TTL and client convergence, prewarm target capacity and measure actual zone and region drills.

Measure replication receipt, durability and apply positions, age and lineage. Monitor accepted operations missing after failover and record reconciliation outcomes. Track cross-region egress, spare capacity, rate limits and different zone costs. Retain recovery metrics and audit records without exporting regulated data to unapproved destinations. Validate encryption and access to regional key services during a failure.

For failback compare source and rejoined state including queued effects. Keep old ownership fenced until resynchronization, then promote under a new epoch with measured traffic. Reset or revalidate caches after authority changes. Re-establish the planned recovery topology and do not declare steady state until backup, replication, alerts and quotas are healthy.

## 8. Interview questions and answers

1. **Does active-active mean every record has concurrent writers?** No. Regions may serve traffic simultaneously while individual shards have a single write authority.
2. **How does DNS failover differ from write failover?** DNS changes where clients go. Safe writes require an eligible state and authority decision enforced at the resource.
3. **Can an asynchronous standby have zero RPO?** It may be current for a given event but cannot guarantee no acknowledged loss under arbitrary failover without a suitable durability and promotion rule.
4. **Which conflicts can be merged safely?** Those with an explicitly valid merge under the business invariant, such as certain monotonic counters. Exclusive purchases need coordination or disjoint rights.
5. **What happens when a transfer acknowledgement is lost?** Retry by identical transfer identity or query status. Rights stay unavailable at the donor until a verified recovery protocol resolves the result.
6. **Why fence old leaders?** A partitioned process can resume writing after promotion. The protected resource needs a way to reject stale ownership.
7. **How do data locality restrictions affect resilience?** They limit where data, logs and backups can move, which may constrain failover candidates and require local alternatives.
8. **How do you compare active-passive and active-active cost?** Count steady instances, standby headroom, replication, data transfer, testing, on-call and engineering complexity against latency and recovery objectives.
9. **What does a witness store?** Protocol-specific voting or coordination state. It may assist authority decisions while lacking a complete application data copy.
10. **How do you know failback succeeded?** Check epoch, new committed writes, reconciliation, capacity, traffic movement and restored replication and backup posture.

## 9. Production scenarios

### The standby is seconds behind and the primary is unreachable

Determine the last safe committed and applied positions. Check whether another durable copy carries acknowledged writes. If the durability requirement cannot be met, hold writes or invoke an explicitly approved recovery policy with documented loss. Expose degraded reads only when the freshness contract permits. Reconcile accepted operations after recovery.

### Two regions sell on the same transfer

Inspect donor and recipient histories and authority epochs. Stop affected stock sales, preserve operation IDs and reconcile the violated invariant. It may result from restoring donor rights after a timeout while credit was pending. Repair the transfer protocol and production evidence before re-enabling the affected scope.

### A tenant crosses into a region without permitted storage

Route to authorized processing or return a scoped unavailable status according to policy. Do not bypass locality using an unapproved cache or log export. Review how identity, metrics and troubleshooting tools handle tenant-linked data. Test failover within permitted regions before launch.

### Clients continue reaching the old leader after health routing changes

Check TTL, open connections, regional client behavior and edge topology. Confirm the old leader is fenced at the resource so those requests cannot mutate state. Reconnect clients under bounded backoff and check read-floor tokens against the new authority. Verify no accepted operations were lost or repeated.

## 10. Solved problems

### 1. Prove bounded inventory under transfer and isolation

Input East six rights, West four. West asking for five fails during isolation. Debit two from East and persist an immutable transfer. Compute free 4 + 4, transit 2, sold 0 = 10. Recipient credit once yields 4 + 6, transit 0. West sells five, East sells four, and one remains. A duplicate debit or credit leaves counts unchanged. A modified transfer fails against recorded evidence.

Each mutation preserves free + sold + transit for its valid transition. Expected hash lookups in the fixture are constant time. The audit total scans O(r+t) regions and transfers. In production preserve atomicity around local sales and transfer records, and test lost responses, donor restart, receiver restart and ambiguous cancellation.

### 2. Decide whether a candidate may promote

Original epoch is 1 in East. Required committed position is 8. West has applied 7. Even with authorization, the candidate cannot meet the required prefix. If applied 8 but no valid quorum or authority evidence exists, hold. With verified authorization and matching prefix, promote West at epoch 2 and the protected resource rejects epoch 1. A still older client asking to promote North cannot override the decision.

The Java model tests this predicate using supplied positions and authorization. In a real system require timeline ancestry and durable commit rules, not matching integers alone. Verify failure after authority change but before all routes move. The existing epoch must remain effective independently of DNS convergence.

### 3. Estimate recovery and transfer budgets

Input asynchronous stream 3.2 MB/s and network interruption of 15 minutes. At constant rate the unread backlog is 2.88 GB before overhead. If recovery link capacity is 5 MB/s while ongoing writes consume 3.2 MB/s, net drain is 1.8 MB/s, taking about 1,600 seconds. If the primary is lost during the interruption, the standby may lack up to that window of state unless another copy is available. RPO concerns that gap rather than catch-up time.

For a 20-minute RTO, include detection, authorization, candidate validation, routing and business verification. A full-backlog catch-up of almost 27 minutes before recovering writes would exceed the target. Consider preapproved read-only recovery while restoring or a more durable protected write path. Calculate constant arithmetic per traffic segment and validate assumed throughput with representative replication and recovery tests.

## 11. Quick revision

- Choose topology per operation and invariant.
- Separate routing, state readiness and write authority.
- Protect local writes with disjoint rights or a properly coordinated owner.
- Preserve transfer and recovery identities. Treat timeouts as uncertain.
- Plan locality for data, backups, keys, logs and support.
- Rehearse failover and failback against documented RTO and RPO.

## 12. References

- [Gilbert and Lynch on CAP](https://dspace.mit.edu/entities/publication/dfcb6512-af44-4fc9-8e8b-1a8f28f1b53a)
- [Abadi on consistency and latency trade-offs](https://www.cs.umd.edu/%7Eabadi/papers/abadi-pacelc.pdf)
- [PostgreSQL 17 standby operation](https://www.postgresql.org/docs/17/warm-standby.html)
- [AWS disaster recovery approaches](https://docs.aws.amazon.com/whitepapers/latest/disaster-recovery-workloads-on-aws/disaster-recovery-options-in-the-cloud.html)
- [Route 53 health checks and DNS failover](https://docs.aws.amazon.com/Route53/latest/DeveloperGuide/dns-failover.html)
- [Balegas et al. on numeric invariants in eventually consistent databases](https://arxiv.org/abs/1503.09052)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · I06 — Modernization and technical leadership](I06-modernization-and-technical-leadership.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**I07 generated.** This is the final chapter in the authoritative plan.

**Verification.** Strict Java 25 build and assertion-enabled execution passed escrow conservation, duplicate and conflicting transfer checks, eligibility and stale authority rejection. Replication, regional routing, consensus and applied-state evidence are designs. No multi-region or cloud resources were used.
