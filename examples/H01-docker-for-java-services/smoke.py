"""Test one isolated Compose project and remove its disposable resources."""
import json
from pathlib import Path
import re
import subprocess
import uuid

root = Path(__file__).resolve().parent
project = "handbook-h01-" + uuid.uuid4().hex[:10]
compose = ["docker", "compose", "-p", project, "-f", str(root / "compose.yaml")]


def run(*args):
    return subprocess.run(args, check=True, text=True, stdout=subprocess.PIPE,
                          timeout=240).stdout.strip()


context = run("docker", "context", "inspect", "--format", "{{.Endpoints.docker.Host}}")
if not context.startswith(("npipe:", "unix:")):
    raise SystemExit("Use a local Docker engine for this exercise.")

try:
    run(*compose, "up", "--build", "--wait", "--wait-timeout", "45")
    container = run(*compose, "ps", "-q", "stock")
    if run("docker", "exec", container, "id", "-u") != "10001":
        raise AssertionError("expected non-root runtime")
    run("docker", "exec", container, "java", "-Xmx32m", "-cp", "/app", "StockServer", "probe")
    info = json.loads(run("docker", "inspect", container))[0]
    if info["HostConfig"]["Memory"] != 256 * 1024 * 1024:
        raise AssertionError("expected 256 MiB limit")
    if not info["HostConfig"]["ReadonlyRootfs"] or info["HostConfig"]["PortBindings"]:
        raise AssertionError("unexpected root filesystem or published ports")
    logs = run("docker", "logs", container)
    heap = re.search(r"ready maxHeap=(\d+)", logs)
    if not heap or not 0 < int(heap[1]) < 128 * 1024 * 1024:
        raise AssertionError("unexpected heap with configured RAM percentage")
    run(*compose, "stop")
    result = json.loads(run("docker", "inspect", container))[0]["State"]
    if result["OOMKilled"] or result["ExitCode"] not in (0, 143):
        raise AssertionError("unexpected termination")
    if "shutdown complete" not in run("docker", "logs", container):
        raise AssertionError("shutdown hook did not complete")
    print("non-root, resource limits, health check and graceful shutdown passed")
finally:
    run(*compose, "down", "--rmi", "local")
