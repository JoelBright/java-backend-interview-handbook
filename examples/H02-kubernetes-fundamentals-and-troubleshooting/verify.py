"""Check source contracts and render Kubernetes objects offline."""
from copy import deepcopy
import json
from pathlib import Path
import subprocess
import unittest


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
    if hpa["scaleTargetRef"]["name"] != items["Deployment"]["metadata"]["name"]:
        raise ValueError("wrong scale target")
    if "cpu" not in container["resources"]["requests"]:
        raise ValueError("CPU utilization needs a request")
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

    def test_cpu_request_required(self):
        broken = deepcopy(self.stack)
        pod = next(i for i in broken["items"] if i["kind"] == "Deployment")["spec"]["template"]["spec"]
        del pod["containers"][0]["resources"]["requests"]["cpu"]
        with self.assertRaisesRegex(ValueError, "CPU utilization"):
            validate(broken)


if __name__ == "__main__":
    unittest.main(verbosity=2)
