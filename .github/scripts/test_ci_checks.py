import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from ci_checks import JOBS, route, select, verify_results


BEFORE = "a" * 40
AFTER = "b" * 40
BASE = "c" * 40
PUSH = {"ref": "refs/heads/feature", "before": BEFORE, "after": AFTER}
MAIN_PUSH = {**PUSH, "ref": "refs/heads/main"}


class RoutingTest(unittest.TestCase):
    def test_each_path_class(self):
        cases = {
            "README.md": {"docs"},
            "docs/API.md": {"docs"},
            "docs/preview-java-import.png": {"docs"},
            "docs/source/standard.md": JOBS,
            "backend/src/test/python/test_tools.py": {"research-tools"},
            "backend/src/test/java/ParserTest.java": {"backend"},
            "backend/src/main/java/Parser.java": {"backend", "compose"},
            "backend/pom.xml": {"backend", "compose"},
            "backend/Dockerfile": {"compose"},
            "backend/.dockerignore": {"compose"},
            "frontend/tests/api.test.ts": {"frontend"},
            "frontend/src/App.tsx": {"frontend", "compose"},
            "frontend/package-lock.json": {"frontend", "compose"},
            "frontend/Dockerfile": {"compose"},
            "frontend/.dockerignore": {"compose"},
            "frontend/nginx.conf": {"compose"},
            "frontend/proxy_params_ssau": {"compose"},
            "scripts/check-compose-http.sh": {"research-tools", "compose"},
            "scripts/run-experiment.sh": {"backend", "research-tools"},
            "Dataset.xlsx": {"backend", "research-tools"},
            "Dataset.sha256": {"backend", "research-tools"},
            "compose.yaml": {"compose"},
            ".env.example": {"compose"},
            "compose.research.yml": {"research-tools", "compose"},
            "docs/unclassified.json": JOBS,
            ".github/workflows/checks.yml": JOBS,
            ".github/scripts/ci_checks.py": JOBS,
            "results/test/report.md": JOBS,
            "new-file": JOBS,
        }
        for path, expected in cases.items():
            with self.subTest(path=path):
                self.assertEqual(route([path]), expected)

    def test_union_and_unknown(self):
        self.assertEqual(route(["docs/API.md", "scripts/run-dev.sh"]),
                         {"docs", "backend", "research-tools"})
        self.assertEqual(route(["frontend/tests/a.ts", "backend/src/test/java/A.java"]),
                         {"frontend", "backend"})
        self.assertEqual(route(["README.md", "unknown"]), JOBS)
        self.assertEqual(route([]), JOBS)

    @patch("ci_checks.git", return_value=b"README.md\0backend/src/main/a\0")
    def test_main_push_uses_before_and_after(self, git):
        self.assertEqual(select("push", MAIN_PUSH), {"docs", "backend", "compose"})
        git.assert_called_once_with("diff", "--no-renames", "--name-only", "-z", BEFORE, AFTER, "--")

    @patch("ci_checks.git", side_effect=[(BASE + "\n").encode(), b"docs/API.md\0"])
    def test_working_branch_uses_main_merge_base(self, git):
        self.assertEqual(select("push", PUSH), {"docs"})
        self.assertEqual(git.call_args_list[0].args, ("merge-base", "--all", "refs/remotes/origin/main", AFTER))
        self.assertEqual(git.call_args_list[1].args[-3:], (BASE, AFTER, "--"))

    @patch("ci_checks.git", side_effect=[(BASE + "\n").encode(), b"docs/API.md\0"])
    def test_new_working_branch_uses_main_merge_base(self, git):
        self.assertEqual(select("push", {**PUSH, "before": "0" * 40}), {"docs"})
        self.assertEqual(git.call_args_list[0].args, ("merge-base", "--all", "refs/remotes/origin/main", AFTER))
        self.assertEqual(git.call_args_list[1].args[-3:], (BASE, AFTER, "--"))

    @patch("ci_checks.git", side_effect=[(BASE + "\n").encode(), b"frontend/tests/a.ts\0"])
    def test_pr_uses_common_base(self, git):
        event = {"pull_request": {"base": {"sha": BEFORE}, "head": {"sha": AFTER}}}
        self.assertEqual(select("pull_request", event), {"frontend"})
        self.assertEqual(git.call_args_list[0].args, ("merge-base", "--all", BEFORE, AFTER))
        self.assertEqual(git.call_args_list[1].args[-3:], (BASE, AFTER, "--"))

    @patch("ci_checks.git")
    def test_manual_and_tag_are_full(self, git):
        self.assertEqual(select("workflow_dispatch", {}), JOBS)
        self.assertEqual(select("push", {**PUSH, "ref": "refs/tags/v1"}), JOBS)
        git.assert_not_called()

    @patch("ci_checks.git")
    def test_diff_failure_and_empty_output(self, git):
        git.side_effect = subprocess.CalledProcessError(1, "git")
        self.assertEqual(select("push", MAIN_PUSH), JOBS)
        self.assertEqual(select("push", PUSH), JOBS)
        git.side_effect = None
        for raw in (b"", b"README.md", b"README.md\0\0"):
            git.return_value = raw
            self.assertEqual(select("push", MAIN_PUSH), JOBS)

    @patch("ci_checks.git", return_value=(BASE + "\n" + BEFORE + "\n").encode())
    def test_ambiguous_merge_base(self, git):
        self.assertEqual(select("push", {**PUSH, "before": "0" * 40}), JOBS)

    @patch("ci_checks.git", return_value="docs/файл с \n переносом.md\0".encode())
    def test_null_separated_unicode_paths(self, git):
        self.assertEqual(select("push", MAIN_PUSH), {"docs"})

    @patch("ci_checks.git")
    def test_invalid_events(self, git):
        self.assertEqual(select("push", {}), JOBS)
        self.assertEqual(select("push", {**PUSH, "after": "0" * 40}), JOBS)
        self.assertEqual(select("push", {**MAIN_PUSH, "before": "--not-a-sha"}), JOBS)
        self.assertEqual(select("push", {**MAIN_PUSH, "before": "0" * 40}), JOBS)
        git.assert_not_called()


    def test_real_multicommit_diff_rename_and_deletion(self):
        with tempfile.TemporaryDirectory() as directory:
            previous = Path.cwd()
            os.chdir(directory)
            try:
                def git(*args):
                    return subprocess.check_output(["git", "-c", "core.fileMode=false", *args],
                                                   stderr=subprocess.PIPE).decode().strip()

                git("init", "-q")
                git("config", "user.name", "CI test")
                git("config", "user.email", "ci@example.invalid")
                Path("README.md").write_text("documentation")
                Path("frontend/tests").mkdir(parents=True)
                Path("frontend/tests/deleted.ts").write_text("test")
                git("add", ".")
                git("commit", "-qm", "base")
                before = git("rev-parse", "HEAD")
                Path("backend/src/test/java").mkdir(parents=True)
                git("mv", "README.md", "backend/src/test/java/new.md")
                git("commit", "-qm", "rename across areas")
                git("rm", "frontend/tests/deleted.ts")
                git("commit", "-qm", "delete test")
                after = git("rev-parse", "HEAD")
                event = {**MAIN_PUSH, "before": before, "after": after}
                self.assertEqual(select("push", event), {"docs", "backend", "frontend"})
            finally:
                os.chdir(previous)


    def test_two_pushes_keep_unmerged_backend_under_check(self):
        with tempfile.TemporaryDirectory() as directory:
            previous = Path.cwd()
            os.chdir(directory)
            try:
                def git(*args):
                    return subprocess.check_output(["git", "-c", "core.fileMode=false", *args],
                                                   stderr=subprocess.PIPE).decode().strip()

                git("init", "-q")
                git("config", "user.name", "CI test")
                git("config", "user.email", "ci@example.invalid")
                Path("README.md").write_text("documentation")
                git("add", ".")
                git("commit", "-qm", "base")
                base = git("rev-parse", "HEAD")
                git("update-ref", "refs/remotes/origin/main", base)
                Path("backend").mkdir()
                Path("backend/pom.xml").write_text("<project/>")
                git("add", ".")
                git("commit", "-qm", "first push changes backend")
                first = git("rev-parse", "HEAD")
                self.assertEqual(select("push", {**PUSH, "before": base, "after": first}),
                                 {"backend", "compose"})

                Path("README.md").write_text("updated documentation")
                git("add", ".")
                git("commit", "-qm", "second push changes README")
                second = git("rev-parse", "HEAD")
                event = {**PUSH, "before": first, "after": second}
                self.assertEqual(select("push", event), {"backend", "compose", "docs"})

                # Once the backend change has reached main, only docs are outstanding.
                git("update-ref", "refs/remotes/origin/main", first)
                self.assertEqual(select("push", event), {"docs"})
            finally:
                os.chdir(previous)


def results(selected):
    return {
        "changes": {"result": "success", "outputs": {job: str(job in selected).lower() for job in JOBS}},
        **{job: {"result": "success" if job in selected else "skipped"} for job in JOBS},
    }


class AggregateTest(unittest.TestCase):
    def test_all_or_selected_success(self):
        self.assertTrue(verify_results(results(JOBS)))
        self.assertTrue(verify_results(results({"docs"})))

    def test_selected_job_must_pass(self):
        for status in ("failure", "cancelled", "skipped"):
            needs = results({"backend"})
            needs["backend"]["result"] = status
            self.assertFalse(verify_results(needs))

    def test_empty_invalid_or_failed_detector(self):
        self.assertFalse(verify_results(results(set())))
        needs = results(JOBS)
        del needs["changes"]["outputs"]["compose"]
        self.assertFalse(verify_results(needs))
        needs = results(JOBS)
        needs["changes"]["result"] = "failure"
        self.assertFalse(verify_results(needs))


if __name__ == "__main__":
    unittest.main()
