"""Device selection before sharding and coverage across the variant's JUnit artifacts."""

import subprocess
import sys
import unittest
from pathlib import Path

import temporary

SCRIPT = Path(__file__).resolve().parents[2] / ".github/ci/device-tests.py"
CLASS = "de.quervia.app.ExampleTest"
SOURCE = """
class ExampleTest {
    @Test fun everywhere() {}
    @OnlyIn("hoch")
    @Test
    fun once() {}
    @OnlyIn("quer")
    @Test
    fun other() {}
}
"""


class DeviceTests(unittest.TestCase):
    def setUp(self) -> None:
        self.folder = temporary.folder(self)
        self.source = self.folder / "app/src/androidTest/ExampleTest.kt"
        self.source.parent.mkdir(parents=True)
        self.source.write_text(SOURCE)

    def invoke(self, *args: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run([sys.executable, SCRIPT, *args], cwd=self.folder, capture_output=True, text=True, timeout=10)

    def test_runner_excludes_only_methods_assigned_elsewhere(self) -> None:
        for variant, excluded in {"hoch": ["other"], "quer": ["once"], "quer13": ["once", "other"]}.items():
            with self.subTest(variant):
                run = self.invoke(variant)
                self.assertEqual(0, run.returncode, run.stderr)
                self.assertEqual(
                    "android.testInstrumentationRunnerArguments.notClass=" + ",".join(f"{CLASS}#{n}" for n in excluded), run.stdout.strip()
                )

    def test_a_typo_or_optional_variant_cannot_take_a_test_out_of_both_required_checks(self) -> None:
        for name in ("hoc", "quer20", ""):
            with self.subTest(name):
                self.source.write_text(SOURCE.replace("hoch", name))
                self.assertNotEqual(0, self.invoke("quer").returncode)

    def report(self, shard: int, name: str, result: str = "") -> None:
        path = self.folder / f"results/{shard}/TEST-run.xml"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(f'<testsuite><testcase classname="{CLASS}" name="{name}">{result}</testcase></testsuite>')

    def test_reports_must_cover_the_plan_once_without_skips_or_extra_tests(self) -> None:
        self.report(0, "everywhere")
        self.assertNotEqual(0, self.invoke("hoch", "results").returncode)
        self.report(1, "once", "<skipped/>")
        self.assertNotEqual(0, self.invoke("hoch", "results").returncode)
        self.report(1, "once")
        self.assertEqual(0, self.invoke("hoch", "results").returncode)
        for name in ("other", "once"):
            self.report(2, name)
            self.assertNotEqual(0, self.invoke("hoch", "results").returncode)
