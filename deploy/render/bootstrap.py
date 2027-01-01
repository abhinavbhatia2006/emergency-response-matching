"""Emit an atomic initial installation for a fresh, dedicated Neon database."""
import argparse
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def block(path):
    # Keep each migration (including trigger bodies) intact for SQL transaction APIs.
    source = path.read_text(encoding="utf-8").strip()
    if "$install$" in source or not source.endswith(";"):
        raise ValueError(f"Review SQL delimiters in {path.name}")
    return f"DO $install$ BEGIN\n{source}\nEND $install$;"


def statements():
    # Deliberately fail on an existing role, before touching any tables or credentials.
    yield "CREATE ROLE sahara_app LOGIN;"
    yield "REVOKE CREATE ON SCHEMA public FROM PUBLIC;"
    migrations = ROOT / "src/main/resources/db/migration"
    files = sorted(migrations.glob("V*.sql"), key=lambda f: int(f.name.split("__")[0][1:]))
    if not files:
        raise RuntimeError("No migrations found")
    for path in files:
        yield block(path)
    yield block(ROOT / "deploy/grants.sql")
    yield """DO $password$
DECLARE
    secret text := replace(gen_random_uuid()::text || gen_random_uuid()::text, '-', '');
BEGIN
    EXECUTE format('ALTER ROLE sahara_app PASSWORD %L', secret);
    PERFORM set_config('sahara.bootstrap_password', secret, true);
END $password$;"""
    yield "SELECT current_setting('sahara.bootstrap_password') AS password;"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--json", action="store_true", help="For a transactional SQL client")
    if parser.parse_args().json:
        print(json.dumps(list(statements())))
    else:
        print("BEGIN;", *statements(), "COMMIT;", sep="\n")
