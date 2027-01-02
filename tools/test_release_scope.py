import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from release_scope import decide, classify, only_version_bump, FORMULAS, TARGETED_TESTS

GRADLE = b'android {\n    versionCode = 177\n    versionName = "1.4.13"\n}\n'
NEXT = b'android {\n    versionCode = 178\n    versionName = "1.4.14"\n}\n'
FORMULA = sorted(FORMULAS)[0]
TEST = sorted(TARGETED_TESTS)[0]


class ReleaseScopeTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.old_cwd = os.getcwd()
        os.chdir(self.temp.name)
        self.git("init", "-q")
        self.git("config", "user.name", "scope test")
        self.git("config", "user.email", "scope@example.invalid")
        self.write("app/build.gradle.kts", GRADLE)
        for path in FORMULAS:
            self.write(path, b"formula old")
        self.write(TEST, b"test old")
        self.write("app/src/main/ui.kt", b"ui old")
        self.write("signing/sha256.txt", b"key old")
        self.write(".github/workflows/android.yml", b"workflow old")
        self.base = self.commit()
        self.git("tag", "v1.4.13")

    def tearDown(self):
        os.chdir(self.old_cwd)
        self.temp.cleanup()

    @staticmethod
    def git(*args):
        return subprocess.check_output(("git", *args), stderr=subprocess.DEVNULL).decode().strip()

    @staticmethod
    def write(name, text):
        path = Path(name)
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(text)

    def commit(self):
        self.git("add", "-A")
        self.git("commit", "-qm", "test revision")
        return self.git("rev-parse", "HEAD")

    def formula(self):
        self.write(FORMULA, b"formula new")
        self.write(TEST, b"test new")
        self.write("app/build.gradle.kts", NEXT)
        self.write("docs/releases/1.4.14.md", b"release notes")
        return self.commit()

    def test_formula_only_pr_and_release(self):
        head = self.formula()
        self.assertTrue(decide("pull_request", self.base, head)[0])
        self.assertTrue(decide("push", self.base, head, "v1.4.13")[0])

    def test_gradle_version_only(self):
        self.assertTrue(only_version_bump(GRADLE, NEXT))
        self.assertFalse(only_version_bump(GRADLE, NEXT + b"plugins {}"))
        self.assertFalse(only_version_bump(GRADLE, GRADLE))

    def test_other_game_ui_never_fast(self):
        head = self.formula()
        self.write("app/src/main/ui.kt", b"ui new")
        head = self.commit()
        self.assertFalse(decide("pull_request", self.base, head)[0])

    def test_signing_change_never_fast(self):
        self.formula()
        self.write("signing/sha256.txt", b"key new")
        head = self.commit()
        self.assertFalse(decide("push", self.base, head, "v1.4.13")[0])

    def test_framework_dependencies_never_fast(self):
        self.formula()
        self.write("app/build.gradle.kts", NEXT + b"dependencies { }")
        head = self.commit()
        self.assertFalse(decide("pull_request", self.base, head)[0])

    def test_unknown_test_never_fast(self):
        self.formula()
        self.write("app/src/test/java/new.kt", b"new test")
        head = self.commit()
        self.assertFalse(decide("pull_request", self.base, head)[0])

    def test_old_unreleased_app_change_never_fast(self):
        self.write("app/src/main/ui.kt", b"ui new")
        previous_main = self.commit()
        head = self.formula()
        self.assertTrue(classify(previous_main, head)[0])
        self.assertFalse(decide("push", previous_main, head, "v1.4.13")[0])

    def test_infrastructure_changes_full_on_own_event_but_not_next_formula(self):
        self.write(".github/workflows/android.yml", b"workflow new")
        infrastructure = self.commit()
        self.assertFalse(decide("pull_request", self.base, infrastructure)[0])
        head = self.formula()
        self.assertTrue(decide("push", infrastructure, head, "v1.4.13")[0])

    def test_no_formula_or_bad_base_or_manual_never_fast(self):
        self.write("README.md", b"docs")
        head = self.commit()
        self.assertFalse(decide("pull_request", self.base, head)[0])
        head = self.formula()
        self.assertFalse(decide("push", self.base, head, "")[0])
        self.assertFalse(decide("push", "0"*40, head, "v1.4.13")[0])
        self.assertFalse(decide("workflow_dispatch", self.base, head, "v1.4.13")[0])

    def test_formula_removal_never_fast(self):
        Path(FORMULA).unlink()
        self.write("app/build.gradle.kts", NEXT)
        head = self.commit()
        self.assertFalse(decide("pull_request", self.base, head)[0])


if __name__ == "__main__":
    unittest.main()
