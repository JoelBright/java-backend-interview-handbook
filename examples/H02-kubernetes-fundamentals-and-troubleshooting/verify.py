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
