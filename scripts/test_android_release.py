import re
import struct
import unittest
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

    def test_github_avatar_is_a_square_rgba_png(self):
        with (release.ROOT / "assets/brand/warped-meteor-github.png").open("rb") as avatar:
            header = avatar.read(26)
        self.assertEqual(header[12:16], b"IHDR")
        width, height, depth, color = struct.unpack(">IIBB", header[16:26])
        self.assertEqual(width, height)
        self.assertEqual((depth, color), (8, 6))

    def test_bilingual_readmes_link_real_images_and_all_apks(self):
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
            for abi in (*release.ABIS, "universal"):
                self.assertIn(f"_{abi}.apk", body)
            self.assertIn("SHA256SUMS", body)


if __name__ == "__main__":
    unittest.main()
