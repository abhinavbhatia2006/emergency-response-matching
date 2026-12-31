"""Guarded image-only rolling update of a single Sahara deployment."""
import argparse
import json
import re
import subprocess
import sys


def deploy(k, name, image, timeout):
    if name not in ("sahara", "sahara-worker") or not 10 <= timeout <= 3600:
        raise ValueError("Select a Sahara deployment and a timeout from 10 to 3600 seconds")
    if not re.fullmatch(r"[a-z0-9][a-z0-9._:/-]*@sha256:[a-f0-9]{64}", image):
        raise ValueError("Provide an immutable image reference with a sha256 digest")
    resource = "deployment/" + name

    def wait(seconds):
        k("rollout", "status", resource, "--timeout=" + str(seconds) + "s")

    def change(before, replacement):
        # Ignore autoscaler writes to replicas. Reject a different deployment or pod template.
        patch = [
            {"op": "test", "path": "/metadata/uid", "value": before["metadata"]["uid"]},
            {"op": "test", "path": "/spec/template", "value": before["spec"]["template"]},
            {"op": "replace", "path": "/spec/template/spec/containers/0/image", "value": replacement},
        ]
        return k("patch", resource, "--type=json", "-p", json.dumps(patch), "-o", "json")

    def verify(expected):
        actual = k("get", resource, "-o", "json")
        if (actual["metadata"]["uid"] != expected["metadata"]["uid"] or
                actual["spec"]["template"] != expected["spec"]["template"]):
            raise RuntimeError("Deployment changed during rollout. Check the active revision.")

    current = k("get", resource, "-o", "json")
    wait(timeout)
    containers = current["spec"]["template"]["spec"]["containers"]
    if not containers or containers[0]["name"] != "service" or current["spec"].get("paused"):
        raise ValueError("Check the service container and deployment status")
    previous = containers[0]["image"]
    if image == previous:
        verify(current)
        return 0
    candidate = change(current, image)
    try:
        wait(timeout)
    except subprocess.CalledProcessError:
        print("Update failed. Attempting guarded image rollback.", file=sys.stderr)
        restored = change(candidate, previous)
        wait(360)
        verify(restored)
        return 2
    verify(candidate)
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--context", required=True)
    parser.add_argument("--namespace", required=True)
    parser.add_argument("--deployment", required=True, choices=["sahara", "sahara-worker"])
    parser.add_argument("--image", required=True)
    parser.add_argument("--timeout", type=int, default=360)
    args = parser.parse_args()
    if not args.context.strip() or not args.namespace.strip():
        parser.error("Explicit cluster context and namespace required")

    def kubectl(*action):
        command = ["kubectl", "--context="+args.context, "--namespace="+args.namespace, *action]
        response = subprocess.run(command, check=True, stdout=subprocess.PIPE, text=True)
        if action[-1] == "json":
            return json.loads(response.stdout)
        print(response.stdout.strip())

    try:
        return deploy(kubectl, args.deployment, args.image, args.timeout)
    except (subprocess.CalledProcessError, RuntimeError, ValueError):
        print("Unable to verify release. Inspect deployment and rollout history.", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
