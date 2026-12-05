import hashlib
import io
import json
import sys
import tarfile
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import install_apk


def release(version: str, content: bytes, **changes) -> dict[str, bytes]:
    """The three files scripts/release-apk.sh leaves in dist/, as scripts/publish-apk.sh packs them."""
    file = f"quervia-{version}.apk"
    digest = hashlib.sha256(content).hexdigest()
    latest = {
        "version": version,
        "versionCode": 3,
        "date": "2026-11-28",
        "file": file,
        "bytes": len(content),
        "sha256": digest,
        "commit": "abc1234",
        "changes": "Neu",
    } | changes
    return {file: content, f"{file}.sha256": f"{digest}  {file}\n".encode(), "latest.json": json.dumps(latest).encode()}


def archive(files: dict[str, bytes], extra=None) -> io.BytesIO:
    buffer = io.BytesIO()
    with tarfile.open(fileobj=buffer, mode="w") as tar:
        for name, content in files.items():
            info = tarfile.TarInfo(name)
            info.size = len(content)
            tar.addfile(info, io.BytesIO(content))
        if extra:
            extra(tar)
    buffer.seek(0)
    return buffer


class InstallApkTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(tempfile.mkdtemp())
        self.downloads = self.root / "downloads"
        patch = mock.patch.object(install_apk, "DOWNLOADS", self.downloads)
        patch.start()
        self.addCleanup(patch.stop)

    def published(self) -> list[str]:
        return sorted(path.name for path in self.downloads.iterdir())

    def test_installs_the_three_files_readable_for_the_proxy(self):
        result = install_apk.install(archive(release("0.1.1", b"PK apk")))
        self.assertEqual(result["file"], "quervia-0.1.1.apk")
        self.assertEqual(self.published(), ["latest.json", "quervia-0.1.1.apk", "quervia-0.1.1.apk.sha256"])
        self.assertEqual((self.downloads / "quervia-0.1.1.apk").read_bytes(), b"PK apk")
        self.assertEqual(json.loads((self.downloads / "latest.json").read_text())["version"], "0.1.1")
        for path in self.downloads.iterdir():
            self.assertEqual(path.stat().st_mode & 0o777, 0o644, path.name)
        self.assertEqual(self.downloads.stat().st_mode & 0o777, 0o755)

    def test_keeps_the_previous_apk_and_removes_older_ones(self):
        for version in ("0.1.1", "0.1.2", "0.1.3"):
            install_apk.install(archive(release(version, f"apk {version}".encode())))
        self.assertEqual(
            self.published(),
            ["latest.json", "quervia-0.1.2.apk", "quervia-0.1.2.apk.sha256", "quervia-0.1.3.apk", "quervia-0.1.3.apk.sha256"],
        )
        # The same version again keeps it and its predecessor's files are no longer needed.
        install_apk.install(archive(release("0.1.3", b"apk 0.1.3")))
        self.assertEqual(self.published(), ["latest.json", "quervia-0.1.3.apk", "quervia-0.1.3.apk.sha256"])

    def assertRefused(self, stream, message):
        install_apk.install(archive(release("0.1.1", b"old")))
        before = {path.name: path.read_bytes() for path in self.downloads.iterdir()}
        with self.assertRaisesRegex(install_apk.Refused, message):
            install_apk.install(stream)
        # Nothing published changed, and no unfinished upload is left behind.
        self.assertEqual({path.name: path.read_bytes() for path in self.downloads.iterdir()}, before)

    def test_refuses_a_file_that_does_not_match_its_checksum(self):
        files = release("0.1.2", b"good")
        files["quervia-0.1.2.apk"] = b"tampered"
        self.assertRefused(archive(files), "passt nicht zu")

    def test_refuses_a_latest_json_with_another_checksum_or_size(self):
        self.assertRefused(archive(release("0.1.2", b"good", sha256="0" * 64)), "andere SHA-256")
        self.assertRefused(archive(release("0.1.2", b"good", bytes=1)), "andere Größe")

    def test_refuses_a_latest_json_that_points_elsewhere(self):
        self.assertRefused(archive(release("0.1.2", b"good", file="../index.html")), "keine passende APK")
        self.assertRefused(archive(release("0.1.2", b"good", file="quervia-0.1.1.apk")), "keine passende APK")

    def test_refuses_anything_else_in_the_archive(self):
        files = release("0.1.2", b"good")
        self.assertRefused(archive(files | {"._quervia-0.1.2.apk": b"mac"}), "unerwarteter Eintrag")
        self.assertRefused(archive(files | {"../escape.apk": b"x"}), "unerwarteter Eintrag")

        def link(tar):
            info = tarfile.TarInfo("quervia-9.apk")
            info.type = tarfile.SYMTYPE
            info.linkname = "/etc/passwd"
            tar.addfile(info)

        self.assertRefused(archive(files, link), "unerwarteter Eintrag")
        self.assertFalse((self.root / "escape.apk").exists())

    def test_refuses_an_archive_without_the_apk(self):
        files = release("0.1.2", b"good")
        del files["quervia-0.1.2.apk"]
        self.assertRefused(archive(files), "fehlt im Archiv")


if __name__ == "__main__":
    unittest.main()
