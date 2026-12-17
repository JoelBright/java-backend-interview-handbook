# H03 — AWS microservice architecture

## 1. Metadata and learning objectives

Volume H · Cloud and operations · P1 · Java 25 LTS.

Review G03 discovery, G06 outbox, G08 delivery and G12 recovery objectives. Map a Java service to VPC, IAM, load balancing, compute, database, object storage, messaging and monitoring choices. Explain Availability Zone failure, least privilege and major cost drivers. The runnable exercise requires only a JDK.

## 2. Executive overview

A company needs an order intake API and background fulfillment. Users need an acceptance receipt during a short delivery spike, while workers can catch up over several minutes. The current database is relational. This suggests applying managed building blocks around a few explicit invariants instead of migrating every component at once.

Select a compute service based on workload and ownership. Keep traffic entry, credential scope, durable acceptance and downstream processing separate. Treat a single region as a failure domain even when spread across Availability Zones.

## 3. Fundamentals

| Service | Role | Main decision |
|---|---|---|
| VPC | Network isolation, addressing, subnets and routes | Public edge placement, private workloads, egress and endpoints |
| EC2 | Virtual machines | Control of OS and runtime at the cost of patching and fleet operations |
| ECS | Container scheduling | Use EC2 capacity or Fargate and avoid a Kubernetes control surface if unnecessary |
| EKS | Managed Kubernetes control plane | Kubernetes compatibility with cluster, networking and workload lifecycle responsibilities |
| Lambda | Managed event-driven execution | Fit handler duration, burst limits, cold starts, concurrency and database connectivity |
| ALB | Layer 7 routing and health-checked targets | TLS, target placement and draining behavior |
| RDS | Managed relational database | Choose engine, instance topology, replication, backups and failover policy |
| S3 | Object storage | Bucket policy, identity, encryption, versioning and lifecycle |
| SNS and SQS | Publish/subscribe fanout and queued work | Deliver to independent subscribers with explicit retries and permissions |
| CloudWatch | Metrics, logs, dashboards and alarms | Business outcomes, queue age, dependencies and retention |

A Region groups Availability Zones. Share no single mandatory application instance or subnet dependency across the zones you intend to survive. A VPC spans a region, while its subnets belong to individual zones. Security groups are stateful virtual firewall controls associated with resources. Route tables determine reachability. A private subnet design does not replace application authentication or least privilege.

Use temporary identity credentials. Give the application workload a purpose-specific role. In ECS distinguish the task role used by application code from the task execution role used by the ECS agent for tasks such as pulling images and delivering logs. On EKS use an AWS-supported workload identity mechanism and avoid giving app code broad node credentials. In Lambda the function execution role determines service access. Scope actions and resources, and consider resource policies and KMS grants alongside the identity policy.

## 4. Internal mechanics

### Order architecture and data flow

```text
clients -> ALB + HTTPS -> ECS tasks across AZs
                              |
                        short RDS transaction
                       orders + outbox intent
                              |
                        outbox relay -> SNS
                                       |----------> SQS fulfillment -> workers
                                       +----------> SQS audit       -> archive
                                                                     in S3
       CloudWatch gathers metrics and selected logs at each boundary
```

Assume idempotent acceptance, orders remaining queryable after restart, eventual fulfillment and independent audit consumption. The API accepts `POST /orders` with a tenant-scoped key and a request digest. It writes the order and outbox in one transaction, then returns 202 with the order ID. `GET /orders/{id}` resolves durable status using caller authorization. Store order state, revision, acceptance time and references in RDS. Outbox rows carry stable event IDs and a tenant/order aggregation key. Customer payloads stored in S3 are accessed by tenant-aware operations and are not public.

ALB ingress can use public subnets and forward to approved private target ports in multiple zones. Database subnets can be isolated from direct public routes and accept traffic only from authorized workload groups. Analyze whether tasks need internet egress, egress to managed services via endpoints, or both. NAT gateways and interface endpoints bring distinct availability and cost choices. Evaluate traffic scope and policy rather than routing all private traffic indiscriminately.

