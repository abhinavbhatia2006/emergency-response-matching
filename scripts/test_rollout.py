import copy
import json
import subprocess
import unittest
import rollout

IMAGE = "registry.example.invalid/sahara@sha256:" + "a"*64
PREVIOUS = "registry.example.invalid/sahara@sha256:" + "b"*64


class Deployment:
    """Model the API server preconditions, including an edit after a failed rollout."""
    def __init__(self, failure=False, concurrent=False):
        self.failure, self.concurrent = failure, concurrent
        self.revision = {"metadata": {"uid": "original"}, "spec": {"template": {
            "spec": {"containers": [{"name": "service", "image": PREVIOUS}]}}}}
        self.images = []

    def __call__(self, *args):
        if args[0] == "get":
            return copy.deepcopy(self.revision)
        if args[0] == "patch":
            patch = json.loads(args[args.index("-p")+1])
            current = self.revision
            for op in patch:
                parts = op["path"].strip("/").split("/")
                target = current
                for key in parts[:-1]:
                    target = target[int(key) if key.isdigit() else key]
                if op["op"] == "test":
                    if target[parts[-1]] != op["value"]:
                        raise subprocess.CalledProcessError(1,args)
                elif op["op"] == "replace":
                    target[parts[-1]] = op["value"]
                    self.images.append(op["value"])
                else:
                    raise AssertionError(op)
            return copy.deepcopy(current)
        if args[0:2] != ("rollout","status"):
            raise AssertionError(args)
        if self.failure and self.images == [IMAGE]:
            if self.concurrent:
                self.revision["spec"]["template"]["spec"]["containers"][0]["image"] = "operator-fix"
            raise subprocess.CalledProcessError(1,args)


class RolloutTest(unittest.TestCase):
    def test_healthy_image_stays_deployed(self):
        cluster=Deployment()
        self.assertEqual(0,rollout.deploy(cluster,"sahara",IMAGE,30))
        self.assertEqual([IMAGE],cluster.images)

    def test_timeout_restores_last_healthy_image(self):
        cluster=Deployment(failure=True)
        self.assertEqual(2,rollout.deploy(cluster,"sahara-worker",IMAGE,30))
        self.assertEqual([IMAGE,PREVIOUS],cluster.images)

    def test_timeout_does_not_revert_an_intervening_operator_fix(self):
        cluster=Deployment(failure=True,concurrent=True)
        with self.assertRaises(subprocess.CalledProcessError):
            rollout.deploy(cluster,"sahara",IMAGE,30)
        self.assertEqual([IMAGE],cluster.images)

    def test_changed_image_after_rollback_requires_inspection(self):
        cluster=Deployment(failure=True)
        def edit_after_rollback(*args):
            result=cluster(*args)
            if args[0]=="rollout" and cluster.images==[IMAGE,PREVIOUS]:
                cluster.revision["spec"]["template"]["spec"]["containers"][0]["image"]="other-release"
            return result
        with self.assertRaises(RuntimeError):
            rollout.deploy(edit_after_rollback,"sahara",IMAGE,30)

    def test_reject_mutable_release_before_touching_a_workload(self):
        cluster=Deployment()
        with self.assertRaises(ValueError):
            rollout.deploy(cluster,"sahara","example.invalid/sahara:latest",30)
        self.assertEqual([],cluster.images)
