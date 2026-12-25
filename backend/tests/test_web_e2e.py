"""When web/tests/e2e.sh starts the browser tests: only against a proxy that answers, in the image that production runs."""

import os
import re
import shutil
import subprocess
import unittest
from pathlib import Path

import temporary
from test_hang_guard import executable

ROOT = Path(__file__).resolve().parents[2]
FILES = ("web/tests/e2e.sh", "web/tests/compose.e2e.yaml", "backend/compose.proxy.yaml")

FAKE_DOCKER = """#!/usr/bin/env bash
echo "docker $*" >> "$CALLS"
case "$*" in
  *hash-password*) echo hash ;;
  *" port proxy 443") echo 0.0.0.0:4443 ;;
  *" logs"*) echo "log of the proxy" ;;
esac
"""
FAKE_CURL = """#!/usr/bin/env bash
echo "curl $*" >> "$CALLS"
[ -z "$SILENT" ] || [[ "$*" != *"https://$SILENT:"* ]] || { echo "curl: (7) refused" >&2; exit 7; }
"""


class WebE2eTest(unittest.TestCase):
    def run_script(self, silent: str = "", change: tuple[str, str] = ("", "")) -> tuple[int, str, list[str]]:
        """Runs the script while the host SILENT does not answer; returns its exit code, its output and the calls it made."""
        folder = temporary.folder(self)
        for name in FILES:
            (folder / name).parent.mkdir(parents=True, exist_ok=True)
            shutil.copy(ROOT / name, folder / name)
        proxy = folder / "backend/compose.proxy.yaml"
        proxy.write_text(proxy.read_text().replace(*change) if change[0] else proxy.read_text())
        (folder / "web/dist").mkdir()
        (folder / "web/dist/index.html").write_text("")
        tools = folder / "bin"
        tools.mkdir()
        executable(tools / "docker", FAKE_DOCKER)
        executable(tools / "curl", FAKE_CURL)
        executable(tools / "npx", '#!/bin/sh\necho "npx $*" >> "$CALLS"\n')
        executable(tools / "sleep", "#!/bin/sh\n")
        calls = folder / "calls"
        calls.write_text("")
        env = os.environ | {"PATH": f"{tools}{os.pathsep}{os.environ['PATH']}", "CALLS": str(calls), "SILENT": silent}
        env |= {"E2E_HTTP_PORT": "0", "E2E_HTTPS_PORT": "0"}
        run = subprocess.run([str(folder / "web/tests/e2e.sh")], env=env, capture_output=True, text=True, timeout=60)
        return run.returncode, run.stdout + run.stderr, calls.read_text().splitlines()

    def test_the_browser_tests_start_once_both_sites_answer(self) -> None:
        code, _, calls = self.run_script()
        self.assertEqual(code, 0)
        browser = next(number for number, call in enumerate(calls) if call.startswith("npx playwright test"))
        for host in ("api.localhost", "web.localhost"):
            self.assertTrue([call for call in calls[:browser] if f"https://{host}:4443" in call])
        self.assertTrue([call for call in calls[browser:] if " down " in call])

    def test_a_proxy_that_never_answers_ends_red_with_its_log_and_without_browser_tests(self) -> None:
        for host in ("api.localhost", "web.localhost"):
            with self.subTest(host):
                code, output, calls = self.run_script(silent=host)
                self.assertEqual(code, 1)
                self.assertIn(f"https://{host}:4443", output)
                self.assertIn("refused", output)
                self.assertIn("log of the proxy", output)
                self.assertFalse([call for call in calls if call.startswith("npx")])

    def test_the_image_is_the_one_of_the_production_proxy(self) -> None:
        image = re.search(r"image: (\S+)", (ROOT / "backend/compose.proxy.yaml").read_text())
        assert image
        _, _, calls = self.run_script(change=(image[1], "caddy:9-test@sha256:0"))
        self.assertIn("docker run --rm caddy:9-test@sha256:0 caddy hash-password", calls[0])
        self.assertNotIn("sha256:", (ROOT / "web/tests/compose.e2e.yaml").read_text())

    def test_without_an_image_it_ends_red_and_starts_nothing(self) -> None:
        code, _, calls = self.run_script(change=("image:", "picture:"))
        self.assertEqual((code, calls), (1, []))


if __name__ == "__main__":
    unittest.main()