RDS Multi-AZ placement and behavior depend on the selected topology. A Multi-AZ DB instance uses a standby for failover rather than serving normal read traffic from that standby. A Multi-AZ DB cluster has a writer and readable instances across zones. Treat replica reads according to freshness needs. During failover expect dropped connections and DNS or endpoint transition. Retry bounded and idempotent operations, re-establish pools and verify uncertain writes by operation identity. Multi-AZ alone does not provide regional disaster recovery or protect against a mistakenly committed delete.

### Delivery and scaling

The outbox relay publishes SNS messages after local commit and records progress after successful publication. A crash between those boundaries can create another delivery. Each SQS queue has its own consumer and visibility timers. Standard queues can deliver more than once and may deliver out of order. Deleting after durable effects leaves a repeatable crash window. Preserve event and business identity and use local transactional dedupe. If order matters, verify FIFO and message-group semantics and ensure the business effect remains safe on retries.

For Lambda with SQS, an event-source mapping polls and invokes with batches. Configure visibility and function timeout according to the documented recommendations and processing envelope. Partial batch failure responses can limit retries to failed items when correctly enabled. Preserve ordering rules for FIFO groups. Use concurrency limits to protect RDS. ECS workers can poll continuously with longer-lived pools and explicit backpressure. An external effect such as a courier booking still requires a provider-specific idempotency and reconciliation contract.

For availability, allocate enough healthy compute after a planned zone failure and check quotas and ingress routes. Scale using queue age, service load and dependency limits. Verify no single egress point, database migration job or credential dependency defeats the intended fault isolation.

### Access and observability

Grant the API the minimum database and object access it needs. Delegate publication to the relay. Allow the subscribed queue to receive from its authorized SNS topic using a constrained resource policy. Give each queue worker only the actions and queue access appropriate to its purpose. Grant archive access by prefix and control encryption keys and network paths. Do not put credentials in images, source, logs or event payloads.

Measure ALB target response and health, request good rate, RDS connections and transaction latency, oldest outbox row, SQS age and backlog, worker duration and replay counts. DLQ messages require an owner and a redrive plan. CloudWatch data volume and cardinality can dominate observability cost. Retain operational evidence with policy-driven durations and redact sensitive fields.

## 5. Implementation

### Minimal path and credentials

```text
commit order and outbox -> publish event -> queue delivers
consumer commits inbox with its local effect -> deletes delivery receipt
lost receipt -> retry recognizes the same event
```

An illustrative execution policy gives the fulfillment worker receive, visibility management and delete on its own queue, plus access to its limited persistence role. The audit worker has no authority to operate on the fulfillment queue or mutate orders. Configure temporary roles and queue policies in IAM when deploying, with explicit environment and account boundaries.

### Local design exercise

The runnable program models two independent subscriptions with separate inboxes and ledgers. Logical acceptance and local commit are represented by sequential in-memory methods. The delivery count documents redelivery in the test schedule. A repaired publisher may produce a new event identity for the same order, which still cannot create a second entry. The model also computes equal per-zone replicas required to meet demand after one zone is lost.

### Runnable Java 25 example

Run the [complete program](../../examples/H03-aws-microservice-architecture/OrderDeliveryModel.java) from the repository root with JDK 25.

```shell
javac -encoding UTF-8 --release 25 -Xlint:all -Werror -d examples/H03-aws-microservice-architecture/target examples/H03-aws-microservice-architecture/OrderDeliveryModel.java
java -ea -cp examples/H03-aws-microservice-architecture/target OrderDeliveryModel
```

Expect `fanout, idempotent delivery and AZ capacity checks passed`. Tests cover lost acknowledgement, semantic replay, conflicting payload, both subscriptions and capacity boundaries. It does not use an AWS account, CLI, access key, network or actual queue.

