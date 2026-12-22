"""Which variants .github/ci/device-plan.sh has android-device.yml test, per event; and that it ends red when it cannot tell."""

import json
import os
import re
import subprocess
import unittest
from pathlib import Path

import temporary
from test_hang_guard import executable

ROOT = Path(__file__).resolve().parents[2]
PLAN = ROOT / ".github" / "ci" / "device-plan.sh"
WORKFLOW = ROOT / ".github" / "workflows" / "android-device.yml"

# gh api answers the runs of the workflow, and the shard results of each run; run 13's jobs cannot be read.
FAKE_GH = """#!/usr/bin/env bash
call="$*"
case "$call" in
  *"/workflows/android-device.yml/runs?event=schedule&head_sha=$GITHUB_SHA"*) [ -e "$RUNS" ] && cat "$RUNS" ;;
  *"/actions/runs/13/jobs"*) exit 1 ;;
  *"/actions/runs/"*"/jobs"*) run=${call#*/actions/runs/}; cat "$RUNS-${run%%/*}" ;;
  *) exit 1 ;;
esac
"""


def plan(folder: Path, event: str, cwd: Path = ROOT, **env: str) -> tuple[int, dict[str, str], str]:
    """Runs the script for EVENT; returns its exit code, what it wrote to GITHUB_OUTPUT, and what it printed."""
    output = folder / "output"
    output.write_text("")
    base = {"EVENT": event, "GITHUB_OUTPUT": str(output), "GITHUB_STEP_SUMMARY": str(folder / "summary")}
    run = subprocess.run([str(PLAN)], env=os.environ | base | env, cwd=cwd, capture_output=True, text=True, timeout=60)
    values = dict(line.split("=", 1) for line in output.read_text().splitlines())
    return run.returncode, values, run.stdout + run.stderr


def git(repository: Path, *arguments: str) -> str:
    identity = ["-c", "user.name=test", "-c", "user.email=test@example.org", "-c", "commit.gpgsign=false"]
    return subprocess.run(["git", *identity, *arguments], cwd=repository, check=True, capture_output=True, text=True).stdout.strip()


def push_paths() -> list[str]:
    """The path patterns that start the workflow on a push to main, in their order."""
    text = WORKFLOW.read_text()
    block = text[text.index("    paths:\n") : text.index("  pull_request:")]
    return re.findall(r"^      - '([^']+)'$", block, re.MULTILINE)


def starts_on_push(path: str) -> bool:
    """GitHub's rule: the last pattern that matches decides, one with "!" against; "*" stops at a slash, "**" does not."""
    starts = False
    for pattern in push_paths():
        expression = re.escape(pattern.removeprefix("!")).replace(r"\*\*", ".*").replace(r"\*", "[^/]*")
        if re.fullmatch(expression, path):
            starts = not pattern.startswith("!")
    return starts


