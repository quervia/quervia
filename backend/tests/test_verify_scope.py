"""Which checks .claude/verify.sh runs for a diff, that it checks everything when it cannot tell, and its lock per checkout.

verify.sh runs in a scratch checkout. The tools it calls there (ruff, mypy, npm, the emulator) are stand-ins."""

import os
import shutil
import subprocess
import unittest
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import temporary
from test_device_plan import git
from test_hang_guard import executable

ROOT = Path(__file__).resolve().parents[2]
PASSING = "#!/bin/sh\nexit 0\n"
# A tool that is installed and finds something in the files it was given.
FINDING = '#!/bin/sh\n[ "$1" != --version ] || exit 0\necho "$@"\nexit 1\n'
# git whose command $BROKEN reports an error and ends with $CODE.
FAILING_GIT = """#!/usr/bin/env bash
case " $* " in *" $BROKEN "*) echo "error: broken" >&2; exit "$CODE" ;; esac
exec "$REAL_GIT" "$@"
"""
FAKE_LOCK = """#!/usr/bin/env bash
mktemp "$MARKS/run-XXXXXX"
sleep 4
"""


class Checkout:
    """A scratch checkout whose origin/main is its first commit."""

    def __init__(self, test: unittest.TestCase):
        self.folder = temporary.folder(test)
        self.bin = temporary.folder(test)
        self.marks = temporary.folder(test)
        git(self.folder, "init", "-q")
        (self.folder / ".gitignore").write_text(".claude/verify-out/\n__pycache__/\n")
        for name in (".claude/verify.sh", ".claude/shared.sh", "requirements-dev.txt", "backend/tests/parallel.py"):
            (self.folder / name).parent.mkdir(parents=True, exist_ok=True)
            shutil.copy(ROOT / name, self.folder / name)
        self.write("backend/tests/test_nothing.py", "import unittest\n")
        self.commit()
        git(self.folder, "update-ref", "refs/remotes/origin/main", "HEAD")
        # Tools that are ready, so that nothing is installed.
        self.out = self.folder / ".claude" / "verify-out"
        self.tools = self.out / "python-tools" / "bin"
        self.tools.mkdir(parents=True)
        shutil.copy(ROOT / "requirements-dev.txt", self.tools.parent)
        for name in ("ruff", "mypy", "shellcheck", "actionlint"):
            executable(self.tools / name, PASSING)
        executable(self.bin / "npm", PASSING)
        executable(self.bin / "docker", "#!/bin/sh\nexit 1\n")

    def write(self, name: str, text: str = "changed\n") -> None:
        path = self.folder / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)

    def commit(self) -> None:
        git(self.folder, "add", "-A", "-f", ":!.claude/verify-out")
        git(self.folder, "commit", "-q", "-m", "change")

    def verify(self, *arguments: str, **env: str) -> tuple[int, dict[str, str]]:
        """The exit code, and the state and detail of each check by its name."""
        # No Android SDK: neither in the environment nor in a home folder.
        base = {key: value for key, value in os.environ.items() if key not in ("ANDROID_HOME", "ANDROID_SDK_ROOT")}
        base |= {"HOME": str(self.bin), "PATH": f"{self.bin}{os.pathsep}{os.environ['PATH']}", "MARKS": str(self.marks)}
        base["REAL_GIT"] = shutil.which("git") or "git"
        command = [str(self.folder / ".claude" / "verify.sh"), *arguments]
        run = subprocess.run(command, env=base | env, capture_output=True, text=True, timeout=120)
        self.output = run.stdout + run.stderr
        lines = run.stdout.partition("=== verify.sh result")[2].splitlines()[1:]
        rows = [line.split(None, 2) for line in lines if len(line.split()) > 2]
        return run.returncode, {name: f"{state} {detail}" for state, name, detail in rows}

    def parts(self, **env: str) -> set[str]:
        """The parts that --scope auto checks: whatever the diff is not said to leave alone."""
        _, results = self.verify("--scope", "auto", "--stage", "rest,web", **env)
        named = {"backend": "backend", "android-build": "android"}
        found = {part for name, part in named.items() if "the diff does not touch" not in results[name]}
        return found | ({"web"} if "web-build" in results else set())


EVERYTHING = {"backend", "android", "web"}


