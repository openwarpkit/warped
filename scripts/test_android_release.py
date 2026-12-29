import unittest
from unittest.mock import patch

import android_release as release


class AndroidReleaseTest(unittest.TestCase):
    def test_invalid_tags_fail_before_building(self):
        for tag in ("v0.0", "v0.1-rc1", "v1.0+debug", "v1.2.03", "v1.1000", "0.1", "v1.2\n", "v3000.1"):
            with self.subTest(tag=tag), self.assertRaises(ValueError):
                release.resolve(tag)

    def test_version_codes_are_monotonic(self):
        codes = [release.number(t) for t in ("v0.1", "v0.1.1", "v0.1.999", "v0.2", "v1.0")]
        self.assertEqual(codes, sorted(set(codes)))
        current = release.resolve(None)
        self.assertEqual(release.resolve("v" + current["version"]), current)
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


if __name__ == "__main__":
    unittest.main()
