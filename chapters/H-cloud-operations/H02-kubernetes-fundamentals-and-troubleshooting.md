# H02 — Kubernetes fundamentals and troubleshooting

## 1. Metadata and learning objectives

Volume H · Cloud and operations · P0 · Java 25 LTS service image from H01 · Kubernetes stable APIs · kubectl 1.36 client used for offline verification.

Review H01 container lifecycle, G03 discovery and G12 scaling. Follow a manifest from controller reconciliation to a healthy endpoint, configure probes and requests, reason about a rollout and diagnose CrashLoopBackOff, unavailable Services and OOMKilled.

## 2. Executive overview

The team rolled out a new stock service. Three Pods exist, a Service has an address and requests still return 503. Kubernetes objects express desired state. Workload, scheduling, endpoint and load-balancer controllers reconcile related but distinct state. Determine which link never converged.

An interview answer should trace desired replicas, scheduled Pods, started containers, healthy endpoints and caller connectivity in order. Use observed state to eliminate causes. Restarting or changing the workload before observing it can erase useful evidence.

## 3. Fundamentals

| Object or concept | Job | Common diagnostic question |
|---|---|---|
| Pod | Shared execution and network boundary for one or more containers | Scheduled, initialized, started and ready? |
| Deployment | Desired replica and rollout state for interchangeable Pods | Which ReplicaSet is active and are updated Pods available? |
| Service | Stable address and DNS identity for a selected backend set | Does the selector yield ready EndpointSlices and correct ports? |
| ConfigMap | Non-secret configuration | Does the Pod reference the right object and key? |
| Secret | Sensitive data object with authorization and delivery controls | Who can read it or create Pods using it? |
| Ingress | HTTP route configuration implemented by a controller | Does the configured ingress class actually serve that route? |
| HPA | Reconciles replica count from metrics and policy | Are metrics, resource requests and scaling capacity present? |

Base64 encoding of a Secret does not provide encryption. Use restricted RBAC, encryption at rest as configured, secure delivery and a rotation plan. Pod environment loaded from a Secret or ConfigMap does not automatically change in a running process. Mounted data can be updated by kubelet under its projection rules, but the application must reload it, and subPath mounts have different update behavior. Never print Secret contents while troubleshooting ordinary availability.

## 4. Internal mechanics

### From apply to an endpoint

```text
Deployment -> ReplicaSet -> Pod object -> scheduler -> kubelet -> container
                                                      |
                                      startup and readiness probes
                                                      |
Service selector -> EndpointSlice controller -> ready Pod IP/port
                                                      |
HTTP host/path -> Ingress controller -> Service routing
```

Controllers reconcile desired and observed state. A Pod is replaceable. A Deployment rollout normally creates a new ReplicaSet when the Pod template changes, then scales old and new according to rollout policy. The scheduler places Pods using requests and other constraints. Kubelet invokes the runtime, mounts config and reports container and probe state. Available replicas may require sustained readiness under minReadySeconds. ProgressDeadlineExceeded signals a failed progress condition, which calls for investigation or an explicit rollback action.

The Service selects labels and has a port distinct from its targetPort. In this lab port 80 maps to a named port on the container at 8080. For a normal Service, EndpointSlices track readiness and termination. Dataplane behavior for draining endpoints depends on the implementation and settings. Neither a valid ClusterIP nor DNS alone proves ready backends. An Ingress also requires a matching controller and implementation-specific TLS/address setup. The lab's fictional host and ingress class are placeholders. Kubernetes has frozen the Ingress API for new features and recommends Gateway API for feature development.

### Lifecycle and resources

A startup probe gives slow initialization a separate period before readiness and liveness checks begin. Readiness controls eligibility for serving traffic and failure does not restart the container. Liveness failure may restart it after thresholds. Only use liveness for a fault restart can remedy. An unavailable downstream service should not make all local instances restart. The tiny H01 program needs no separate liveness in this fixture. A production endpoint should express serving capability and keep bounded probe cost.

Requests guide scheduling and supply the denominator for CPU-based utilization. Limits constrain execution. CPU limits can throttle. Memory pressure can result in termination when cgroup memory constraints cannot be satisfied. Check whether a Pod was evicted or a container was OOMKilled. Those have different scopes. Include nonheap and auxiliary process costs when sizing Java.