class VerifyScopeTest(unittest.TestCase):
    def test_a_diff_starts_the_checks_of_the_files_it_touches(self) -> None:
        cases = {
            "README.md": set(),
            "backend/server.py": {"backend"},
            "tools/motis_fixtures.py": {"backend"},
            "app/prepare_glyphs.py": {"backend", "android"},
            "app/src/main/A.kt": {"android"},
            "app/src/main/Straße.kt": {"android"},
            "web/src/a.ts": {"web"},
            # The backend tests read these: the scripts they run, and the device tests they cut into shards.
            ".claude/hang-guard.sh": {"backend"},
            "scripts/publish-apk.sh": {"backend"},
            "web/tests/e2e.sh": {"backend", "web"},
            "app/src/androidTest/java/A.kt": {"backend", "android"},
            ".github/workflows/android.yml": EVERYTHING,
        }

        def parts(name: str) -> set[str]:
            checkout = Checkout(self)
            checkout.write(name)
            return checkout.parts()

        with ThreadPoolExecutor(8) as pool:
            for (name, expected), found in zip(cases.items(), pool.map(parts, cases)):
                with self.subTest(name):
                    self.assertEqual(found, expected)

    def test_a_long_list_with_an_early_match_still_starts_every_check(self) -> None:
        checkout = Checkout(self)
        for name in ("app/a.kt", "backend/a.py", "web/a.ts"):
            checkout.write(name)
        # Sorted after all of them; more than a pipe holds.
        for number in range(3000):
            checkout.write(f"zz/{number:04}-{'long' * 20}.txt", "")
        checkout.commit()
        self.assertEqual(checkout.parts(), EVERYTHING)

    def test_a_file_moved_out_of_a_part_still_starts_its_checks(self) -> None:
        checkout = Checkout(self)
        checkout.write("web/src/a.ts", "one\ntwo\nthree\n")
        checkout.commit()
        git(checkout.folder, "update-ref", "refs/remotes/origin/main", "HEAD")
        (checkout.folder / "docs").mkdir()
        git(checkout.folder, "mv", "web/src/a.ts", "docs/a.ts")
        self.assertEqual(checkout.parts(), {"web"})

    def test_without_an_answer_from_git_everything_is_checked_and_nothing_called_unchanged(self) -> None:
        checkout = Checkout(self)
        checkout.write("README.md")
        executable(checkout.bin / "git", FAILING_GIT)
        no_diff = {"BROKEN": "diff", "CODE": "128"}
        self.assertEqual(checkout.parts(**no_diff), EVERYTHING)
        _, results = checkout.verify("--stage", "rest", **no_diff)
        self.assertEqual(results["checks-unchanged"].split()[0], "FAIL")
        code, results = checkout.verify("--fast", **no_diff)
        self.assertEqual((code, results["fast"].split()[0]), (1, "FAIL"))

    def test_an_empty_diff_checks_everything(self) -> None:
        self.assertEqual(Checkout(self).parts(), EVERYTHING)

    def test_the_stages_share_what_a_run_without_stages_builds_at_once(self) -> None:
        checkout = Checkout(self)
        executable(checkout.folder / "gradlew", '#!/bin/sh\necho "$@" >> "$MARKS/gradle"\n')
        calls = checkout.marks / "gradle"
        style = ":app:ktlintCheck :app:detekt"
        at_once = f"--continue --configuration-cache {style} testDebugUnitTest"
        build = "assembleDebug assembleDebugAndroidTest"
        for arguments, check, before, tasks in (
            (("--stage", "android"), "android", "", at_once),
            (("--stage", "lint"), "lint", "", "lintDebug"),
            (("--stage", "rest"), "android-build", "", build),
            (("--stage", "android,lint"), "android", "", f"{at_once} lintDebug"),
            ((), "android", f"--console=plain {style}\n", f"testDebugUnitTest {build} lintDebug"),
        ):
            with self.subTest(arguments):
                _, results = checkout.verify(*arguments, ANDROID_HOME=str(checkout.marks))
                self.assertEqual("PASS", results[check].split()[0])
                self.assertEqual(f"{before}--console=plain {tasks}\n", calls.read_text())
                calls.unlink()

    def test_the_fast_stage_checks_python_outside_the_backend_and_shell(self) -> None:
        checkout = Checkout(self)
        for name in ("tools/motis_fixtures.py", "app/prepare_glyphs.py", ".github/ci/device-tests.py", "scripts/a.sh"):
            checkout.write(name, "x=1\n")
        # Each check is red once its tool finds something in the files it was given.
        for name in ("ruff", "shellcheck"):
            executable(checkout.tools / name, FINDING)
        _, results = checkout.verify("--fast")
        states = {name: results[name].split()[0] for name in ("fast-python-syntax", "fast-python-style", "fast-shell-style")}
        self.assertEqual(states, {"fast-python-syntax": "PASS", "fast-python-style": "FAIL", "fast-shell-style": "FAIL"})
        for name in ("tools/motis_fixtures.py", "app/prepare_glyphs.py", ".github/ci/device-tests.py"):
            self.assertIn(name, (checkout.out / "fast-python-style.log").read_text())
        self.assertIn("scripts/a.sh", (checkout.out / "fast-shell-style.log").read_text())


