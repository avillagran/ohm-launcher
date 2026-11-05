"""Synthetic archive safety tests; these do not claim Android guest execution."""
import io
import hashlib
import json
from pathlib import Path
import tarfile
import unittest

import build_arch_runtime as build
import prepare_arch_runtime as runtime


def archive(entries):
    output = io.BytesIO()
    with tarfile.open(fileobj=output, mode="w") as tar:
        for name, content, link in entries:
            item = tarfile.TarInfo(name)
            if link is not None:
                item.type = tarfile.SYMTYPE
                item.linkname = link
                tar.addfile(item)
            else:
                item.size = len(content)
                tar.addfile(item, io.BytesIO(content))
    return output.getvalue()


class ArchRuntimePreparationTest(unittest.TestCase):
    def test_source_unpacking_rejects_escaping_members(self):
        self.assertEqual("proot-5.1.107.96/src/cli", build.safe_member("proot-5.1.107.96/src/cli/"))
        for name in ("/etc/passwd", "../x", "a/../../x", "a//b", "", "a\\b"):
            with self.assertRaises(ValueError):
                build.safe_member(name)

    def test_every_package_has_a_version_pinned_source_recipe(self):
        self.assertEqual({row[0] for row in runtime.PACKAGES}, set(runtime.SOURCE_ARCHIVES))
        for item in runtime.SOURCE_ARCHIVES.values():
            self.assertRegex(item["sha256"], r"^[0-9a-f]{64}$")
            self.assertRegex(item["recipe_commit"], r"^[0-9a-f]{40}$")
            self.assertTrue(item["url"].startswith("https://"))

    def test_retained_recipe_and_license_hashes_match_the_repository_provenance(self):
        root = Path(__file__).resolve().parents[1]
        manifest = json.loads((root / "third_party/arch-runtime/provenance.json").read_text())
        paths = [item["path"] for item in manifest["files"]]
        self.assertEqual(len(paths), len(set(paths)))
        for item in manifest["files"]:
            self.assertEqual(item["sha256"], hashlib.sha256((root / item["path"]).read_bytes()).hexdigest())
        self.assertFalse(manifest["redistribution_review_complete"])
        # Built from the verified sources by tools/build_arch_runtime.py and packaged for arm64-v8a.
        self.assertTrue(manifest["binary_rebuild_reproduced"])
        self.assertTrue(manifest["apk_contains_arch_runtime"])
        packaged = manifest["packaged_binaries"]["libraries"]
        self.assertEqual({Path(item["path"]).name for item in packaged},
                         {"libproot.so", "libproot-loader.so", "libtalloc.so", "libandroid-shmem.so"})
        for item in packaged:
            self.assertEqual(item["sha256"], hashlib.sha256((root / item["path"]).read_bytes()).hexdigest())
            self.assertTrue(all(value >= 0x4000 for value in item["load_alignments"]))
        for path in manifest["apk_license_notices"]:
            self.assertTrue((root / path).is_file(), path)

    def test_exact_package_hash_is_required(self):
        content = b"synthetic Debian fixture"
        self.assertEqual(content, runtime.verified_bytes(content, runtime.sha256(content)))
        with self.assertRaises(ValueError):
            runtime.verified_bytes(content, "0" * 64)

    def test_fixed_payload_and_relative_talloc_alias(self):
        name = runtime.PREFIX + "lib/libtalloc.so.2"
        real = runtime.PREFIX + "lib/libtalloc.so.2.5.0"
        index = runtime.archive_index(archive([(name, b"", "libtalloc.so.2.5.0"), (real, b"fixture", None)]))
        self.assertEqual(b"fixture", runtime.resolve(index, name))

    def test_absolute_archive_member_is_rejected(self):
        with self.assertRaises(ValueError):
            runtime.archive_index(archive([("/outside", b"no", None)]))

    def test_parent_archive_member_is_rejected(self):
        with self.assertRaises(ValueError):
            runtime.archive_index(archive([("a/../outside", b"no", None)]))

    def test_selected_symlink_cannot_leave_package(self):
        name = runtime.PREFIX + "lib/libtalloc.so.2"
        for target in ["/outside", "../../outside"]:
            with self.assertRaises(ValueError):
                runtime.archive_index(archive([(name, b"", target)]))

    def test_duplicate_members_are_rejected(self):
        name = runtime.PREFIX + "bin/proot"
        with self.assertRaises(ValueError):
            runtime.archive_index(archive([(name, b"first", None), (name, b"second", None)]))

    def test_cyclic_alias_is_rejected(self):
        name = runtime.PREFIX + "lib/libtalloc.so.2"
        index = runtime.archive_index(archive([(name, b"", "libtalloc.so.2")]))
        with self.assertRaises(ValueError):
            runtime.resolve(index, name)

    def test_missing_payload_is_not_replaced_by_other_files(self):
        index = runtime.archive_index(archive([("unrelated", b"fixture", None)]))
        with self.assertRaises(KeyError):
            runtime.resolve(index, runtime.PREFIX + "bin/proot")

    def test_talloc_dependency_patch_preserves_binary_length(self):
        content = b"prefix\0libtalloc.so.2\0suffix"
        patched, count = runtime.patch_talloc(content)
        self.assertEqual(1, count)
        self.assertEqual(len(content), len(patched))
        self.assertIn(b"libtalloc.so\0\0\0", patched)
        self.assertNotIn(b"libtalloc.so.2\0", patched)


if __name__ == "__main__":
    unittest.main()