In the fixture requests are 100 millicores and 128 MiB, while limits are 500 millicores and 256 MiB. Two replicas at 120% average CPU utilization against a 70% target imply a simplified recommendation of ceiling(2×120/70)=4, subject to metric availability, tolerance, scale behavior and bounds. CPU can be above 100% of request while below limit. HPA requires a metrics API and a controller able to read it. To avoid replica ownership fights, arrange GitOps/apply behavior so it does not repeatedly reset desired replicas managed by HPA.

### Safe triage

Run the following illustrative commands only against the explicitly selected disposable namespace and context. Identify the exact Pod from get output rather than assuming a name.

```shell
kubectl --context lab --namespace handbook-h02 get deployment,rs,pods,svc
kubectl --context lab --namespace handbook-h02 describe deployment stock
kubectl --context lab --namespace handbook-h02 get endpointslice -l kubernetes.io/service-name=stock
kubectl --context lab --namespace handbook-h02 get events --sort-by=.metadata.creationTimestamp
kubectl --context lab --namespace handbook-h02 describe pod POD
kubectl --context lab --namespace handbook-h02 logs POD -c stock --previous
kubectl --context lab --namespace handbook-h02 rollout status deployment/stock --timeout=30s
```

CrashLoopBackOff indicates restart backoff following repeated container failures. Inspect last state, exit reason, startup configuration and previous logs. Pending can indicate resource requests, affinity, quotas, unbound storage or image setup states. ImagePullBackOff calls for image name, registry authorization and platform checks. Readiness failures show a running process may not be ready to serve. Check path, port, startup time and conditions. Events are transient evidence. Combine them with durable logs, rollout history, metrics and recent configuration changes.

## 5. Implementation

### Minimal selector and port

```text
template labels app=stock-lab
service selector app=stock-lab
service port 80 -> targetPort http -> container port http=8080
readiness GET /ready on http
```

An accidental label or named-port change can disconnect this chain. The model uses mode configuration as a wiring example. The H01 application does not branch on MODE. Keep real credentials out of the example and provide an approved injected Secret only when the service needs one.

### Runnable offline contract checks

Run from the repository root with Python 3.10+ and kubectl installed.

```shell
python examples/H02-kubernetes-fundamentals-and-troubleshooting/verify.py
kubectl kustomize examples/H02-kubernetes-fundamentals-and-troubleshooting
```

