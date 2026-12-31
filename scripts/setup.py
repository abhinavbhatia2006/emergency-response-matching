"""Generate local credentials once and start a loopback-only installation."""
from pathlib import Path
import os
import secrets
import subprocess

root = Path(__file__).resolve().parents[1]
env = root / ".env"
if not env.exists():
    with os.fdopen(os.open(env, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600), "w") as f:
        f.write(f"DATABASE_PASSWORD={secrets.token_hex(24)}\n")
        f.write(f"ADMIN_PASSWORD={secrets.token_hex(20)}\n")
        f.write("APP_PORT=8080\n")
if not any(line.startswith("SAHARA_DATA_KEY=") for line in env.read_text().splitlines()):
    with env.open("a") as f:
        f.write(f"\nSAHARA_DATA_KEY={secrets.token_hex(32)}\n")
subprocess.run(["docker", "compose", "up", "-d", "--build", "--wait",
                "--wait-timeout", "300"], cwd=root, check=True)
subprocess.run(["docker", "compose", "port", "app", "8080"], cwd=root, check=True)
print("Sign in as admin with the initial ADMIN_PASSWORD in .env. Change it after signing in.")