```java
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public final class OrderDeliveryModel {
    record Event(String id, String order, long cents) {
        Event {
            if (id.isBlank() || order.isBlank() || cents <= 0) throw new IllegalArgumentException();
        }
    }
    record Delivery(Event event, int count) {}

    static final class Writer {
        private final Set<String> accepted = new HashSet<>();
        private final Map<String,Event> outbox = new HashMap<>();

        void commit(Event event) {
            if (accepted.contains(event.order())) throw new IllegalStateException("duplicate order");
            if (outbox.containsKey(event.id())) throw new IllegalStateException("duplicate event");
            accepted.add(event.order());
            outbox.put(event.id(), event);
        }
    }

    static final class Consumer {
        private final Map<String,Event> seen = new HashMap<>();
        private final Map<String,Long> ledger = new HashMap<>();

        boolean commit(Delivery delivery) {
            var event = delivery.event();
            var prior = seen.get(event.id());
            if (prior != null) {
                if (!prior.equals(event)) throw new IllegalArgumentException("conflicting event");
                return false;
            }
            Long existing = ledger.get(event.order());
            if (existing != null && existing != event.cents())
                throw new IllegalArgumentException("conflicting amount");
            ledger.putIfAbsent(event.order(), event.cents());
            seen.put(event.id(), event);
            return existing == null;
        }
    }

    static int replicas(int zones, long peak, long usablePerReplica) {
        if (zones < 2 || peak <= 0 || usablePerReplica <= 0) throw new IllegalArgumentException();
        long usablePerSlot = Math.multiplyExact((long) zones - 1, usablePerReplica);
        return Math.toIntExact(Math.ceilDiv(peak, usablePerSlot));
    }

    public static void main(String[] args) {
        if (!OrderDeliveryModel.class.desiredAssertionStatus())
            throw new IllegalStateException("use -ea");
        var writer = new Writer();
        var event = new Event("created-41", "order-41", 1200);
        writer.commit(event);
        assert writer.accepted.contains(event.order()) && writer.outbox.get(event.id()).equals(event);
        var audit = new Consumer();
        var fulfillment = new Consumer();
        assert audit.commit(new Delivery(event, 1));
        assert fulfillment.commit(new Delivery(event, 1));
        // The fulfillment worker committed but lost the delete acknowledgement.
        assert !fulfillment.commit(new Delivery(event, 2));
        assert !fulfillment.commit(new Delivery(new Event("repair-41", "order-41", 1200), 1));
        try {
            fulfillment.commit(new Delivery(new Event("created-41", "order-41", 999), 3));
            throw new AssertionError("conflicting event accepted");
        } catch (IllegalArgumentException expected) {
            assert fulfillment.ledger.get("order-41") == 1200;
        }
        assert audit.ledger.size() == 1 && fulfillment.ledger.size() == 1;
        assert replicas(3, 480, 80) == 3;
        assert replicas(3, 481, 80) == 4;
        assert replicas(2, 480, 80) == 6;
        System.out.println("fanout, idempotent delivery and AZ capacity checks passed");
    }
}
```

## 6. Alternatives and trade-offs

| Option | Choose when | Watch for |
|---|---|---|
| EC2 service fleet | OS controls, specialized hosts or unusual agents matter | Patching, autoscaling, rollout and instance lifecycle |
| ECS with Fargate | Long-lived stateless workloads and simpler container operation | Task sizing, network placement, startup and vCPU/memory cost |
| EKS | Existing Kubernetes platform or required ecosystem portability | Cluster upgrades, workload identity, CNI and add-on ownership |
| Lambda and SQS | Bursty events with bounded handler work | Concurrency, duration, repeated batches and connection pressure |
| SNS topic per event domain | Several independently processed subscriptions | Per-subscriber failures, policy and replay expectations |
| Direct SQS queue | One logical worker population | Additional routing needed later for independent subscribers |
| RDS read replica | Read scaling with tolerance for lag | Promotion policy, replication delay and divergent query needs |
| S3 for durable objects | Large immutable payloads, archives or export files | Object-level authorization, request volume and lifecycle |

