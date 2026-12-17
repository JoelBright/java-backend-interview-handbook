"""Check exact filters, analyzed text and refresh on isolated Elasticsearch."""
import json
import os
import secrets
import subprocess
import time

IMAGE = "docker.elastic.co/elasticsearch/elasticsearch:8.14.3"


def run():
    env = dict(os.environ, ELASTIC_PASSWORD=secrets.token_hex(24))
    cid = subprocess.check_output([
        "docker", "run", "--rm", "--pull=never", "-d", "--network=none", "--hostname=localhost",
        "-e", "ELASTIC_PASSWORD", "-e", "discovery.type=single-node",
        "-e", "network.host=127.0.0.1", "-e", "xpack.security.enabled=true",
        "-e", "xpack.security.autoconfiguration.enabled=false",
        "-e", "xpack.security.http.ssl.enabled=false",
        "-e", "ES_JAVA_OPTS=-Xms512m -Xmx512m", IMAGE
    ], text=True, env=env, timeout=30).strip()
    try:
        def call(method, path, body=None):
            script = """
                curl --silent --fail --max-time 8 -u "elastic:$ELASTIC_PASSWORD" \\
                     -X "$1" -H 'Content-Type: application/json' \\
                     --data-binary @- "http://127.0.0.1:9200/$2"
            """
            raw = subprocess.check_output([
                "docker", "exec", "-i", cid, "bash", "-c", script, "api", method, path
            ], input=json.dumps(body) if body is not None else "", text=True, timeout=15)
            return json.loads(raw)

        deadline = time.monotonic() + 100
        while True:
            try:
                print(call("GET", "")["version"]["number"])
                break
            except subprocess.CalledProcessError:
                if subprocess.run(["docker", "inspect", cid], stdout=subprocess.DEVNULL,
                                  timeout=10).returncode != 0:
                    raise RuntimeError("Node exited during startup")
                if time.monotonic() > deadline:
                    raise TimeoutError("Elasticsearch startup")
                time.sleep(2)
        call("PUT", "products", {
            "settings": {"number_of_replicas": 0, "refresh_interval": "-1"},
            "mappings": {"properties": {
                "tenant": {"type": "keyword"}, "name": {"type": "text"}
            }}
        })
        query = {"query": {"bool": {
            "filter": [{"term": {"tenant": "T1"}}],
            "must": [{"match": {"name": "shoe"}}]
        }}}

        def results():
            return [hit["_id"] for hit in call("POST", "products/_search", query)["hits"]["hits"]]

        for key, tenant, name in [("1", "T1", "Blue Shoe"), ("2", "T2", "Blue Shoe"),
                                   ("3", "T1", "Green Bag")]:
            call("PUT", "products/_doc/" + key, {"tenant": tenant, "name": name})
        assert call("GET", "products/_doc/1")["found"]
        assert results() == []
        call("POST", "products/_refresh")
        assert results() == ["1"]
        print("document lookup, refresh and tenant-filtered search verified")
    finally:
        subprocess.run(["docker", "stop", "-t", "10", cid], check=True, timeout=30)


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run with assertions enabled")
    run()