The JSON list is a Kubernetes manifest written in JSON to keep the test fixture dependency-free. Kustomize renders the resources and assigns the test namespace without cluster calls. The Python tests check relationships and mutate selectors, CPU quantities and the HPA target. Match apps/v1, Deployment and name together. A present zero request leaves utilization undefined. Require a positive request no larger than the configured limit. This fixture accepts whole millicore strings or decimal cores with up to three fractional digits, a subset of [Kubernetes CPU syntax](https://kubernetes.io/docs/concepts/configuration/manage-resources-containers/). The render does not perform API server admission, schema enforcement or controller execution. To deploy an adapted version, load the H01 image into an explicitly isolated local cluster, create the named namespace, choose a valid ingress class if needed, and install a metrics provider for HPA. Those actions are outside this offline test.

#### [stack.json](../../examples/H02-kubernetes-fundamentals-and-troubleshooting/stack.json)

```json
{
  "apiVersion": "v1",
  "kind": "List",
  "items": [
    {
      "apiVersion": "v1",
      "kind": "ConfigMap",
      "metadata": {
        "name": "stock-settings"
      },
      "data": {
        "MODE": "sandbox"
      }
    },
    {
      "apiVersion": "apps/v1",
      "kind": "Deployment",
      "metadata": {
        "name": "stock"
      },
      "spec": {
        "replicas": 2,
        "selector": {
          "matchLabels": {
            "app": "stock-lab"
          }
        },
        "minReadySeconds": 5,
        "progressDeadlineSeconds": 120,
        "strategy": {
          "type": "RollingUpdate",
          "rollingUpdate": {
            "maxUnavailable": 0,
            "maxSurge": 1
          }
        },
        "template": {
          "metadata": {
            "labels": {
              "app": "stock-lab"
            }
          },
          "spec": {
            "automountServiceAccountToken": false,
            "terminationGracePeriodSeconds": 15,
            "containers": [
              {
                "name": "stock",
                "image": "handbook-h01-stock:lab",
                "imagePullPolicy": "IfNotPresent",
                "ports": [
                  {
                    "name": "http",
                    "containerPort": 8080
                  }
                ],
                "env": [
                  {
                    "name": "MODE",
                    "valueFrom": {
                      "configMapKeyRef": {
                        "name": "stock-settings",
                        "key": "MODE"
                      }
                    }
                  }
                ],
                "readinessProbe": {
                  "httpGet": {
                    "path": "/ready",
                    "port": "http"
                  },
                  "periodSeconds": 3
                },
                "startupProbe": {
                  "httpGet": {
                    "path": "/ready",
                    "port": "http"
                  },
                  "periodSeconds": 2,
                  "failureThreshold": 20
                },
                "resources": {
                  "requests": {
                    "cpu": "100m",
                    "memory": "128Mi"
                  },
                  "limits": {
                    "cpu": "500m",
                    "memory": "256Mi"
                  }
                },
                "securityContext": {
                  "runAsNonRoot": true,
                  "runAsUser": 10001,
                  "allowPrivilegeEscalation": false,
                  "readOnlyRootFilesystem": true,
                  "capabilities": {
                    "drop": [
                      "ALL"
                    ]
                  },
                  "seccompProfile": {
                    "type": "RuntimeDefault"
                  }
                }
              }
            ]
          }
        }
      }
    },
    {
      "apiVersion": "v1",
      "kind": "Service",
      "metadata": {
        "name": "stock"
      },
      "spec": {
        "selector": {
          "app": "stock-lab"
        },
        "ports": [
          {
            "name": "http",
            "port": 80,
            "targetPort": "http"
          }
        ]
      }
    },
    {
      "apiVersion": "autoscaling/v2",
      "kind": "HorizontalPodAutoscaler",
      "metadata": {
        "name": "stock"
      },
      "spec": {
        "scaleTargetRef": {
          "apiVersion": "apps/v1",
          "kind": "Deployment",
          "name": "stock"
        },
        "minReplicas": 2,
        "maxReplicas": 5,
        "metrics": [
          {
            "type": "Resource",
            "resource": {
              "name": "cpu",
              "target": {
                "type": "Utilization",
                "averageUtilization": 70
              }
            }
          }
        ]
      }
    },
    {
      "apiVersion": "networking.k8s.io/v1",
      "kind": "Ingress",
      "metadata": {
        "name": "stock"
      },
      "spec": {
        "ingressClassName": "lab-example",
        "rules": [
          {
            "host": "stock.example.invalid",
            "http": {
              "paths": [
                {
                  "path": "/ready",
                  "pathType": "Exact",
                  "backend": {
                    "service": {
                      "name": "stock",
                      "port": {
                        "name": "http"
                      }
                    }
                  }
                }
              ]
            }
          }
        ]
      }
    }
  ]
}
```

#### [kustomization.yaml](../../examples/H02-kubernetes-fundamentals-and-troubleshooting/kustomization.yaml)

```yaml
apiVersion: kustomize.config.k8s.io/v1beta1
kind: Kustomization
namespace: handbook-h02
resources:
  - stack.json
```

#### [verify.py](../../examples/H02-kubernetes-fundamentals-and-troubleshooting/verify.py)

```py
"""Check source contracts and render Kubernetes objects offline."""
from copy import deepcopy
from decimal import Decimal
import json
import re
from pathlib import Path
import subprocess
import unittest


def millicores(value):
    if isinstance(value, str) and re.fullmatch(r"[0-9]+m", value):
        return Decimal(value[:-1])
    if re.fullmatch(r"[0-9]+(?:\.[0-9]{1,3})?", str(value)):
        return Decimal(str(value)) * 1000
    raise ValueError("CPU utilization requires cores or whole millicores")


def validate(stack):
    items = {item["kind"]: item for item in stack["items"]}
    if len(items) != len(stack["items"]):
        raise ValueError("one object per expected kind")
    deployment = items["Deployment"]["spec"]
    template = deployment["template"]
    labels = template["metadata"]["labels"]
    for selector in (deployment["selector"]["matchLabels"], items["Service"]["spec"]["selector"]):
        if not selector or any(labels.get(key) != value for key, value in selector.items()):
            raise ValueError("selectors must select the Pod template")
    container, = template["spec"]["containers"]
    for var in container["env"]:
        ref = var["valueFrom"]["configMapKeyRef"]
        config = items["ConfigMap"]
        if ref["name"] != config["metadata"]["name"] or ref["key"] not in config["data"]:
            raise ValueError("missing ConfigMap key")
    names = {p["name"] for p in container["ports"]}
    service = items["Service"]
    service_port, = service["spec"]["ports"]
    if service_port["targetPort"] not in names:
        raise ValueError("unmatched container port")
    for check in (container["readinessProbe"], container["startupProbe"]):
        if check["httpGet"]["port"] not in names or check["httpGet"]["path"] != "/ready":
            raise ValueError("unmatched health contract")
    hpa = items["HorizontalPodAutoscaler"]["spec"]
    target = {"apiVersion": "apps/v1", "kind": "Deployment",
              "name": items["Deployment"]["metadata"]["name"]}
    if items["Deployment"]["apiVersion"] != "apps/v1" or hpa.get("scaleTargetRef") != target:
        raise ValueError("wrong scale target")
    resources = container["resources"]
    request = millicores(resources.get("requests", {}).get("cpu"))
    if not 0 < request <= millicores(resources["limits"]["cpu"]):
        raise ValueError("CPU utilization needs a positive request within the limit")
    ingress = items["Ingress"]["spec"]["rules"][0]["http"]["paths"][0]["backend"]["service"]
    if (ingress["name"], ingress["port"]["name"]) != (service["metadata"]["name"], service_port["name"]):
        raise ValueError("Ingress backend disagrees with Service")


class Contracts(unittest.TestCase):
    root = Path(__file__).resolve().parent
    stack = json.loads((root / "stack.json").read_text(encoding="utf-8"))

    def test_valid_contract_and_offline_render(self):
        validate(self.stack)
        rendered = subprocess.run(["kubectl", "kustomize", str(self.root)],
                                  capture_output=True, text=True, timeout=15, check=True).stdout
        self.assertEqual(rendered.count("namespace: handbook-h02"), 5)

    def test_service_selector_mismatch(self):
        broken = deepcopy(self.stack)
        next(i for i in broken["items"] if i["kind"] == "Service")["spec"]["selector"] = {"app": "typo"}
        with self.assertRaisesRegex(ValueError, "selectors"):
            validate(broken)

    def test_cpu_quantity(self):
        for value in ("0", "0m", "-1m", "0.0001", "nan", "501m", "1", None, True, "1m", "0.5"):
            with self.subTest(value=value):
                items = {i["kind"]: i for i in deepcopy(self.stack)["items"]}
                pod = items["Deployment"]["spec"]["template"]["spec"]
                pod["containers"][0]["resources"]["requests"]["cpu"] = value
                stack = {"items": list(items.values())}
                if value in ("1m", "0.5"):
                    validate(stack)
                else:
                    with self.assertRaisesRegex(ValueError, "CPU"):
                        validate(stack)

    def test_scale_target_identity(self):
        for field, value in (("kind", "StatefulSet"), ("apiVersion", "apps/v2"), ("name", "other")):
            with self.subTest(field=field):
                stack = deepcopy(self.stack)
                hpa = next(i for i in stack["items"] if i["kind"] == "HorizontalPodAutoscaler")
                hpa["spec"]["scaleTargetRef"][field] = value
                with self.assertRaisesRegex(ValueError, "scale target"):
                    validate(stack)

    def test_cpu_request_required(self):
        broken = deepcopy(self.stack)
        pod = next(i for i in broken["items"] if i["kind"] == "Deployment")["spec"]["template"]["spec"]
        del pod["containers"][0]["resources"]["requests"]["cpu"]
        with self.assertRaisesRegex(ValueError, "CPU utilization"):
            validate(broken)


if __name__ == "__main__":
    unittest.main(verbosity=2)
```

## 6. Alternatives and trade-offs

| Choice | Useful for | Cost |
|---|---|---|
| Deployment | Replicated stateless frontends and workers | Instances are replaceable and identity is not stable |
| StatefulSet | Stable identities or persistent storage relationships | Ordered rollout and application-managed state recovery requirements |
| Job | Run-to-completion maintenance or batch tasks | Retry, idempotency and timeout policy need explicit design |
| ClusterIP Service | Internal stable routing | Requires another access path for external clients |
| Ingress or Gateway API | Shared external application routing | Controller, TLS and traffic lifecycle dependency |
| Horizontal scaling | Independent replicas and variable capacity | Downstream quotas, metric lag and warm-up |
| Right-sizing requests | Better scheduling and predictable capacity | Overestimates waste resources, underestimates distort pressure |

Scale and rollout strategies depend on readiness accuracy and surge capacity. maxUnavailable zero supports retaining available replicas during updates, but maxSurge one still needs enough additional node and quota capacity. A Pod disruption budget constrains voluntary disruptions under its API semantics and needs a sensible healthy baseline. It is not a substitute for a rollout strategy.

## 7. Production considerations

Pin images by approved digest and use meaningful versions in labels and annotations. Review imperative rollout actions against the desired Git state. Track Deployment conditions, per-revision error and latency rates, Pod readiness, crash counts and saturation. Validate manifests in CI with schema and admission tests where available. Offline relationship tests catch specific defects early and leave live-controller behavior to a disposable environment.

Use namespaces, RBAC, service accounts and network policies for isolation. NetworkPolicy only acts when the selected CNI enforces it. Avoid assuming namespace creation automatically blocks traffic. Limit secret access and automatic token mounting. Verify readiness behavior with actual dependency failure and ensure scale settings fit the cluster and downstream capacity.

Treat rollbacks as compatibility decisions. A Deployment rollback restores a prior Pod template revision when available. It does not restore external database structure or arbitrary ConfigMap/Secret contents. Keep expand/contract discipline for schema changes and version configuration deliberately. Review whether old instances can still interpret current event formats.

## 8. Interview questions and answers

1. **Why are Pods and containers different?** A Pod groups containers with shared network identity and lifecycle resources. A container is one process environment within it.
2. **What causes a Deployment rollout?** Changes to the Pod template create a new revision. Scaling alone can change replica count without starting a new template revision.
3. **Why can DNS resolve while requests fail?** A Service name can resolve without ready endpoints. Verify readiness, selectors, targetPort and dataplane policy.
4. **When should a probe failure restart the JVM?** When a liveness fault indicates restartable process failure. Readiness handles temporary inability to serve without restarting.
5. **Why have a startup probe?** It protects slow initialization from liveness or readiness checks until startup is established within an explicit budget.
6. **What is OOMKilled?** A container process was killed under out-of-memory conditions according to runtime evidence. Inspect cgroup usage, limits and node pressure.
7. **Why do CPU requests matter to HPA?** When using resource utilization, the ratio depends on requested CPU. Missing requests can prevent the metric driving a decision.
8. **Does an Ingress object provide its own load balancer?** A controller must implement the route. Check class selection, address, backend and TLS settings.
9. **Can a ConfigMap edit update existing env variables immediately?** Env variables are set at process creation. Roll out new containers or use an approved dynamic configuration mechanism.
10. **Why check logs with previous?** A prior crashed container may hold the startup exception. The current restart may have different or incomplete logs.

## 9. Production scenarios

### Pods crash after a new configuration deploy

Check rollout events and previous container logs. Inspect missing key refs and startup parsing. Revert or roll forward both template and compatible config, as appropriate. Verify the new Pod becomes ready and the controller sees available replicas. Keep the faulty configuration diff and add an isolated startup regression test.

### Service has no ready endpoints after a refactor

Compare selectors with actual Pod labels and inspect probe results. Verify targetPort resolves to the intended container listener. Fix the resource whose contract changed incorrectly. Test connectivity from an allowed namespace to distinguish routing from policy. Do not make all Pods ready by bypassing the failing health check.

### Pods restart while CPU looks low

Inspect last termination reason and exit code. If OOMKilled, examine container memory, JVM heap and native usage, threads and other processes. Check scheduling and node eviction evidence independently. Correct sizing and excess demand, and test with the same limit.

### Rollout sticks with maxUnavailable zero

Check capacity, quotas, image pull and startup probe on the surge Pod. An old ready Deployment can remain serving while the new replica never becomes available. Add appropriate headroom or correct the template. If rollback is needed, verify the previous version can read the current schema and configuration.

## 10. Solved problems

### 1. Diagnose a routing chain

Given template labels app=stock-lab and selector app=stock-v2, no endpoints match even if both Pods are ready. Restore the intended selector or change the matching template in a controlled rollout. With selector fixed and Service targetPort web while the only named container port is http, the routing chain still fails. Align the target name to http. Then inspect EndpointSlice readiness and test the internal callers.

The fixture asserts selectors are nonempty and included in Pod labels. It also checks targetPort and probe names, ConfigMap keys, HPA target and Ingress backend. For a selector of k equalities, matching one template requires O(k) work with map lookups. Cover missing labels, wrong values and named-port mismatches when extending the test.

### 2. Calculate resource placement and scaling

A node has 900m allocatable CPU after reservations and existing requests consume 600m. With 100m requests, three more fixture Pods fit by CPU alone. Memory requests, Pod limits, affinity and zone constraints can reduce the count. HPA aims for 70% utilization. Two 100m-request Pods each using 120m suggest four replicas by the simplified formula. New replicas may be Pending if other constraints or capacity prevent placement.

For a rollout with two desired replicas, maxUnavailable zero and maxSurge one, allow space for the third Pod and any terminating Pods still consuming resources. Test a surge denial and correct readiness reporting. CPU capacity and the simplified recommendation take constant arithmetic given inputs. The scheduler uses additional constraints.

### 3. Distinguish crash classes

Input shows restart count increasing and state Waiting with reason CrashLoopBackOff. Last termination OOMKilled and a cgroup spike are evidence for a memory limit issue. Previous logs with IllegalArgumentException about configuration and exit 1 indicate a startup error instead. A startup probe failure in events can explain a kubelet restart before readiness. Capture last state, events and logs together. Check the image revision and compare with the last healthy replica.

Fix the cause and watch fresh rollout conditions and normalized restart count. Reproduce config failures by starting the same image and schema in an isolated test. Reproduce memory limits under controlled synthetic load. Avoid triggering faults on a shared cluster while gathering evidence.

## 11. Quick revision

- Follow desired Deployment to scheduled Pods to ready endpoints to caller.
- Verify label, named-port, network and ingress contracts in that order.
- Define startup, readiness and liveness for distinct purposes.
- Schedule based on requests. Test runtime limits and HPA dependencies.
- Investigate last state, recent events and previous logs before restarting.
- Rollbacks restore templates and still require compatible data and config.

## 12. References

- [Kubernetes Deployments](https://kubernetes.io/docs/concepts/workloads/controllers/deployment/)
- [Kubernetes Service and EndpointSlices](https://kubernetes.io/docs/concepts/services-networking/service/)
- [Kubernetes probes](https://kubernetes.io/docs/concepts/configuration/liveness-readiness-startup-probes/)
- [Container resource management](https://kubernetes.io/docs/concepts/configuration/manage-resources-containers/)
- [Horizontal Pod autoscaling](https://kubernetes.io/docs/tasks/run-application/horizontal-pod-autoscale/)
- [Troubleshooting applications](https://kubernetes.io/docs/tasks/debug/debug-application/)
- [Ingress concepts](https://kubernetes.io/docs/concepts/services-networking/ingress/)
- [Good practices for Kubernetes Secrets](https://kubernetes.io/docs/concepts/security/secrets-good-practices/)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · H01 — Docker for Java services](H01-docker-for-java-services.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**H02 generated.** Next is [H03 — AWS microservice architecture](H03-aws-microservice-architecture.md) (P1).

**Remediation verification.** All five tests passed, including the 1m and 0.5 core boundaries, invalid requests and independent changes to target kind, API version and name.

**Original verification.** Python ran three passing tests and kubectl 1.36.1 rendered five resources offline with the intended namespace. Both deliberate negative tests passed. The H01 container was exercised separately. API server admission, scheduling, controller behavior and ingress or autoscaling are design material here.
