import re
import struct
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

import android_release as release


class AndroidReleaseTest(unittest.TestCase):
    def test_invalid_tags_fail_before_building(self):
        for tag in ("v0.0", "v0.1-rc1", "v1.0+debug", "v1.2.03", "v1.1000", "v1.2\n", "v3000.1"):
            with self.subTest(tag=tag), self.assertRaises(ValueError):
                release.resolve(tag)

    def test_version_codes_are_monotonic(self):
        codes = [release.number(t) for t in ("v0.1", "v0.1.1", "v0.1.999", "v0.2", "v1.0")]
        self.assertEqual(codes, sorted(set(codes)))
        current = release.resolve(None)
        for prefix in ("", "v", "android-v"):
            self.assertEqual(release.resolve(prefix + current["version"]), current)
        self.assertGreater(current["code"], 108)

    @patch("android_release.git")
    def test_first_release_lists_only_the_selected_range(self, git):
        git.side_effect = ["v0.1", "a" * 40 + " fix(vpn): recover sessions"]
        body = release.release_notes("0.1", "b" * 40, "")
        self.assertIn(release.FIRST_BASE + "..HEAD", git.call_args.args)
        self.assertEqual(body.count("## English"), 1)
        self.assertEqual(body.count("## Русский"), 1)
        self.assertEqual(body.count("## Commits / Коммиты"), 1)
        self.assertIn("/commit/" + "a" * 40, body)

    @patch("android_release.git")
    def test_prepared_notes_override_the_tag_body_and_keep_the_commit_list(self, git):
        git.side_effect = ["v0.1\nv0.2\nv0.3", "c" * 40 + " feat(android): update presets"]
        prepared = (release.ROOT / "docs/releases/0.3.md").read_text("utf-8").strip()
        body = release.release_notes("0.3", "a" * 40, "tag body")
        self.assertIn("v0.2..HEAD", git.call_args.args)
        self.assertIn(prepared, body)
        self.assertNotIn("tag body", body)
        self.assertEqual(body.count("## Commits / Коммиты"), 1)

    @patch("android_release.git")
    def test_later_releases_keep_author_notes_without_duplicate_headings(self, git):
        git.side_effect = ["v0.1\nv0.2\nv0.10\nv1.0", "c" * 40 + " fix(vpn): test"]
        supplied = "Upstream core / Версия ядра: initial\n\nTest\n\n## Commits / Коммиты\nold"
        body = release.release_notes("0.11", "b" * 40, supplied)
        self.assertIn("v0.10..HEAD", git.call_args.args)
        self.assertIn("\n\nTest\n\n", body)
        self.assertNotIn("initial", body)
        self.assertNotIn("old", body)
        self.assertEqual(body.count("## Commits / Коммиты"), 1)

    @patch("android_release.git")
    def test_release_without_description_can_still_attach_apks(self, git):
        git.side_effect = ["android-v0.2", "d" * 40 + " fix(android): refresh profiles"]
        body = release.release_notes("1.234.567", "a" * 40, "")
        self.assertIn("android-v0.2..HEAD", git.call_args.args)
        self.assertIn("/commit/" + "d" * 40, body)

    @patch("android_release.subprocess.check_output")
    @patch("android_release.git")
    def test_both_lists_come_from_one_revision_and_match_the_apk(self, git, fetch):
        revision = "a" * 40
        git.side_effect = ["100644 blob abc", "20", "100644 blob def", "30"]
        snapshot = [b"<b 0xab>\n<b 0xcd>\n", b"a.test\r\nb.test\r\n"]
        fetch.side_effect = snapshot
        with tempfile.TemporaryDirectory() as folder:
            resources = Path(folder)
            release.embed_presets(revision, resources)
            for call, name in zip(fetch.call_args_list, release.PRESETS, strict=True):
                self.assertEqual(call.args[0][-1], revision + ":" + name)
            apk = resources / "example.apk"
            with zipfile.ZipFile(apk, "w") as archive:
                for name, data in zip(release.PRESETS, snapshot, strict=True):
                    archive.writestr("warped-" + name, data)
            release.check_presets(apk, resources)
            (resources / "warped-domains.txt").write_bytes(b"other.test\nnew.test\n")
            with self.assertRaises(ValueError):
                release.check_presets(apk, resources)

    @patch("android_release.subprocess.check_output", return_value=b"a\nb\n")
    @patch("android_release.git", side_effect=["100644 blob abc", "4", "120000 blob bad"])
    def test_invalid_snapshot_does_not_replace_either_file(self, git, fetch):
        with tempfile.TemporaryDirectory() as folder:
            dest = Path(folder)
            with self.assertRaises(ValueError):
                release.embed_presets("b" * 40, dest)
            self.assertFalse(list(dest.iterdir()))

    def test_github_avatar_is_a_square_rgba_png(self):
        with (release.ROOT / "assets/brand/warped-meteor-github.png").open("rb") as avatar:
            header = avatar.read(26)
        self.assertEqual(header[12:16], b"IHDR")
        width, height, depth, color = struct.unpack(">IIBB", header[16:26])
        self.assertEqual(width, height)
        self.assertEqual((depth, color), (8, 6))

    def test_bilingual_readmes_link_real_images_and_latest_release(self):
        for file, locale in (("README.md", "ru"), ("README_EN.md", "en")):
            body = (release.ROOT / file).read_text("utf-8")
            paths = set(re.findall(r'(?:src|srcset)="([^"]+\.png)"', body))
            self.assertIn("assets/brand/warped-meteor-github.png", paths)
            for path in paths:
                with (release.ROOT / path).open("rb") as image:
                    self.assertEqual(image.read(8), b"\x89PNG\r\n\x1a\n")
            for theme in ("light", "dark"):
                self.assertGreaterEqual(sum(p.startswith(f"docs/screenshots/{locale}/{theme}/")
                                            for p in paths), 6)
            section = "Установка" if locale == "ru" else "Installation"
            install = body.split(f"## {section}\n", 1)[1].split("\n## ", 1)[0]
            self.assertIn(f"]({release.REPO}/releases/latest)", install)
            self.assertNotRegex(body, r"/releases/(?:tag|download)/")
            rows = re.findall(r"^\| `([a-z0-9_-]+)` \| [^|\n]+ \|$", install, re.M)
            self.assertCountEqual(rows, (*release.ABIS, "universal"))


if __name__ == "__main__":
    unittest.main()
