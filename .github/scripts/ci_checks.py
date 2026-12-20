"""Select CI jobs from the complete Git diff and verify their final results."""

import json
import os
import re
import subprocess
import sys
from pathlib import Path

JOBS = frozenset({"backend", "frontend", "research-tools", "compose", "docs"})


def route(paths):
    selected = set()
    for path in paths:
        if path == "README.md" or path == "docs/preview-java-import.png":
            selected.add("docs")
        elif path.startswith("docs/source/"):
            return JOBS
        elif path.startswith("docs/") and path.endswith(".md"):
            selected.add("docs")
        elif path.startswith("backend/src/test/python/"):
            selected.add("research-tools")
        elif path.startswith("backend/src/test/java/"):
            selected.add("backend")
        elif path in {"backend/Dockerfile", "backend/.dockerignore"}:
            selected.add("compose")
        elif path.startswith("backend/"):
            selected.update({"backend", "compose"})
        elif path.startswith("frontend/tests/"):
            selected.add("frontend")
        elif path in {"frontend/Dockerfile", "frontend/.dockerignore",
                      "frontend/nginx.conf", "frontend/proxy_params_ssau"}:
            selected.add("compose")
        elif path.startswith("frontend/"):
            selected.update({"frontend", "compose"})
        elif path == "scripts/check-compose-http.sh":
            selected.update({"research-tools", "compose"})
        elif path.startswith("scripts/") or (path.startswith("Dataset.") and "/" not in path):
            selected.update({"backend", "research-tools"})
        elif path in {"compose.yaml", ".env.example"}:
            selected.add("compose")
        elif path == "compose.research.yml":
            selected.update({"research-tools", "compose"})
        else:
            return JOBS
    return selected or JOBS


def git(*args):
    return subprocess.check_output(["git", *args])


def sha(value):
    if not isinstance(value, str) or not re.fullmatch(r"[0-9a-f]{40}|[0-9a-f]{64}", value):
        raise ValueError("invalid revision")
    if not value.strip("0"):
        raise ValueError("zero revision")
    return value


def merge_base(base, head):
    bases = git("merge-base", "--all", base, head).decode("ascii").splitlines()
    if len(bases) != 1:
        raise ValueError("no unique merge base")
    return sha(bases[0])


def revisions(event_name, event):
    if event_name == "push" and isinstance(event["ref"], str) and event["ref"].startswith("refs/heads/"):
        head = sha(event["after"])
        if event["ref"] == "refs/heads/main":
            return sha(event["before"]), head
        # An earlier push on a working branch may have been cancelled.
        # Cover the entire branch since its divergence from main.
        return merge_base("refs/remotes/origin/main", head), head
    if event_name == "pull_request":
        pr = event["pull_request"]
        head = sha(pr["head"]["sha"])
        return merge_base(sha(pr["base"]["sha"]), head), head
    raise ValueError("full checks for this event")


def select(event_name, event):
    try:
        base, head = revisions(event_name, event)
        raw = git("diff", "--no-renames", "--name-only", "-z", base, head, "--")
        if not raw or not raw.endswith(b"\0"):
            raise ValueError("empty or incomplete diff")
        paths = [os.fsdecode(path) for path in raw[:-1].split(b"\0")]
        print(f"Considering {len(paths)} changed paths")
        return route(paths)
    except (KeyError, TypeError, ValueError, OSError, subprocess.CalledProcessError) as error:
        print(f"Running all jobs ({error})")
        return JOBS


def write_selection():
    try:
        event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text())
        selected = select(os.environ["GITHUB_EVENT_NAME"], event)
    except (KeyError, OSError, ValueError) as error:
        print(f"Running all jobs ({error})")
        selected = JOBS
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
        for job in sorted(JOBS):
            enabled = str(job in selected).lower()
            print(f"{job}={enabled}", file=output)
            print(f"{job}: {enabled}")


def verify_results(needs):
    changes = needs["changes"]
    detector_ok = changes["result"] == "success"
    valid = detector_ok
    ran = False
    for job in sorted(JOBS):
        flag = changes["outputs"].get(job)
        selected = not detector_ok or flag != "false"
        ran |= selected
        expected = "success" if selected else "skipped"
        actual = needs[job]["result"]
        print(f"{job}: {actual} (expected {expected})")
        valid &= flag in {"true", "false"} and actual == expected
    return valid and ran


if __name__ == "__main__":
    if sys.argv[1] == "select":
        write_selection()
    elif sys.argv[1] == "aggregate":
        sys.exit(0 if verify_results(json.loads(os.environ["CI_NEEDS"])) else 1)
    else:
        sys.exit("Unknown command")
