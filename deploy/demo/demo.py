"""Launch a dedicated local Sahara installation and an explicitly requested public tunnel."""
import argparse
from datetime import datetime, timezone
import os
from pathlib import Path
import re
import secrets
import subprocess
import time

ROOT = Path(__file__).resolve().parent
PRIVATE = ROOT / "private"
SETTINGS = PRIVATE / "settings"
ADMIN = PRIVATE / "initial-admin"
KEYS = ("POSTGRES_PASSWORD", "OWNER_PASSWORD", "APP_PASSWORD", "SAHARA_DATA_KEY")


def initialize():
    PRIVATE.mkdir(mode=0o700, exist_ok=True)
    if not SETTINGS.exists():
        for path, content in [(ADMIN, secrets.token_hex(20) + "\n"),
                              (SETTINGS, "".join(f"{k}={secrets.token_hex(32)}\n" for k in KEYS))]:
            with os.fdopen(os.open(path, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), "w") as f:
                f.write(content)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["start", "status", "restart-tunnel", "stop", "backup",
                                           "verify-local", "verify-restore"])
    action = parser.parse_args().action
    ci = action.startswith("verify-")
    if ci and os.getenv("GITHUB_ACTIONS") != "true":
        parser.error("Verification requires an isolated CI runner.")
    if action in ("start", "verify-local"):
        initialize()
    if not SETTINGS.is_file():
        parser.error("No demo settings found. Run start first.")
    command = ["docker", "compose", "--env-file", "private/settings", "-f", "compose.yaml"]
    if ci:
        command += ["-f", "ci.yaml"]
    else:
        command += ["-p", "sahara-demo", "--profile", "public"]
    env = {k: v for k, v in os.environ.items() if k not in (*KEYS, "BOOTSTRAP_PASSWORD", "COMPOSE_PROFILES")}

    def dc(*args, capture=False, stdin=None, extra=None, output=None):
        result = subprocess.run(command + list(args), env={**env, **(extra or {})}, cwd=ROOT, check=True,
                                input=stdin, stdout=subprocess.PIPE if capture else output)
        if capture:
            return result.stdout.decode().strip()

    def sql(statement, database="sahara"):
        return dc("exec", "-T", "db", "psql", "-XqAt", "-v", "ON_ERROR_STOP=1", "-U", "postgres",
                  "-d", database, stdin=statement.encode(), capture=True)

    def backup():
        folder = PRIVATE / "backups"
        folder.mkdir(mode=0o700, exist_ok=True)
        target = folder / datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S%fZ.dump")
        temp = target.with_suffix(".partial")
        with temp.open("xb") as out:
            dc("exec", "-T", "db", "pg_dump", "-U", "postgres", "-Fc", "sahara", output=out)
        dc("exec", "-T", "db", "pg_restore", "--list", stdin=temp.read_bytes(), capture=True)
        temp.rename(target)
        print("Saved", target)
        return target

    def url():
        logs = dc("logs", "--no-color", "--tail", "120", "tunnel", capture=True)
        found = re.findall(r"https://[-a-z0-9]+\.trycloudflare\.com\b", logs)
        if found and "Registered tunnel connection" in logs:
            print(found[-1])
            return True
        return False

    def open_tunnel():
        dc("up", "-d", "--no-build", "--no-deps", "--force-recreate", "tunnel")
        for _ in range(45):
            time.sleep(1)
            if url():
                return
        dc("stop", "tunnel")
        raise SystemExit("Connection timed out. Check the demo tunnel logs before retrying.")

    if action == "stop":
        dc("down")
        return
    if action == "restart-tunnel":
        if not dc("ps", "--status", "running", "-q", "app", capture=True):
            raise SystemExit("Start the demo first.")
        dc("exec", "-T", "app", "wget", "-q", "-O", "/dev/null", "http://127.0.0.1:8080/healthz")
        open_tunnel()
        return
    if action == "backup":
        backup()
        return
    if action == "verify-restore":
        dump = backup()
        db = "drill_" + secrets.token_hex(8)
        sql(f"CREATE DATABASE {db}")
        try:
            dc("exec", "-T", "db", "pg_restore", "-U", "postgres", "-d", db, "--exit-on-error",
               stdin=dump.read_bytes())
            checks = (ROOT.parent / "checks.sql").read_text()
            if sql(checks, db) or sql("""SELECT count(*) FROM requests r JOIN allocations a ON a.request_id=r.id
                JOIN supplies s ON s.id=a.supply_id WHERE r.state='RESERVED' AND r.quantity=2
                AND a.quantity=2 AND s.reserved=2 AND s.total=3""", db) != "1":
                raise SystemExit("Restored data failed verification.")
        finally:
            sql(f"DROP DATABASE {db}")
        return
    if not ci and dc("ps", "--status", "running", "-q", "tunnel", capture=True):
        if url():
            return
        raise SystemExit("Tunnel is starting or reconnecting. Check status again.")
    if action == "status":
        raise SystemExit("The demo tunnel is stopped.")
    dc("build", "app", *(["db"] if ci else []))
    if ci:
        dc("stop", "edge")
    dc("stop", "app")
    dc("up", "-d", "--wait", "db")
    if sql("SELECT to_regclass('public.operators')"):
        backup()
    dc("run", "--rm", "--no-deps", "--pull", "never", "migrate")
    sql((ROOT.parent / "grants.sql").read_text())
    start = ("up", "-d", "--wait", "--no-deps", "app")
    if sql("SELECT count(*) FROM operators WHERE role='ADMIN'") == "0":
        dc(*start, extra={"BOOTSTRAP_PASSWORD": ADMIN.read_text().strip()})
    # Recreate before opening the tunnel so the public process never has the initial password.
    dc(*start)
    if ci:
        dc("up", "-d", "--wait", "--no-deps", "--force-recreate", "edge")
        return
    open_tunnel()


if __name__ == "__main__":
    main()