Compare total cost using measured traffic and agreed recovery objectives. Account for minimum running tasks, database storage and replicas, ALB traffic, NAT processing, cross-AZ or cross-region transfer, log ingestion and retention, object requests, backups and encryption usage. Costs change with region, tier and request model. Use current pricing when making monetary estimates. Avoid adding cross-AZ chatter to a high-volume synchronous path without seeing the effect on resilience and spend.

## 7. Production considerations

Separate environments and accounts as appropriate. Use infrastructure as code with review and run policy or change-set checks before deployment. Restrict role trust and permissions, define encryption and credential rotation and monitor configuration changes. Document managed-service quota limits before a launch. Credentials and customer data do not belong in local examples.

Protect the database from scaling bursts. Budget connections by maximum task count, rollout surge and background workload. A connection proxy can reduce some connection pressure while preserving workload-specific constraints. Test failover with representative transactions and record the last safe acknowledgement boundary. Plan point-in-time recovery, isolated restore verification and reconciliation, along with regional disaster alternatives.

Monitor oldest actionable order and backlog by queue alongside HTTP status. Alarms should identify who owns the remediation and which action is safe. Avoid redriving a large DLQ until the cause is fixed and side effects are deduplicated. Protect logging cost with deliberate retention, sampling and cardinality. Rehearse evidence collection when service credentials or cross-AZ connectivity fail.

## 8. Interview questions and answers

1. **Why put ALB ahead of private tasks?** It presents a controlled HTTP entry and recognizes target health, while tasks need only authorized target reachability.
2. **Why choose ECS over EKS?** ECS fits container scheduling when a Kubernetes-compatible platform is unnecessary. EKS can reuse Kubernetes workflows at the cost of that operational surface.
3. **What distinguishes task and execution roles?** App code uses the task role. ECS startup or integration tasks use the execution role according to its permissions.
4. **How do SNS and SQS work together?** SNS publishes to separate subscribed queues, and each queue gives its own consumer durable asynchronous progress and retry rules.
5. **What if a worker committed but couldn't delete an SQS receipt?** A delivery can return. The same event and business identity should resolve to the prior effect under a durable local transaction.
6. **Does a visibility timeout lock a message forever?** It hides the receipt for a period under queue semantics. It expires, can be extended within constraints and does not substitute for deduplication.
7. **Does Multi-AZ RDS guarantee a readable standby?** It depends on deployment type. A Multi-AZ instance standby serves failover. Multi-AZ DB clusters have readable instances under the documented topology.
8. **How do you avoid making every bucket item accessible from the API?** Scope bucket, object prefixes and operations by role and policy, enforce tenant authorization and use bounded delegated access when needed.
9. **Can Lambda scale protect the database?** It needs explicit controls on worker concurrency and connection lifetimes. Scaling by load alone can increase shared database saturation.
10. **What evidence supports a zone-resilient claim?** Healthy remaining capacity, verified routes and dependencies, bounded failover and a rehearsed business recovery check at representative load.

## 9. Production scenarios

### Queue age grows while the API remains green

Compare SNS delivery, arrivals, worker completion, failures and oldest visible order. Keep offered load within admission policy. Add workers only if the database and provider have spare capacity. Reduce slow downstream retries and recover poisoned records through an owned DLQ process. Confirm both backlog drain and completion latency.

### RDS failover produces many duplicate client requests

Find operations with ambiguous responses and reconcile by stable idempotency key. Refresh stale connection pools and bound new connection concurrency as targets move. Check old sessions and state after promotion. Retrying under new keys can create duplicates even when the database failed over safely.

### An Availability Zone outage leaves routing healthy but workers cannot publish

Trace dependency routing and egress by zone. A shared NAT or endpoint policy may be a hidden failure point. Restore an allowed path and verify backlog and publish checkpoint before scaling workers. Model service dependencies as part of the availability plan.

### Costs rise after a new event stream

Attribute the change by usage type and environment. Check duplicate publications, queue polls, event size, cross-AZ paths and log verbosity. Batch within deadlines, use supported long polling and narrow debug retention. Re-measure useful business throughput and recovery margins after changing cost drivers.

## 10. Solved problems

### 1. Calculate capacity with one failed zone

