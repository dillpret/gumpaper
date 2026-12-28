"""Tests of the version check: `python3 -m unittest discover -s tools/version`."""
import pathlib, sys, unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import version as v

APP = ["app/src/main/kotlin/A.kt"]
NOTES = v.sections("# Title\n\nWords.\n\n## 0.2.2\n\n- Third\n\n## 0.2.1\n\n- Second\n\n## 0.2.0\n\n- First\n")


class Checking(unittest.TestCase):
    def ask(self, old, new, changed=APP, tags=(), notes=None):
        new = v.parse(new)
        return v.problems(old and v.parse(old), new, changed, {v.parse(t) for t in tags}, {new: "- Words"} if notes is None else notes)

    def test_a_changed_app_needs_a_higher_version(self):
        self.assertEqual(1, len(self.ask("0.2.0", "0.2.0")))
        self.assertEqual(1, len(self.ask("0.2.0", "0.2.0", ["ink/src/main/assets/fonts/A.ttf"])))

    def test_tests_checks_and_documents_do_not(self):
        self.assertEqual([], self.ask("0.2.0", "0.2.0", ["app/src/androidTest/kotlin/A.kt", "store/src/test/B.kt", "store/src/sample/C.kt",
                                                         "README.md", ".github/workflows/ci.yml", "app/build.gradle.kts", "dataset/src/main/D.kt"]))

    def test_exactly_one_step_up(self):
        for new in ("0.2.4", "0.3.0", "1.0.0"):
            self.assertEqual([], self.ask("0.2.3", new), new)
        for new in ("0.2.2", "0.2.5", "0.3.1", "0.4.0", "1.1.0", "0.1.0"):
            self.assertEqual(1, len(self.ask("0.2.3", new)), new)

    def test_a_published_version_is_never_used_again(self):
        self.assertEqual(1, len(self.ask("0.2.0", "0.2.1", tags=["0.2.1"])))

    def test_notes_are_needed(self):
        self.assertEqual(1, len(self.ask("0.2.0", "0.2.1", notes={})))
        self.assertEqual(1, len(self.ask("0.2.0", "0.2.1", notes={(0, 2, 1): ""})))

    def test_the_first_version(self):
        self.assertEqual([], self.ask(None, "0.2.0"))

    def test_only_plain_versions(self):
        for text in ("0.2", "v0.2.0", "0.02.0", "0.2.0-beta", ""):
            self.assertRaises(ValueError, v.parse, text)


class Publishing(unittest.TestCase):
    def test_only_above_every_published_version(self):
        self.assertIsNone(v.to_publish((0, 2, 1), {(0, 2, 0), (0, 2, 1)}, NOTES))
        self.assertIsNone(v.to_publish((0, 2, 1), {(0, 10, 0)}, NOTES))
        self.assertEqual("- Second", v.to_publish((0, 2, 1), {(0, 2, 0)}, NOTES))

    def test_a_skipped_version_brings_its_notes_along(self):
        self.assertEqual("## 0.2.2\n\n- Third\n\n## 0.2.1\n\n- Second", v.to_publish((0, 2, 2), {(0, 2, 0)}, NOTES))

    def test_never_without_notes(self):
        self.assertRaises(ValueError, v.to_publish, (0, 3, 0), set(), NOTES)


if __name__ == "__main__":
    unittest.main()
