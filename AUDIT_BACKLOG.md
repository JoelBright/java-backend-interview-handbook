# Independent technical audit backlog

These entries record non-blocking follow-up work for the independent audit after generation. Current validation evidence remains in each chapter and in [Progress](PROGRESS.md).

| Chapter | Follow-up | Suggested evidence |
|---|---|---|
| [G07](chapters/G-microservices/G07-event-driven-architecture-and-kafka.md) | Add a multi-broker replication and concurrent group reassignment lab | Show ISR changes, acknowledged produce behavior and partition ownership during a bounded failure |
| [G08](chapters/G-microservices/G08-reliable-message-processing.md) | Exercise recovery after an uncertain producer transaction result | Verify committed visibility and input progress after reconnecting under the same logical producer identity |
| [G09](chapters/G-microservices/G09-distributed-security.md) | Verify key overlap and sender constraints over real loopback TLS | Reject tokens with invalid certificate binding and test old/new verification during rotation |
| [G10](chapters/G-microservices/G10-observability-and-incident-response.md) | Add two-service HTTP propagation and exporter interruption | Compare trace ancestry across the wire and show what telemetry loss does to diagnostic coverage |
| [H01](chapters/H-cloud-operations/H01-docker-for-java-services.md) | Extend the idle stop smoke test to include in-flight requests and a peer service | Observe a bounded drain under concurrent traffic and check Compose service-name resolution |
| [I04](chapters/I-system-design/I04-e-commerce-order-and-inventory-system.md) | Race release against fulfillment directly | Use independent database connections and assert that only the winning mutation can affect the stock count |
| [I05](chapters/I-system-design/I05-booking-and-reservation-platform.md) | Test database-clock eligibility under actual lock contention | Hold a conflicting row lock across expiry and check the production decision timestamp, late payment and reclaim behavior |
| [H02](chapters/H-cloud-operations/H02-kubernetes-fundamentals-and-troubleshooting.md) | Verify the manifest in a disposable local Kubernetes cluster | Exercise admission, endpoint readiness, rollout and metric-driven scaling with local test infrastructure |
| [I07](chapters/I-system-design/I07-multi-region-and-advanced-architecture.md) | Rehearse authority transfer under delay and process loss | Verify storage-enforced epochs, accepted-prefix recovery and routing convergence in a disposable multi-process simulation |
