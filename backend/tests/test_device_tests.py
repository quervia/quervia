"""The cut of each variant's device tests into shards, and coverage across the variant's JUnit artifacts."""

import os
import re
import subprocess
import sys
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import temporary

SCRIPT = Path(__file__).resolve().parents[2] / ".github/ci/device-tests.py"
ROOT = SCRIPT.parents[2]
VARIANTS = ("hoch", "quer", "quer13", "hoch20", "quer20")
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
        self.times = self.folder / ".github/ci/device-times.txt"
        self.times.parent.mkdir(parents=True)
        self.source.write_text(SOURCE)

    def invoke(self, *args: str, cwd: Path | None = None, **env: str) -> subprocess.CompletedProcess[str]:
        command = [sys.executable, SCRIPT, *args]
        return subprocess.run(command, cwd=cwd or self.folder, env=os.environ | env, capture_output=True, text=True, timeout=10)

    def write_tests(self, count: int, server: int = 0) -> list[str]:
        """Writes a class with COUNT tests and SERVER more that need a server; returns the names of all."""
        condition = 'assumeTrue(InstrumentationRegistry.getArguments().getString("realBackend") == "true")'
        bodies = {f"test{n:02}": "" for n in range(count)} | {f"online{n}": condition for n in range(server)}
        self.source.write_text("\n".join(f"@Test fun {name}() {{ {body} }}" for name, body in bodies.items()))
        return list(bodies)

    def excluded(self, variant: str, shard: int, count: int, cwd: Path | None = None) -> set[str]:
        run = self.invoke(variant, str(shard), str(count), cwd=cwd)
        self.assertEqual(0, run.returncode, run.stderr)
        match = re.fullmatch(r"android\.testInstrumentationRunnerArguments\.notClass=(\S*)\n", run.stdout)
        assert match, run.stdout
        return set(filter(None, match[1].split(",")))

    def exclusions(self, variant: str, count: int, cwd: Path | None = None) -> list[set[str]]:
        """What each of COUNT shards excludes; each is a process of its own, as in CI."""
        with ThreadPoolExecutor(8) as pool:
            return list(pool.map(lambda shard: self.excluded(variant, shard, count, cwd), range(count)))

    def shards(self, tests: list[str], count: int) -> list[set[str]]:
        """What each shard runs: the tests its exclusions leave. Fails unless each test runs in exactly one shard."""
        everything = {f"{CLASS}#{name}" for name in tests}
        shards = [everything - excluded for excluded in self.exclusions("hoch", count)]
        self.assertEqual(sorted(everything), sorted(name for shard in shards for name in shard))
        return [{name.removeprefix(f"{CLASS}#") for name in shard} for shard in shards]

    def test_runner_excludes_only_methods_assigned_elsewhere(self) -> None:
        for variant, excluded in {"hoch": ["other"], "quer": ["once"], "quer13": ["once", "other"]}.items():
            with self.subTest(variant):
                self.assertEqual({f"{CLASS}#{n}" for n in excluded}, self.excluded(variant, 0, 1))

    def test_every_test_runs_in_exactly_one_shard_whatever_the_table_says(self) -> None:
        tests = self.write_tests(12, server=3)
        complete = "".join(f"ExampleTest#{name} {5 * n + 5}\n" for n, name in enumerate(tests))
        tables = {
            "complete": complete,
            "empty": "",
            "missing entries": "ExampleTest#test03 40\n",
            "extra and renamed": complete + "GoneTest#test01 90\nExampleTest#test0 90\nExampleTest#test011 90\n",
            "zero": "".join(f"ExampleTest#{name} 0\n" for name in tests),
            "broken": "\n#\nExampleTest#test00\nExampleTest#test01 fast\nExampleTest#test02 -5\nExampleTest#test03 1e9\n"
            "ExampleTest#test04 99999999999\nExampleTest#test05 nan\nExampleTest#test06 ²\n<<<<<<< HEAD\n12\n\0",
            "all shorter than a skipped test": "".join(f"ExampleTest#{name} 1\n" for name in tests),
            "twice": complete + complete.replace(" ", " 1"),
            "one test longer than all others": complete + "ExampleTest#test05 9999\n",
        }
        for name, text in tables.items():
            for count in (1, 3, 9, 12):
                with self.subTest(name, count=count):
                    self.times.write_text(text)
                    for shard in self.shards(tests, count):
                        self.assertTrue(any(test.startswith("test") for test in shard), "a shard with server tests only runs nothing")

    def test_without_a_table_every_test_still_runs_once(self) -> None:
        self.shards(self.write_tests(12, server=3), 9)

    def test_a_table_that_is_no_text_loses_no_test(self) -> None:
        self.times.write_bytes(b"\xff\xfe\x00ExampleTest#test01 5\n")
        self.shards(self.write_tests(12), 9)

    def test_more_shards_than_tests_run_each_test_once_and_name_the_idle_shard(self) -> None:
        tests = self.write_tests(2, server=1)
        everything = {f"{CLASS}#{name}" for name in tests if name.startswith("test")}
        for shard in (0, 1):
            self.assertEqual(1, len(everything - self.excluded("hoch", shard, 4)))
        self.assertNotEqual(self.excluded("hoch", 0, 4), self.excluded("hoch", 1, 4))
        for shard in (2, 3):
            run = self.invoke("hoch", str(shard), "4")
            self.assertNotEqual(0, run.returncode)
            self.assertIn("more shards than tests", run.stderr)
        for shard, count in ((4, 4), (-1, 4), (0, 0)):
            self.assertNotEqual(0, self.invoke("hoch", str(shard), str(count)).returncode)

    def test_the_cut_balances_the_times_and_counts_an_unknown_test_as_average(self) -> None:
        tests = self.write_tests(5)
        self.times.write_text("ExampleTest#test00 60\nExampleTest#test01 30\nExampleTest#test02 20\nExampleTest#test03 10\n")
        # test04 counts 30, the mean of the others.
        self.assertEqual([{"test00", "test02"}, {"test01", "test03", "test04"}], self.shards(tests, 2))

    def test_skipped_server_tests_do_not_pile_up_in_one_shard(self) -> None:
        tests = self.write_tests(3, server=6)
        self.times.write_text("ExampleTest#test00 10\nExampleTest#test01 10\nExampleTest#test02 10\n")
        self.assertEqual([3, 3, 3], [len(shard) for shard in self.shards(tests, 3)])

    def test_shards_and_attempts_agree_on_the_cut(self) -> None:
        self.write_tests(12, server=3)
        self.times.write_text("ExampleTest#test03 40\nExampleTest#test07 25\n")
        # Python orders a set of strings anew in every process, by this seed.
        for shard in ("0", "8"):
            self.assertEqual(1, len({self.invoke("hoch", shard, "9", PYTHONHASHSEED=str(seed)).stdout for seed in range(8)}))

    def test_the_real_tests_run_once_in_every_variant_and_number_of_shards(self) -> None:
        once: dict[str, set[str]] = {}
        for variant in VARIANTS:
            elsewhere = self.excluded(variant, 0, 1, ROOT)
            for count in (3, 9):
                with self.subTest(variant, count=count):
                    excluded = self.exclusions(variant, count, ROOT)
                    # A test runs in the shards that do not exclude it.
                    runs = {name: sum(name not in shard for shard in excluded) for name in set().union(*excluded)}
                    self.assertEqual(elsewhere, {name for name, times in runs.items() if times == 0})
                    self.assertEqual({1}, {times for name, times in runs.items() if name not in elsewhere})
                    once[variant] = set(runs)
        self.assertEqual(1, len({frozenset(names) for names in once.values()}), "all variants plan the same tests")

    def test_a_typo_or_optional_variant_cannot_take_a_test_out_of_both_required_checks(self) -> None:
        for name in ("hoc", "quer20", ""):
            with self.subTest(name):
                self.source.write_text(SOURCE.replace("hoch", name))
                self.assertNotEqual(0, self.invoke("quer", "0", "1").returncode)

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

    def test_the_check_names_the_tests_without_a_time(self) -> None:
        self.report(0, "everywhere")
        self.report(1, "once")
        self.times.write_text("ExampleTest#everywhere 5\n")
        self.assertIn("::notice::.github/ci/device-times.txt has no time for ExampleTest#once;", self.invoke("hoch", "results").stdout)
        self.times.write_text("ExampleTest#everywhere 5\nExampleTest#once 5\n")
        run = self.invoke("hoch", "results")
        self.assertEqual((0, False), (run.returncode, "::notice::" in run.stdout), run.stdout)

    def test_only_server_tests_may_be_skipped_and_they_cannot_be_restricted(self) -> None:
        for flag in ("realBackend", "worldTiles"):
            with self.subTest(flag):
                server = f'@Test fun online() {{ assumeTrue(InstrumentationRegistry.getArguments().getString("{flag}") == "true") }}'
                self.source.write_text(server)
                self.report(0, "online", "<skipped/>")
                run = self.invoke("hoch", "results")
                self.assertEqual(0, run.returncode, run.stderr)
                self.source.write_text('@OnlyIn("hoch")\n' + server)
                self.assertNotEqual(0, self.invoke("hoch", "0", "1").returncode)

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
        self.assertNotEqual(0, self.invoke("hoch", "0", "1").returncode)

    def test_empty_source_folder_fails(self) -> None:
        self.source.unlink()
        self.assertNotEqual(0, self.invoke("hoch", "0", "1").returncode)

    def renew(self, script: str) -> subprocess.CompletedProcess[str]:
        """Runs renew-times against a gh that SCRIPT answers for; $run is the run whose results it asks for, $dir their folder."""
        gh = self.folder / "bin/gh"
        gh.parent.mkdir(exist_ok=True)
        gh.write_text(f'#!/usr/bin/env bash\nif [ "$2" = list ]; then printf "1\\n2\\n3\\n"; exit; fi\nrun=$3; dir=${{!#}}\n{script}\n')
        gh.chmod(0o755)
        return self.invoke("renew-times", PATH=f"{gh.parent}{os.pathsep}{os.environ['PATH']}")

    def test_renewing_takes_the_median_of_the_tests_that_passed_and_still_exist(self) -> None:
        self.times.write_text("GoneTest#old 50\n")
        case = f'<testcase classname="{CLASS}" name="%s" time="%s">%s</testcase>'
        run = self.renew(f"""
[ "$run" != 3 ] || {{ echo "no valid artifacts found to download" >&2; exit 1; }}
mkdir -p "$dir/device-results-quer13-0/debug"
{{ echo "<testsuite>"
  printf '{case}' everywhere "$((run * 10 + 6))" "" once 1.2 "" other 80 "<failure/>" gone 30 ""
  echo "</testsuite>"; }} > "$dir/device-results-quer13-0/debug/TEST-run.xml"
""")
        self.assertEqual(0, run.returncode, run.stderr)
        # 16 and 26 s have the median 21, and no time falls below one step.
        table = self.times.read_text()
        self.assertEqual("ExampleTest#everywhere 20\nExampleTest#once 5\n", table)

    def test_a_failed_download_or_no_result_leaves_the_table_alone(self) -> None:
        for answer in ("HTTP 401: Bad credentials", "no valid artifacts found to download"):
            with self.subTest(answer):
                self.times.write_text("ExampleTest#once 50\n")
                self.assertNotEqual(0, self.renew(f'echo "{answer}" >&2; exit 1').returncode)
                self.assertEqual("ExampleTest#once 50\n", self.times.read_text())