class DevicePlanTest(unittest.TestCase):
    def setUp(self) -> None:
        self.folder = temporary.folder(self)

    def pull_request(self, *changed: str, base: str | None = None) -> tuple[int, dict[str, str], str]:
        """The plan for a pull request that adds the files CHANGED."""
        repository = temporary.folder(self)
        git(repository, "init", "-q")
        git(repository, "commit", "-q", "--allow-empty", "-m", "base")
        start = git(repository, "rev-parse", "HEAD")
        for name in changed:
            path = repository / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(name)
        git(repository, "add", "-A", "-f")
        git(repository, "commit", "-q", "--allow-empty", "-m", "change")
        return plan(self.folder, "pull_request", repository, BASE=base or start, HEAD=git(repository, "rev-parse", "HEAD"))

    def test_a_pull_request_tests_the_required_variants_when_the_app_changed(self) -> None:
        code, values, _ = self.pull_request("docs/a.md", "app/src/main/A.kt")
        self.assertEqual(code, 0)
        self.assertEqual(json.loads(values["checks"]), ["hoch", "quer"])
        self.assertEqual(values["variants"], values["checks"])
        self.assertEqual(json.loads(values["shards"]), list(range(9)))
        self.assertEqual((values["shard-count"], values["note"]), ("9", ""))

    def test_a_pull_request_that_touches_nothing_the_device_tests_need_reports_its_checks_with_a_note(self) -> None:
        for changed in (("app/src/test/java/ATest.kt",), ("docs/a.md", "app/src/test/ä.kt")):
            with self.subTest(changed):
                code, values, _ = self.pull_request(*changed)
                self.assertEqual((code, values["variants"], json.loads(values["checks"])), (0, "[]", ["hoch", "quer"]))
                self.assertIn("not needed", values["note"])
                self.assertIn(values["note"], (self.folder / "summary").read_text())

    def test_unit_tests_next_to_app_code_still_start_the_device_tests(self) -> None:
        for changed in (("app/src/test/ATest.kt", "app/src/androidTest/B.kt"), ("app/src/main/Straße.kt",), ("app/src/testing/A.kt",)):
            with self.subTest(changed):
                self.assertEqual(self.pull_request(*changed)[1]["variants"], '["hoch","quer"]')

    def test_a_file_moved_out_of_the_app_counts_as_a_change_to_the_app(self) -> None:
        repository = temporary.folder(self)
        git(repository, "init", "-q")
        source = repository / "app" / "src" / "main" / "A.kt"
        source.parent.mkdir(parents=True)
        source.write_text("one\ntwo\nthree\n")
        git(repository, "add", "-A")
        git(repository, "commit", "-q", "-m", "base")
        (repository / "app" / "src" / "test").mkdir()
        git(repository, "mv", "app/src/main/A.kt", "app/src/test/A.kt")
        git(repository, "commit", "-q", "-m", "move")
        _, values, _ = plan(self.folder, "pull_request", repository, BASE="HEAD~1", HEAD="HEAD")
        self.assertEqual(values["variants"], '["hoch","quer"]')

    def test_a_failing_git_diff_ends_red_without_variants(self) -> None:
        code, values, _ = self.pull_request("app/src/main/A.kt", base="0" * 40)
        self.assertNotEqual(code, 0)
        self.assertNotIn("variants", values)
        self.assertNotIn("note", values)

    def test_an_empty_diff_tests_everything(self) -> None:
        self.assertEqual(self.pull_request()[1]["variants"], '["hoch","quer"]')

    def test_pull_requests_and_pushes_agree_on_the_files_that_matter(self) -> None:
        # Every push pattern with its wildcards filled in, and files next to them that must not match.
        filled = [pattern.removeprefix("!").replace("**", "some/file.kt").replace("*", "some") for pattern in push_paths()]
        self.assertIn("app/src/test/some/file.kt", filled)
        others = ["app/build.gradle.kts", "app/src/androidTest/A.kt", "app/src/tests/A.kt", "gradle/wrapper/gradle-wrapper.properties"]
        others += ["sub/build.gradle.kts", "sub/gradle.properties", "README.md", "docs/a.md", "backend/server.py", "web/src/app/a.ts"]
        others += [".claude/verify-fast.sh", ".claude/quer20-known-failures.txt", ".github/workflows/android.yml", "tools/app/a.py"]
        for name in filled + others:
            with self.subTest(name):
                _, values, _ = self.pull_request(name)
                self.assertEqual(values["variants"] != "[]", starts_on_push(name))

    def test_a_push_to_main_tests_all_but_quer20(self) -> None:
        code, values, _ = plan(self.folder, "push")
        self.assertEqual((code, json.loads(values["variants"])), (0, ["hoch", "quer", "quer13", "hoch20"]))
        self.assertEqual((values["checks"], values["shard-count"]), (values["variants"], "3"))

    def test_a_manual_run_tests_the_variants_it_is_given(self) -> None:
        default = re.search(r"^        default: (\S+)$", WORKFLOW.read_text(), re.MULTILINE)
        self.assertIsNotNone(default)
        every = ["hoch", "quer", "quer13", "hoch20", "quer20"]
        cases = {default[1]: ["quer13", "hoch20"], "all": every, "quer20": ["quer20"], " hoch20 , hoch, hoch20": ["hoch", "hoch20"]}
        for given, expected in cases.items():
            with self.subTest(given):
                code, values, _ = plan(self.folder, "workflow_dispatch", VARIANTS=given)
                self.assertEqual((code, json.loads(values["variants"]), values["checks"]), (0, expected, values["variants"]))

    def test_a_manual_run_with_an_invalid_list_ends_red(self) -> None:
        for given in ("", " , ", "quer14", "hoch,quer 20", "hoch, all", "*", "HOCH", "hoch\nnonsense"):
            with self.subTest(given):
                code, values, printed = plan(self.folder, "workflow_dispatch", VARIANTS=given)
                self.assertEqual((code, values), (1, {}))
                self.assertIn("::error::", printed)

    def test_an_event_without_a_plan_ends_red(self) -> None:
        self.assertEqual(plan(self.folder, "merge_group")[:2], (1, {}))

    def nightly(self, runs: dict[int, list[str]] | None) -> tuple[int, dict[str, str]]:
        """The plan of nightly run 9 when GitHub lists RUNS (id: conclusions of its quer20 shards) for this commit."""
        listed = self.folder / "runs"
        if runs is not None:
            listed.write_text("".join(f"{run}\n" for run in runs))
            for run, conclusions in runs.items():
                (self.folder / f"runs-{run}").write_text("".join(f"{conclusion}\n" for conclusion in conclusions))
        executable(self.folder / "gh", FAKE_GH)
        env = {"PATH": f"{self.folder}{os.pathsep}{os.environ['PATH']}", "RUNS": str(listed)}
        github = {"GITHUB_REPOSITORY": "o/r", "GITHUB_SHA": "abc", "GITHUB_RUN_ID": "9", "GITHUB_SERVER_URL": "https://github.com"}
        return plan(self.folder, "schedule", **env, **github)[:2]

    def test_the_nightly_run_tests_quer20_once_per_commit(self) -> None:
        cases = {
            "no nightly run on this commit yet": ({9: []}, True),
            "already tested, green or red": ({9: [], 7: ["success", "failure", "success"]}, False),
            "the last one skipped, the one before tested": ({9: [], 8: [], 7: ["success"]}, False),
            "the earlier one was cancelled": ({9: [], 7: ["success", "cancelled"]}, True),
            "the earlier one still runs": ({9: [], 7: ["success", "none"]}, True),
        }
        for name, (runs, tests) in cases.items():
            with self.subTest(name):
                code, values = self.nightly(runs)
                self.assertEqual((code, values["checks"]), (0, '["quer20"]'))
                self.assertEqual(values["variants"], '["quer20"]' if tests else "[]")
                self.assertEqual("runs/7" in values["note"], not tests)

    def test_a_nightly_run_that_cannot_list_the_earlier_ones_ends_red(self) -> None:
        for name, runs in {"the runs": None, "a run's jobs": {13: []}}.items():
            with self.subTest(name):
                code, values = self.nightly(runs)
                self.assertEqual(code, 1)
                self.assertNotIn("variants", values)


if __name__ == "__main__":
    unittest.main()
