"""Tests build-release.py end to end with small fabricated vendor inputs (no real Java, PostgreSQL or WinSW).

Run from the repository root:  python3 -m unittest discover -s deploy/windows/installer -p "test_*.py"
"""

import argparse
import contextlib
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import shutil
import stat
import struct
import sys
import tempfile
import unittest
from unittest import mock
import zipfile

HERE = Path(__file__).absolute().parent
_spec = importlib.util.spec_from_file_location("build_release", HERE / "build-release.py")
builder = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(builder)

X64 = 0x8664
I386 = 0x014C
ARM64 = 0xAA64
PE32 = 0x010B
PE32_PLUS = 0x020B
WEB_PREFIX = "BOOT-INF/classes/packaged-web/"
BOOT_MANIFEST = (
    b"Manifest-Version: 1.0\r\n"
    b"Main-Class: org.springframework.boot.loader.launch.JarLauncher\r\n"
    b"Start-Class: lk.dexlanka.erp.ErpApplication\r\n\r\n"
)


def pe_image(machine=X64, magic=PE32_PLUS, body=b"fake vendor binary"):
    """A minimal DOS stub + PE signature + COFF header + optional-header magic, as the builder reads them."""
    dos = bytearray(b"MZ" + b"\0" * 62)
    struct.pack_into("<I", dos, 60, 64)
    coff = struct.pack("<HHIIIHH", machine, 1, 0, 0, 0, 240, 0x22)
    return bytes(dos) + b"PE\0\0" + coff + struct.pack("<H", magic) + b"\0" * 64 + body


def java_entries(root="jdk-21.0.5+11/", java_exe=None):
    return {
        root + "release": b'IMPLEMENTOR="Fake"\nJAVA_VERSION="21.0.5"\n',
        root + "bin/java.exe": java_exe if java_exe is not None else pe_image(body=b"java"),
        root + "bin/server/jvm.dll": pe_image(body=b"jvm"),
        root + "lib/modules": b"fake jimage",
        root + "legal/java.base/LICENSE": b"license",
    }


def postgres_entries(root="pgsql/", version_num="170002"):
    entries = {name: pe_image(body=name.encode()) for name in (root + b for b in builder.POSTGRES_BINARIES)}
    entries.update({
        root + "include/pg_config.h": f"#define PG_MAJORVERSION \"17\"\n#define PG_VERSION_NUM {version_num}\n".encode(),
        root + "lib/plpgsql.dll": pe_image(body=b"plpgsql"),
        root + "share/postgres.bki": b"# fake bki",
        root + "share/extension/plpgsql.control": b"comment = 'PL/pgSQL'",
        root + "share/timezone/Asia/Colombo": b"TZif",
    })
    return entries


def jar_entries(index=True, script="assets/index-AbCd_123.js", manifest=BOOT_MANIFEST):
    entries = {
        "META-INF/MANIFEST.MF": manifest,
        "BOOT-INF/classes/application.yml": b"app: {}\n",
        WEB_PREFIX + "favicon.svg": b"<svg/>",
        WEB_PREFIX + "assets/index-AbCd_123.css": b"body{}",
    }
    if index:
        entries[WEB_PREFIX + "index.html"] = b'<!doctype html><div id="root"></div>'
    if script:
        entries[WEB_PREFIX + script] = b"console.log('packaged')"
    return entries


def write_zip(path, entries, *, link=None):
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, data in entries.items():
            archive.writestr(name, data)
        if link:
            info = zipfile.ZipInfo(link)
            info.external_attr = (stat.S_IFLNK | 0o777) << 16
            archive.writestr(info, "../../outside")
    return path


def sha256(path):
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


