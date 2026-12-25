"""When android.yml checks a pull request (.github/ci/changed-code.sh), and what its required check "build" makes of that."""

import os
import re
import subprocess
import textwrap
import unittest
from pathlib import Path

import temporary
from test_device_plan import git

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / ".github" / "ci" / "changed-code.sh"
WORKFLOW = ROOT / ".github" / "workflows" / "android.yml"


class ChangedCodeTest(unittest.TestCase):
    def setUp(self) -> None:
        self.repository = temporary.folder(self)
        git(self.repository, "init", "-q")
        self.commit("app/A.kt", "docs/old.md", text="one\ntwo\nthree\n")

    def commit(self, *names: str, text: str = "changed\n") -> None:
        for name in names:
            path = self.repository / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text)
        git(self.repository, "add", "-A", "-f")
        git(self.repository, "commit", "-q", "--allow-empty", "-m", "change")

    def decide(self, event: str = "pull_request", base: str = "HEAD~1") -> tuple[int, str]:
        """Runs the script on the last commit; returns its exit code and what it wrote to GITHUB_OUTPUT."""
        output = temporary.folder(self) / "output"
        output.write_text("")
        env = os.environ | {"EVENT": event, "BASE": base, "HEAD": "HEAD", "GITHUB_OUTPUT": str(output)}
        run = subprocess.run([str(SCRIPT)], env=env, cwd=self.repository, capture_output=True, text=True, timeout=60)
        return run.returncode, output.read_text()

    def test_only_documentation_needs_no_build(self) -> None:
        self.commit("README.md", "docs/a.md", "docs/Übersicht.png", "backend/README.md")
        self.assertEqual(self.decide(), (0, "code=false\n"))

    def test_code_and_the_feature_map_need_one(self) -> None:
        for name in (
            "app/A.kt",
            "docs/feature-map.md",
            "app/Straße.kt",
            "app/docs/a.txt",
            ".github/workflows/android.yml",
            "backend/a.md\ndocs/b.py",
        ):
            with self.subTest(name):
                self.commit("docs/a.md", name, text=name)
                self.assertEqual(self.decide(), (0, "code=true\n"))

    def test_code_moved_into_the_documentation_needs_one(self) -> None:
        git(self.repository, "mv", "app/A.kt", "docs/A.kt")
        self.commit()
        self.assertEqual(self.decide(), (0, "code=true\n"))

    def test_a_failing_git_diff_ends_red_without_an_answer(self) -> None:
        self.commit("docs/a.md")
        code, output = self.decide(base="0" * 40)
        self.assertNotEqual(code, 0)
        self.assertEqual(output, "")

    def test_an_empty_diff_and_every_other_event_check_everything(self) -> None:
        self.commit()
        self.assertEqual(self.decide(), (0, "code=true\n"))
        self.assertEqual(self.decide("push", base=""), (0, "code=true\n"))
        self.assertEqual(self.decide("workflow_dispatch", base=""), (0, "code=true\n"))


class RequiredCheckTest(unittest.TestCase):
    def build(self, changes: str, code: str, verify: str) -> int:
        """The exit code of the job "build", run as GitHub does, for the results of the jobs before it."""
        job = WORKFLOW.read_text().split("\n  build:\n")[1]
        script = re.search(r"\n        run: \|\n((?:          .*\n|\n)+)", job)
        assert script
        env = os.environ | {"CHANGES": changes, "CODE": code, "VERIFY": verify}
        command = ["bash", "-e", "-c", textwrap.dedent(script[1])]
        return subprocess.run(command, env=env, capture_output=True, timeout=60).returncode

    def test_it_is_green_only_after_the_checks_or_for_documentation_alone(self) -> None:
        self.assertEqual(self.build("success", "true", "success"), 0)
        self.assertEqual(self.build("success", "false", "skipped"), 0)

    def test_it_is_red_when_checks_failed_or_nobody_said_that_none_were_needed(self) -> None:
        cases = [("failure", "", "skipped"), ("failure", "false", "skipped"), ("cancelled", "", "skipped")]
        cases += [("success", "", "skipped"), ("success", "yes", "skipped")]
        cases += [("success", "true", result) for result in ("failure", "cancelled", "skipped", "")]
        for case in cases:
            with self.subTest(case):
                self.assertEqual(self.build(*case), 1)


if __name__ == "__main__":
    unittest.main()