class ShellStyleTest(unittest.TestCase):
    def test_a_finding_of_either_linter_is_red_and_an_empty_list_of_scripts_too(self) -> None:
        for name in ("shellcheck", "actionlint"):
            with self.subTest(name):
                checkout = Checkout(self)
                executable(checkout.tools / name, FINDING)
                self.assertEqual(checkout.verify("--stage", "rest")[1]["shell-style"].split()[0], "FAIL")
        checkout = Checkout(self)
        self.assertEqual(checkout.verify("--stage", "rest")[1]["shell-style"].split()[0], "PASS")
        with (checkout.folder / ".gitignore").open("a") as ignore:
            ignore.write("*.sh\n")
        git(checkout.folder, "rm", "-q", "--cached", ".claude/*.sh")
        self.assertEqual(checkout.verify("--stage", "rest")[1]["shell-style"].split()[0], "FAIL")

    def test_a_script_is_checked_whatever_its_name_or_its_name_is_refused(self) -> None:
        checkout = Checkout(self)
        checkout.write("scripts/Ü b.sh")
        executable(checkout.tools / "shellcheck", FINDING)
        self.assertEqual(checkout.verify("--stage", "rest")[1]["shell-style"].split()[0], "FAIL")
        self.assertIn("scripts/Ü b.sh", (checkout.out / "shell-style.log").read_text())
        for name in ("scripts/a\nb.sh", 'scripts/"a".sh'):
            with self.subTest(name):
                checkout = Checkout(self)
                checkout.write(name)
                self.assertEqual(checkout.verify("--stage", "rest")[1]["shell-style"].split()[0], "FAIL")
                self.assertIn("rename", (checkout.out / "shell-style.log").read_text())

    def test_a_changed_file_whose_name_cannot_be_listed_starts_every_check(self) -> None:
        checkout = Checkout(self)
        checkout.write("tools/a\nb.py")
        self.assertEqual(checkout.parts(), EVERYTHING)
        self.assertEqual(checkout.verify("--fast")[1]["fast"].split()[0], "FAIL")
        self.assertIn("rename", checkout.output)


