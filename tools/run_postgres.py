"""Run one trusted handbook SQL script against a fresh, local PostgreSQL 17."""
from pathlib import Path
import subprocess
import sys

if len(sys.argv) != 2:
    raise SystemExit("Usage: python tools/run_postgres.py examples/F01-sql-interview-problems/lab.sql")
root = Path(__file__).resolve().parents[1] / "examples"
script = Path(sys.argv[1]).resolve(strict=True)
if not script.is_relative_to(root) or script.suffix != ".sql":
    raise SystemExit("Choose a handbook SQL example.")

startup = """
export PGDATA=/tmp/handbook
export PGHOST=/tmp
initdb -U postgres -A trust --no-locale --encoding=UTF8 > /dev/null
pg_ctl -w -t 20 -o "-h '' -k /tmp" -l /tmp/server.log start
psql -X -v ON_ERROR_STOP=1 -U postgres -d postgres -c 'show server_version'
psql -X -v ON_ERROR_STOP=1 -U postgres -d postgres
pg_ctl -w -t 15 stop
"""
subprocess.run([
    "docker", "run", "--rm", "--pull=never", "--network=none", "-i",
    "--user=postgres", "--entrypoint=bash", "postgres:17-bookworm",
    "-eu", "-c", startup
], input=script.read_bytes(), check=True)