At peak 480 orders/s, each replica has tested usable throughput of 80/s. Across three equal zones, each surviving zone contributes x replicas. Require 2 × x × 80 ≥ 480, so x = 3 and total is nine. Peak 481 requires x = 4 under that even allocation. With two zones, each must carry the entire peak, giving six each for 480/s. Model account quotas, ALB target policy and database capacity independently.

The Java function uses ceiling division and overflow-checked arithmetic. Check exact division and one order beyond capacity, single-zone rejection and a rollout that removes another replica. Computing an even per-zone count is constant time.

### 2. Preserve both independent consumers after replay

Input is order 41 and event created-41 delivered to audit and fulfillment. Each records one effect. Fulfillment loses its delete acknowledgement and consumes it again. Its inbox suppresses the duplicate while audit remains unaffected. A repair produces repair-41. The business ledger recognizes order 41 with the matching amount. A conflict using the original event ID and a different amount raises an error without changing the accepted total.

In an actual relational design put inbox and effect claim in one SQL transaction. Query a prior payload digest on conflict and quarantine inconsistent data. Deduping separately by transport receipt would fail because redelivery can have a new receipt. Each hash map operation in the fixture is average O(1), with state growing with unique event and order identities. Verify long-retained replay and effect identity expiry before archiving those records.

### 3. Limit failure pressure on the database

Assume a writer permits 100 connections. Reserve 20 for failover and maintenance, and 20 for API tasks. There are at most 15 worker tasks including surge. Allocate four connections per worker, yielding a maximum of 60. A setting of eight would use 120 for workers alone. If 4 connections make workers slower, calculate a new backlog drain expectation or reduce per-event database work before scaling.

Test under maximum deployment size, provider delay and database failover. Do not hold a database lease while waiting on the courier. Use bounded queues and commit intent locally. If a worker max of 15 stops being valid during an incident, an overall admission policy must preserve the same allocation. Capacity arithmetic is constant time. Pressure testing is required to set actual connection costs.

## 11. Quick revision

- Place traffic, workload identity and data boundaries explicitly.
- Choose ECS, EKS, EC2 or Lambda from workload and ownership.
- Retain durable outbox intent and idempotent queue consumers.
- Separate Multi-AZ from regional recovery and verify dependency paths.
- Model quotas, egress, data, observability and worker expansion cost.
- Diagnose from business completion through queue, compute and database.

## 12. References

- [Amazon VPC](https://docs.aws.amazon.com/vpc/latest/userguide/what-is-amazon-vpc.html)
- [IAM security best practices](https://docs.aws.amazon.com/IAM/latest/UserGuide/best-practices.html)
- [ECS task IAM roles](https://docs.aws.amazon.com/AmazonECS/latest/developerguide/task-iam-roles.html)
- [SQS standard queues](https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/standard-queues.html)
- [Lambda with SQS](https://docs.aws.amazon.com/lambda/latest/dg/with-sqs.html)
- [RDS Multi-AZ configurations](https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/Concepts.MultiAZ.html)
- [Application Load Balancer](https://docs.aws.amazon.com/elasticloadbalancing/latest/application/introduction.html)
- [SNS to SQS fanout](https://docs.aws.amazon.com/sns/latest/dg/sns-sqs-as-subscriber.html)
- [Amazon S3](https://docs.aws.amazon.com/AmazonS3/latest/userguide/Welcome.html)
- [Amazon CloudWatch](https://docs.aws.amazon.com/AmazonCloudWatch/latest/monitoring/WhatIsCloudWatch.html)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · H02 — Kubernetes fundamentals and troubleshooting](H02-kubernetes-fundamentals-and-troubleshooting.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**H03 generated.** Next is **H04 — CI/CD and safe releases** (P1). Manual continuation uses `NEXT`.

**Verification.** Strict Java 25 build and assertions passed for fanout, lost acknowledgement, semantic replay, conflicting event and AZ capacity boundaries. Infrastructure routing, service behavior and recovery are reviewed architecture. No AWS service was provisioned.