class ForbiddenContentTest(unittest.TestCase):
    """The checks "secrets" and "private-data": red on a match and when they could not search, without repeating what they found."""

    def setUp(self) -> None:
        self.checkout = Checkout(self)
        self.patterns = self.checkout.bin / "patterns.txt"
        self.patterns.write_text("hidden street [0-9]+\n")

    def states(self, **env: str) -> tuple[str, str]:
        _, results = self.checkout.verify("--fast", QUERVIA_PRIVATE_PATTERNS=str(self.patterns), **env)
        return results["secrets"].split()[0], results["private-data"].split()[0]

    def assert_not_shown(self, value: str) -> None:
        logs = [path.read_text() for path in self.checkout.out.glob("*.log")]
        self.assertNotIn(value.lower(), "\n".join([self.checkout.output, *logs]).lower())

    def test_nothing_found_is_green(self) -> None:
        # A file that is deleted but not committed yet is no error.
        (self.checkout.folder / "backend/tests/test_nothing.py").unlink()
        self.assertEqual(self.states(), ("PASS", "PASS"))

    def test_a_match_is_red_and_names_the_file_only(self) -> None:
        token = "ghp_" + "a1B2" * 9
        self.checkout.write("web/key.txt", token)
        self.checkout.write("docs/place.md", "at Hidden Street 12\n")
        self.assertEqual(self.states(), ("FAIL", "FAIL"))
        self.assertIn("web/key.txt", self.checkout.output)
        self.assertIn("docs/place.md", self.checkout.output)
        self.assert_not_shown(token)
        self.assert_not_shown("Hidden Street 12")

    def test_nothing_that_could_print_a_secret_runs_unless_the_search_found_none(self) -> None:
        # Every tool notes that it ran, and what it was started on could hold the secret.
        noted = '#!/bin/sh\necho "$0" >> "$MARKS/ran"\n'
        for tool in ("ruff", "mypy", "shellcheck", "actionlint"):
            executable(self.checkout.tools / tool, noted)
        for tool in ("npm", "adb"):
            executable(self.checkout.bin / tool, noted)
        executable(self.checkout.bin / "git", FAILING_GIT)
        ran = self.checkout.marks / "ran"
        every_stage = [("--fast",), ("--stage", "rest"), ("--stage", "web"), ("--stage", "android"), ("--stage", "lint"), ("--device",)]
        self.checkout.write("scripts/a.sh")
        for arguments in every_stage[:3]:
            self.checkout.verify(*arguments, BROKEN="none")
            self.assertTrue(ran.exists(), arguments)
            ran.unlink()
        could_not_search = {"BROKEN": "grep", "CODE": "128"}
        for env in (could_not_search, {"BROKEN": "none"}):
            for arguments in every_stage:
                with self.subTest(arguments=arguments, env=env):
                    code, results = self.checkout.verify(*arguments, **env)
                    self.assertFalse(ran.exists())
                    self.assertEqual((code, results["secrets"].split()[0], results["tools"].split()[0]), (1, "FAIL", "SKIP"))
            self.checkout.write("scripts/a.sh", "TOKEN=ghp_" + "a1B2" * 9)

    def test_a_match_in_a_commit_is_red_and_names_the_commit_only(self) -> None:
        self.patterns.write_text("test@example\n")
        self.checkout.write("README.md")
        self.checkout.commit()
        self.assertEqual(self.states(), ("PASS", "FAIL"))
        self.assertIn(git(self.checkout.folder, "rev-parse", "--short", "HEAD"), self.checkout.output.partition("===")[0])
        self.assert_not_shown("test@example")

    def test_a_search_that_failed_is_red(self) -> None:
        self.checkout.write("README.md")
        self.checkout.commit()
        executable(self.checkout.bin / "git", FAILING_GIT)
        # git grep ends with 1, as without a match, when it could not read a file.
        for broken, code, expected in (
            ("grep", "128", ("FAIL", "FAIL")),
            ("grep", "1", ("FAIL", "FAIL")),
            ("log", "128", ("PASS", "FAIL")),
        ):
            with self.subTest(broken=broken, code=code):
                self.assertEqual(self.states(BROKEN=broken, CODE=code), expected)

    def test_an_invalid_pattern_is_red_and_not_shown(self) -> None:
        self.patterns.write_text("hidden(street\n")
        self.assertEqual(self.states(), ("PASS", "FAIL"))
        self.assert_not_shown("hidden(street")

    def test_without_a_main_to_compare_with_nothing_is_called_unchanged(self) -> None:
        git(self.checkout.folder, "update-ref", "-d", "refs/remotes/origin/main")
        _, results = self.checkout.verify("--fast", QUERVIA_PRIVATE_PATTERNS=str(self.patterns))
        self.assertEqual(results["fast"].split()[0], "SKIP")
        self.assertEqual(results["private-data-commits"].split()[0], "SKIP")


class RunLockTest(unittest.TestCase):
    def test_only_one_of_two_runs_starts_whatever_an_older_copy_left_behind(self) -> None:
        checkout = Checkout(self)
        (checkout.out / "verify.lock").mkdir()
        executable(checkout.folder / ".claude" / "emulator-lock.sh", FAKE_LOCK)
        env = {"VERIFY_IF_BUSY": "skip", "ANDROID_HOME": str(checkout.bin)}
        with ThreadPoolExecutor(2) as pool:
            codes = list(pool.map(lambda _: checkout.verify("--device", "--device-only", **env)[0], range(2)))
        self.assertEqual(len(list(checkout.marks.glob("run-*"))), 1)
        # The run without test results is red; the other one never started.
        self.assertEqual(sorted(codes), [1, 75])

    def test_a_folder_that_cannot_be_written_to_ends_the_run_at_once(self) -> None:
        checkout = Checkout(self)
        checkout.out.chmod(0o500)
        self.addCleanup(checkout.out.chmod, 0o700)
        code, results = checkout.verify("--fast", VERIFY_LOCK_WAIT="30")
        self.assertEqual((code, results), (2, {}))
        self.assertIn("cannot lock", checkout.output)


if __name__ == "__main__":
    unittest.main()
