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

    def report(self, shard: int, name: str, result: str = "", attempt: int = 1) -> None:
        suffix = "" if attempt == 1 else f"-attempt-{attempt}"
        path = self.folder / f"results/device-results-hoch-{shard}{suffix}/debug/TEST-run.xml"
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

    def test_latest_attempt_per_shard_wins_even_after_a_partial_rerun(self) -> None:
        self.report(0, "everywhere")
        self.report(1, "other")
        self.report(1, "once", attempt=10)
        self.report(1, "once", "<skipped/>", attempt=2)
        run = self.invoke("hoch", "results")
        self.assertEqual(0, run.returncode, run.stderr)
        self.report(1, "other", attempt=11)
        self.assertNotEqual(0, self.invoke("hoch", "results").returncode)

    def test_only_server_tests_may_be_skipped_and_they_cannot_be_restricted(self) -> None:
        for flag in ("realBackend", "worldTiles"):
            with self.subTest(flag):
                server = f'@Test fun online() {{ assumeTrue(InstrumentationRegistry.getArguments().getString("{flag}") == "true") }}'
                self.source.write_text(server)
                self.report(0, "online", "<skipped/>")
                run = self.invoke("hoch", "results")
                self.assertEqual(0, run.returncode, run.stderr)
                self.source.write_text('@OnlyIn("hoch")\n' + server)
                self.assertNotEqual(0, self.invoke("hoch").returncode)

    def test_unrestricted_ordinary_test_must_run(self) -> None:
        conditions = {
            "no condition": "",
            "system version": "assumeTrue(Build.VERSION.SDK_INT >= 33)",
            "unknown argument": 'assumeTrue(InstrumentationRegistry.getArguments().getString("slowTests") == "true")',
        }
        self.report(0, "everywhere", "<skipped/>")
        self.report(1, "once")
        for name, condition in conditions.items():
            with self.subTest(name):
                self.source.write_text(SOURCE.replace("everywhere() {}", f"everywhere() {{ {condition} }}"))
                run = self.invoke("hoch", "results")
                self.assertNotEqual(0, run.returncode)
                self.assertIn(f"Unexpected skip: {CLASS}#everywhere", run.stderr)

    def test_unrecognised_test_fails_even_alongside_recognised_methods(self) -> None:
        self.source.write_text(SOURCE + "\n@Test fun `other spelling`() {}")
        self.assertNotEqual(0, self.invoke("hoch").returncode)

    def test_empty_source_folder_fails(self) -> None:
        self.source.unlink()
        self.assertNotEqual(0, self.invoke("hoch").returncode)
