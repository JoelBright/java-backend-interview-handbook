"""Exercise cache-aside and an invalidation race using a disposable Redis."""
import subprocess
import time
from contextlib import contextmanager


def docker(*args):
    return subprocess.check_output(["docker", *args], text=True, timeout=20).strip()


@contextmanager
def redis():
    container = docker("run", "--rm", "--pull=never", "-d", "--network=none",
                       "redis:7", "redis-server", "--bind", "127.0.0.1",
                       "--save", "", "--appendonly", "no")
    try:
        def command(*args):
            return docker("exec", container, "redis-cli", "--raw", "-e", *args)
        for _ in range(30):
            try:
                if command("PING") == "PONG":
                    break
            except subprocess.CalledProcessError:
                pass
            time.sleep(0.1)
        else:
            raise TimeoutError("Redis did not become ready")
        yield command
    finally:
        docker("stop", "-t", "5", container)


def check(command):
    key = "catalog:v1:tenant7:sku42"
    source = {key: "blue"}
    loads = 0

    def lookup():
        nonlocal loads
        cached = command("GET", key)
        if cached:
            return cached
        loads += 1
        value = source[key]
        command("SET", key, value, "EX", "60")
        return value

    print(command("INFO", "server").splitlines()[1])
    assert lookup() == lookup() == "blue" and loads == 1
    assert 0 < int(command("TTL", key)) <= 60
    source[key] = "green"
    assert lookup() == "blue"
    command("DEL", key)
    assert lookup() == "green" and loads == 2

    # Force the old reader to fill after a newer writer invalidates.
    command("DEL", key)
    snapshot = source[key]
    source[key] = "red"
    command("DEL", key)
    command("SET", key, snapshot, "EX", "60")
    assert lookup() == "green" and source[key] == "red"
    command("DEL", key)
    assert lookup() == "red" and loads == 3

    lease = key + ":refresh"
    assert command("SET", lease, "worker-A", "NX", "PX", "30000") == "OK"
    assert command("SET", lease, "worker-B", "NX", "PX", "30000") == ""
    release = """
        if redis.call('get', KEYS[1]) == ARGV[1] then
            return redis.call('del', KEYS[1])
        end
        return 0
    """
    assert command("EVAL", release, "1", lease, "worker-B") == "0"
    assert command("GET", lease) == "worker-A"
    assert command("EVAL", release, "1", lease, "worker-A") == "1"
    command("SET", "ephemeral", "value", "PX", "250")
    deadline = time.monotonic() + 5
    while command("EXISTS", "ephemeral") == "1":
        if time.monotonic() > deadline:
            raise TimeoutError("expiry not observed")
        time.sleep(0.05)
    assert command("TTL", "ephemeral") == "-2"
    print("cache, stale refill, lease ownership and expiry verified")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with assertions enabled")
    with redis() as client:
        check(client)