class BuildReleaseTest(unittest.TestCase):
    def setUp(self):
        # realpath: macOS's /var and /tmp are symbolic links, which the builder rightly refuses.
        self.root = Path(os.path.realpath(tempfile.mkdtemp(prefix="dexlanka-release-test-")))
        self.addCleanup(shutil.rmtree, self.root, ignore_errors=True)
        self.inputs = self.root / "inputs"
        self.inputs.mkdir()
        self.releases = self.root / "releases"
        self.releases.mkdir()
        self.java_zip = write_zip(self.inputs / "java21.zip", java_entries())
        self.postgres_zip = write_zip(self.inputs / "postgres17.zip", postgres_entries())
        self.winsw = self.inputs / "WinSW-x64.exe"
        self.winsw.write_bytes(pe_image(body=b"winsw"))
        self.jar = write_zip(self.inputs / "erp-api-0.1.0.jar", jar_entries())

    def args(self, **overrides):
        values = {
            "app_jar": self.jar,
            "java_zip": self.java_zip,
            "java_sha256": sha256(self.java_zip),
            "postgres_zip": self.postgres_zip,
            "postgres_sha256": sha256(self.postgres_zip),
            "winsw_exe": self.winsw,
            "winsw_sha256": sha256(self.winsw),
            "version": "0.1.0",
            "output_dir": self.releases / "DexLanka-ERP-0.1.0",
            "iscc": None,
            "sign_command": None,
        }
        values.update(overrides)
        return argparse.Namespace(**values)

    def assertRejected(self, error, text, **overrides):
        args = self.args(**overrides)
        with self.assertRaisesRegex(error, text):
            builder.build_release(args)
        self.assertFalse(os.path.lexists(args.output_dir), "a failed build must not leave a release directory")
        self.assertEqual([p.name for p in self.releases.iterdir() if p.name.startswith(".dexlanka-build-")], [],
                         "a failed build must remove its scratch directory")

    @unittest.skipUnless(os.environ.get("DEXLANKA_TEST_ISCC"), "requires an installed Windows Inno Setup compiler")
    def test_real_inno_compiler_packs_the_wizard_with_fixture_files(self):
        compiler = Path(os.environ["DEXLANKA_TEST_ISCC"])
        release = builder.build_release(self.args(iscc=compiler))
        installer = release / "DexLanka-ERP-0.1.0-x64.exe"
        with installer.open("rb") as executable:
            self.assertEqual(executable.read(2), b"MZ")

    # ------------------------------------------------------------------------------------------------ success

    def test_stages_payload_with_allowlisted_scripts_and_manifest(self):
        output = builder.build_release(self.args())
        payload = output / "payload"
        self.assertEqual(sorted(p.name for p in output.iterdir()), ["payload"])
        self.assertEqual(sorted(p.name for p in payload.iterdir()),
                         ["app", "bundle-manifest.json", "pgsql", "runtime", "scripts", "service"])
        self.assertEqual((payload / "app/erp-api.jar").read_bytes(), self.jar.read_bytes())
        self.assertEqual((payload / "service/dexlanka-api.exe").read_bytes(), self.winsw.read_bytes())

        # The vendor distribution folder is stripped; every file arrives byte for byte.
        for prefix, entries in (("runtime", java_entries()), ("pgsql", postgres_entries())):
            staged = sorted(p.relative_to(payload / prefix).as_posix() for p in (payload / prefix).rglob("*") if p.is_file())
            self.assertEqual(staged, sorted(name.split("/", 1)[1] for name in entries))
            for name, data in entries.items():
                self.assertEqual((payload / prefix / name.split("/", 1)[1]).read_bytes(), data, name)

        scripts = sorted(p.relative_to(payload / "scripts").as_posix() for p in (payload / "scripts").rglob("*") if p.is_file())
        self.assertEqual(scripts, sorted(builder.SERVER_SCRIPTS))
        for name in builder.SERVER_SCRIPTS:
            self.assertEqual((payload / "scripts" / name).read_bytes(), (builder.DEPLOY_DIR / name).read_bytes(), name)
        self.assertFalse(any(name.endswith(".py") or name.endswith(".iss") for name in scripts))

        manifest = json.loads((payload / "bundle-manifest.json").read_text(encoding="utf-8"))
        self.assertEqual(manifest["formatVersion"], 1)
        self.assertEqual(manifest["releaseVersion"], "0.1.0")
        listed = [entry["path"] for entry in manifest["files"]]
        self.assertEqual(listed, sorted(listed))
        on_disk = sorted(p.relative_to(payload).as_posix() for p in payload.rglob("*") if p.is_file())
        self.assertEqual(sorted(listed + ["bundle-manifest.json"]), on_disk)
        for entry in manifest["files"]:
            data = (payload / entry["path"]).read_bytes()
            self.assertEqual(entry["size"], len(data), entry["path"])
            self.assertEqual(entry["sha256"], hashlib.sha256(data).hexdigest(), entry["path"])
        self.assertEqual([p.name for p in self.releases.iterdir()], ["DexLanka-ERP-0.1.0"])

    def test_accepts_zips_that_start_at_the_distribution_root(self):
        java_zip = write_zip(self.inputs / "flat-java.zip", java_entries(root=""))
        output = builder.build_release(self.args(java_zip=java_zip, java_sha256=sha256(java_zip)))
        self.assertTrue((output / "payload/runtime/bin/java.exe").is_file())

    # ------------------------------------------------------------------------------------------------ inputs

    def test_rejects_wrong_checksums(self):
        wrong = "0" * 64
        self.assertRejected(ValueError, "SHA-256 mismatch for java21.zip", java_sha256=wrong)
        self.assertRejected(ValueError, "SHA-256 mismatch for postgres17.zip", postgres_sha256=wrong)
        self.assertRejected(ValueError, "SHA-256 mismatch for WinSW-x64.exe", winsw_sha256=wrong)

    def test_rejects_an_existing_output_directory(self):
        existing = self.releases / "existing"
        existing.mkdir()
        with self.assertRaisesRegex(FileExistsError, "already exists"):
            builder.build_release(self.args(output_dir=existing))
        self.assertEqual(list(existing.iterdir()), [])
        dangling = self.releases / "dangling"
        dangling.symlink_to(self.root / "missing")
        with self.assertRaisesRegex(FileExistsError, "already exists"):
            builder.build_release(self.args(output_dir=dangling))

    def test_rejects_symbolic_links(self):
        link = self.inputs / "linked.zip"
        link.symlink_to(self.java_zip)
        self.assertRejected(ValueError, "Symbolic link", java_zip=link)
        linked_dir = self.root / "linked-inputs"
        linked_dir.symlink_to(self.inputs, target_is_directory=True)
        self.assertRejected(ValueError, "Symbolic link", winsw_exe=linked_dir / self.winsw.name)
        linked_parent = self.root / "linked-releases"
        linked_parent.symlink_to(self.releases, target_is_directory=True)
        with self.assertRaisesRegex(ValueError, "Symbolic link"):
            builder.build_release(self.args(output_dir=linked_parent / "out"))
        self.assertEqual(list(self.releases.iterdir()), [])

    def test_rejects_non_regular_inputs_and_missing_parents(self):
        self.assertRejected(ValueError, "Unexpected file type", app_jar=self.inputs)
        with self.assertRaises(FileNotFoundError):
            builder.build_release(self.args(output_dir=self.root / "missing" / "out"))

    # ------------------------------------------------------------------------------------------------ archives

    def postgres_with(self, extra=None, *, link=None, name="bad.zip"):
        entries = postgres_entries()
        entries.update(extra or {})
        path = write_zip(self.inputs / name, entries, link=link)
        return {"postgres_zip": path, "postgres_sha256": sha256(path)}

    def test_rejects_traversal_absolute_and_windows_special_paths(self):
        for index, entry in enumerate((
            "pgsql/../evil.dll",
            "../evil.dll",
            "/evil.dll",
            "pgsql//evil.dll",
            "C:/evil.dll",
            "pgsql/share/..\\..\\evil.dll",
            "pgsql/bin/evil.dll:stream",
            "pgsql/bin/NUL.txt",
            "pgsql/bin/com1",
            "pgsql/bin/trailing.",
            "pgsql/bin/trailing ",
            "pgsql/PROGRA~1/evil.dll",
        )):
            with self.subTest(entry=entry):
                self.assertRejected(ValueError, "Unsafe ZIP path",
                                    **self.postgres_with({entry: b"x"}, name=f"unsafe-{index}.zip"))

    def test_rejects_links_collisions_and_files_outside_the_distribution(self):
        self.assertRejected(ValueError, "link or special file",
                            **self.postgres_with(link="pgsql/share/link", name="link.zip"))
        self.assertRejected(ValueError, "Colliding ZIP paths",
                            **self.postgres_with({"pgsql/SHARE/postgres.bki": b"x"}, name="case.zip"))
        self.assertRejected(ValueError, "Colliding ZIP paths",
                            **self.postgres_with({"pgsql/lib/plpgsql.dll/inner": b"x"}, name="file-dir.zip"))
        self.assertRejected(ValueError, "outside the vendor distribution root",
                            **self.postgres_with({"README.txt": b"x"}, name="outside.zip"))
        two_roots = postgres_entries()
        two_roots.update(postgres_entries(root="other/"))
        path = write_zip(self.inputs / "two-roots.zip", two_roots)
        self.assertRejected(ValueError, "Expected one distribution root", postgres_zip=path, postgres_sha256=sha256(path))

    def test_rejects_repeated_entries(self):
        path = self.inputs / "repeated.zip"
        with zipfile.ZipFile(path, "w") as archive, warnings_ignored():
            for name, data in postgres_entries().items():
                archive.writestr(name, data)
            archive.writestr("pgsql/share/postgres.bki", b"second copy")
        self.assertRejected(ValueError, "repeated ZIP entry", postgres_zip=path, postgres_sha256=sha256(path))

    def test_rejects_an_oversized_archive_before_extracting(self):
        with mock.patch.object(builder, "MAX_ZIP_BYTES", 64):
            self.assertRejected(ValueError, "exceeds 8 GiB")

    def test_rejects_a_corrupt_zip(self):
        path = self.inputs / "corrupt.zip"
        path.write_bytes(b"PK\x03\x04 not really a zip")
        self.assertRejected(zipfile.BadZipFile, "", java_zip=path, java_sha256=sha256(path))

    # ------------------------------------------------------------------------------------------------ binaries

    def test_rejects_binaries_that_are_not_windows_x64(self):
        cases = {
            "x86": pe_image(machine=I386, magic=PE32),
            "arm64": pe_image(machine=ARM64),
            "pe32 header": pe_image(magic=PE32),
            "elf": b"\x7fELF" + b"\0" * 200,
            "truncated": b"MZ",
            "bad offset": b"MZ" + b"\0" * 58 + struct.pack("<I", 10) + b"PE\0\0" + b"\0" * 40,
        }
        for label, image in cases.items():
            with self.subTest(binary=label):
                winsw = self.inputs / f"winsw-{label}.exe"
                winsw.write_bytes(image)
                self.assertRejected(ValueError, "Windows x64 PE", winsw_exe=winsw, winsw_sha256=sha256(winsw))
                java_zip = write_zip(self.inputs / f"java-{label}.zip", java_entries(java_exe=image))
                self.assertRejected(ValueError, "Windows x64 PE", java_zip=java_zip, java_sha256=sha256(java_zip))
        postgres = self.postgres_with({"pgsql/bin/pg_dump.exe": pe_image(machine=I386, magic=PE32)}, name="pg-x86.zip")
        self.assertRejected(ValueError, "Windows x64 PE.*pg_dump.exe", **postgres)

    def test_rejects_wrong_runtime_versions(self):
        entries = java_entries()
        entries["jdk-21.0.5+11/release"] = b'JAVA_VERSION="17.0.12"\n'
        java_zip = write_zip(self.inputs / "java17.zip", entries)
        self.assertRejected(ValueError, "Java 21 release", java_zip=java_zip, java_sha256=sha256(java_zip))
        postgres = write_zip(self.inputs / "pg16.zip", postgres_entries(version_num="160004"))
        self.assertRejected(ValueError, "PostgreSQL 17", postgres_zip=postgres, postgres_sha256=sha256(postgres))
        missing = postgres_entries()
        del missing["pgsql/share/postgres.bki"]
        postgres = write_zip(self.inputs / "pg-incomplete.zip", missing)
        self.assertRejected(FileNotFoundError, "postgres.bki", postgres_zip=postgres, postgres_sha256=sha256(postgres))

    # ------------------------------------------------------------------------------------------------ JAR

    def test_rejects_a_jar_without_the_packaged_web_app(self):
        for label, entries in {
            "no index": jar_entries(index=False),
            "no hashed entry": jar_entries(script=None),
            "unhashed entry": jar_entries(script="assets/main.js"),
            "nested entry": jar_entries(script="assets/x/index-AbCd_123.js"),
        }.items():
            with self.subTest(jar=label):
                jar = write_zip(self.inputs / f"{label}.jar", entries)
                self.assertRejected(ValueError, "windows-package Maven profile", app_jar=jar)

    def test_rejects_a_jar_that_is_not_the_executable_boot_jar(self):
        jar = write_zip(self.inputs / "plain.jar", jar_entries(manifest=b"Manifest-Version: 1.0\r\n\r\n"))
        self.assertRejected(ValueError, "executable Spring Boot application JAR", app_jar=jar)
        entries = jar_entries()
        del entries["META-INF/MANIFEST.MF"]
        jar = write_zip(self.inputs / "no-manifest.jar", entries)
        self.assertRejected(KeyError, "MANIFEST", app_jar=jar)

    # ------------------------------------------------------------------------------------------------ command line

    def run_main(self, *argv):
        stderr = io.StringIO()
        with mock.patch.object(sys, "argv", ["build-release.py", *map(str, argv)]), contextlib.redirect_stderr(stderr), \
                contextlib.redirect_stdout(io.StringIO()) as stdout:
            try:
                builder.main()
                code = 0
            except SystemExit as exit_:
                code = exit_.code
        return code, stdout.getvalue(), stderr.getvalue()

    def cli(self, **overrides):
        values = {
            "--app-jar": self.jar, "--java-zip": self.java_zip, "--java-sha256": sha256(self.java_zip),
            "--postgres-zip": self.postgres_zip, "--postgres-sha256": sha256(self.postgres_zip),
            "--winsw-exe": self.winsw, "--winsw-sha256": sha256(self.winsw), "--version": "1.2.3",
            "--output-dir": self.releases / "cli",
        }
        values.update(overrides)
        return [str(part) for key, value in values.items() if value is not None for part in (key, value)]

    def test_command_line_stages_a_payload(self):
        code, out, err = self.run_main(*self.cli(**{"--java-sha256": sha256(self.java_zip).upper()}))
        self.assertEqual(code, 0, err)
        self.assertIn("Staged payload", out)
        manifest = json.loads((self.releases / "cli/payload/bundle-manifest.json").read_text(encoding="utf-8"))
        self.assertEqual(manifest["releaseVersion"], "1.2.3")

    def test_command_line_reports_build_failures_without_a_traceback(self):
        code, _, err = self.run_main(*self.cli(**{"--winsw-sha256": "f" * 64}))
        self.assertEqual(code, 1)
        self.assertIn("Release build failed: SHA-256 mismatch", err)
        self.assertNotIn("Traceback", err)

    def test_version_format(self):
        for good in ("0.1.0", "1.2.3", "65535.0.65535", "10.20.30"):
            self.assertEqual(builder.release_version(good), good)
        for bad in ("1.2", "1.2.3.4", "v1.2.3", "1.2.3-rc1", "1.2.65536", "99999.0.0", "1..3", " 1.2.3", "1.2.3\n",
                    "١.٢.٣", "1.2.3/../x", ""):
            with self.subTest(version=bad), self.assertRaises(argparse.ArgumentTypeError):
                builder.release_version(bad)
        code, _, err = self.run_main(*self.cli(**{"--version": "1.2.3;calc"}))
        self.assertEqual(code, 2)
        self.assertIn("major.minor.patch", err)

    def test_checksum_format(self):
        self.assertEqual(builder.checksum("A" * 64), "a" * 64)
        for bad in ("a" * 63, "a" * 65, "g" * 64, "sha256:" + "a" * 64, ""):
            with self.subTest(checksum=bad), self.assertRaises(argparse.ArgumentTypeError):
                builder.checksum(bad)

    def test_installer_compiler_and_signing_arguments(self):
        with mock.patch.object(builder, "IS_WINDOWS", False):
            code, _, err = self.run_main(*self.cli(), "--iscc", self.winsw)
        self.assertEqual(code, 2)
        self.assertIn("--iscc requires Windows", err)

        with mock.patch.object(builder, "IS_WINDOWS", True):
            code, _, err = self.run_main(*self.cli(), "--sign-command", "signtool sign $f")
            self.assertEqual(code, 2)
            self.assertIn("--sign-command requires --iscc", err)
            code, _, err = self.run_main(*self.cli(), "--iscc", self.winsw, "--sign-command", "signtool sign")
            self.assertEqual(code, 2)
            self.assertIn("$f", err)
            code, _, err = self.run_main(*self.cli(), "--iscc", self.winsw,
                                         "--sign-command", 'signtool sign /f "C:\\certs\\release.pfx" $f')
            self.assertEqual(code, 2)
            self.assertIn("$q", err)
        self.assertFalse((self.releases / "cli").exists())

    def test_installer_compiler_invocation(self):
        compiler = self.inputs / "ISCC.exe"
        compiler.write_bytes(b"fake compiler")
        calls = []

        def fake_iscc(command, cwd, check):
            calls.append((command, Path(cwd)))
            self.assertTrue(check)
            self.assertTrue((Path(cwd) / "DexLankaERP.iss").is_file())
            self.assertTrue((Path(cwd) / "payload/bundle-manifest.json").is_file())
            (Path(cwd) / "DexLanka-ERP-2.3.4-x64.exe").write_bytes(b"setup")

        sign = "$qC:\\Program Files (x86)\\Windows Kits\\10\\bin\\x64\\signtool.exe$q sign /a /fd sha256 $f"
        with mock.patch.object(builder.subprocess, "run", side_effect=fake_iscc):
            output = builder.build_release(self.args(iscc=compiler, version="2.3.4", sign_command=sign))
        [(command, cwd)] = calls
        self.assertEqual(command, [str(compiler), "/DReleaseVersion=2.3.4", "/DSignSetup",
                                   f"/SDexLankaSigning={sign}", str(cwd / "DexLankaERP.iss")])
        self.assertEqual(sorted(p.name for p in output.iterdir()), ["DexLanka-ERP-2.3.4-x64.exe", "payload"])
        self.assertFalse(cwd.exists(), "the scratch directory is removed after the build")

        def empty_setup(command, cwd, check):
            (Path(cwd) / "DexLanka-ERP-2.3.5-x64.exe").write_bytes(b"")

        with mock.patch.object(builder.subprocess, "run", side_effect=empty_setup):
            self.assertRejected(ValueError, "empty setup", iscc=compiler, version="2.3.5",
                                output_dir=self.releases / "empty")


@contextlib.contextmanager
def warnings_ignored():
    import warnings

    with warnings.catch_warnings():
        warnings.simplefilter("ignore")
        yield


if __name__ == "__main__":
    unittest.main()
