#!/usr/bin/env python3
"""Stage a DexLanka ERP Windows release from locally supplied, approved artifacts."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import struct
import subprocess
import sys
import tempfile
import zipfile


IS_WINDOWS = os.name == "nt"
INSTALLER_DIR = Path(__file__).absolute().parent
DEPLOY_DIR = INSTALLER_DIR.parent
SERVER_SCRIPTS = (
    "Backup-ErpDatabase.ps1",
    "DexLankaErp.psm1",
    "ErpApiBinding.ps1",
    "Initialize-ErpPostgres.ps1",
    "Install-ErpLayout.ps1",
    "Install-ErpServer.ps1",
    "New-ErpBackupKey.ps1",
    "Register-ErpApiService.ps1",
    "Register-ErpBackupTask.ps1",
    "Restore-ErpDatabase.ps1",
    "Set-ErpLanFirewall.ps1",
    "Set-ErpShopServer.ps1",
    "Undo-ErpServerUpdate.ps1",
    "Update-ErpServer.ps1",
    "sql/grants.sql",
    "sql/roles.sql",
    "templates/dexlanka.json",
)
JAVA_BINARIES = ("bin/java.exe", "bin/server/jvm.dll")
POSTGRES_BINARIES = (
    "bin/initdb.exe",
    "bin/libpq.dll",
    "bin/pg_ctl.exe",
    "bin/pg_dump.exe",
    "bin/pg_isready.exe",
    "bin/pg_restore.exe",
    "bin/postgres.exe",
    "bin/psql.exe",
)
CHUNK_BYTES = 1024 * 1024
MAX_ZIP_BYTES = 8 * 1024**3
WINDOWS_DEVICE = re.compile(r"CON|PRN|AUX|NUL|CLOCK\$|CONIN\$|CONOUT\$|(?:COM|LPT)[0-9¹²³]", re.I)
FORBIDDEN_SEGMENT_CHARS = re.compile(r'[<>:"\\|?*{}~\x00-\x1f]')


def require_path(path, *, directory=False):
    """Reject linked ancestors and require a local file or directory of the expected kind."""
    path = Path(os.path.abspath(path))
    if path.drive.startswith("\\\\"):
        raise ValueError(f"Use a path on a local drive: {path}")
    for current in [*reversed(path.parents), path]:
        info = current.lstat()
        if stat.S_ISLNK(info.st_mode) or getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT:
            raise ValueError(f"Symbolic link or reparse point is not allowed: {current}")
        expected_type = stat.S_ISDIR if directory or current != path else stat.S_ISREG
        if not expected_type(info.st_mode):
            raise ValueError(f"Unexpected file type: {current}")
    return path


def transfer_and_hash(source, target=None):
    digest = hashlib.sha256()
    for chunk in iter(lambda: source.read(CHUNK_BYTES), b""):
        if target is not None:
            target.write(chunk)
        digest.update(chunk)
    return digest.hexdigest()


def copy_artifact(source, destination, expected_sha=None):
    source = require_path(source)
    destination.parent.mkdir(parents=True, exist_ok=True)
    with source.open("rb") as input_file, destination.open("xb") as output_file:
        if not stat.S_ISREG(os.fstat(input_file.fileno()).st_mode):
            raise ValueError(f"Expected a regular file: {source}")
        actual_sha = transfer_and_hash(input_file, output_file)
    if expected_sha is not None and actual_sha != expected_sha:
        raise ValueError(f"SHA-256 mismatch for {source.name}: expected {expected_sha}, got {actual_sha}")


def checked_members(archive):
    """Build the extraction plan before creating any archive-controlled path."""
    paths = {}
    explicit_paths = set()
    files = {}
    total_bytes = 0
    for member in archive.infolist():
        name = member.orig_filename
        directory = name.endswith("/")
        parts = tuple((name[:-1] if directory else name).split("/"))
        for part in parts:
            if (
                not part
                or part.endswith((".", " "))
                or FORBIDDEN_SEGMENT_CHARS.search(part)
                or WINDOWS_DEVICE.fullmatch(part.split(".", 1)[0].rstrip(" "))
            ):
                raise ValueError(f"Unsafe ZIP path: {name!r}")
        file_type = stat.S_IFMT(member.external_attr >> 16)
        expected_type = stat.S_IFDIR if directory else stat.S_IFREG
        if file_type not in (0, expected_type) or member.external_attr & stat.FILE_ATTRIBUTE_REPARSE_POINT:
            raise ValueError(f"ZIP entry is a link or special file: {name!r}")
        if name != member.filename or parts in explicit_paths:
            raise ValueError(f"Ambiguous or repeated ZIP entry: {name!r}")
        explicit_paths.add(parts)

        for length in range(1, len(parts) + 1):
            prefix = parts[:length]
            spelling = (prefix, directory or length < len(parts))
            key = tuple(part.casefold() for part in prefix)
            if paths.setdefault(key, spelling) != spelling:
                raise ValueError(f"Colliding ZIP paths at {'/'.join(prefix)!r}")

        if not directory:
            total_bytes += member.file_size
            if total_bytes > MAX_ZIP_BYTES:
                raise ValueError("Unpacked vendor ZIP exceeds 8 GiB")
            files[parts] = member
    return files


def stage_distribution(source, destination, launcher):
    with zipfile.ZipFile(source) as archive:
        files = checked_members(archive)
        roots = [parts[:-2] for parts in files if parts[-2:] == ("bin", launcher)]
        if len(roots) != 1:
            raise ValueError(f"Expected one distribution root containing bin/{launcher} in {source.name}")
        root = roots[0]
        for parts, member in files.items():
            if parts[:len(root)] != root:
                raise ValueError(f"ZIP entry is outside the vendor distribution root: {member.filename!r}")
            target = destination.joinpath(*parts[len(root):])
            target.parent.mkdir(parents=True, exist_ok=True)
            with archive.open(member) as input_file, target.open("xb") as output_file:
                shutil.copyfileobj(input_file, output_file, CHUNK_BYTES)


def require_x64_pe(path):
    """Read the DOS/PE headers without executing vendor code."""
    with path.open("rb") as file:
        dos_header = file.read(64)
        if len(dos_header) == 64 and dos_header.startswith(b"MZ"):
            pe_offset = struct.unpack_from("<I", dos_header, 60)[0]
            file.seek(pe_offset)
            pe_header = file.read(26)
            if (
                pe_offset >= 64
                and len(pe_header) == 26
                and pe_header[:6] == b"PE\0\0\x64\x86"
                and pe_header[24:] == b"\x0b\x02"
            ):
                return
    raise ValueError(f"Expected a Windows x64 PE executable or library: {path.name}")


def validate_runtime(runtime, pgsql):
    for directory, binaries in ((runtime, JAVA_BINARIES), (pgsql, POSTGRES_BINARIES)):
        for name in binaries:
            require_x64_pe(directory / name)

    release = (runtime / "release").read_text(encoding="utf-8")
    if not re.search(r'^JAVA_VERSION="21(?:[.+-][^"\r\n]+)?"$', release, re.M):
        raise ValueError("The Java archive must contain a Java 21 release")
    if (runtime / "lib/modules").stat().st_size == 0:
        raise ValueError("The Java archive must include its runtime modules")

    pg_config = (pgsql / "include/pg_config.h").read_text(encoding="utf-8")
    if not re.search(r"^\s*#\s*define\s+PG_VERSION_NUM\s+17\d{4}\b", pg_config, re.M):
        raise ValueError("The PostgreSQL archive must contain PostgreSQL 17")
    for name in ("share/postgres.bki", "share/extension/plpgsql.control", "lib/plpgsql.dll"):
        if (pgsql / name).stat().st_size == 0:
            raise ValueError(f"The PostgreSQL archive must include {name}")


def validate_jar(path):
    with zipfile.ZipFile(path) as jar:
        if jar.testzip() is not None:
            raise ValueError("The application JAR has a corrupt entry")
        names = jar.namelist()
        if len(names) != len(set(names)):
            raise ValueError("The application JAR has duplicate entries")
        manifest = jar.read("META-INF/MANIFEST.MF")
        if b"Main-Class: org.springframework.boot.loader.launch.JarLauncher" not in manifest.splitlines():
            raise ValueError("Expected the executable Spring Boot application JAR")
        prefix = "BOOT-INF/classes/packaged-web/"
        index = prefix + "index.html"
        if index not in names or not jar.getinfo(index).file_size or not any(
            name.startswith(prefix)
            and re.fullmatch(r"assets/index-[\w-]+\.js", name.removeprefix(prefix))
            and jar.getinfo(name).file_size
            for name in names
        ):
            raise ValueError("Build the web app and the API with the windows-package Maven profile")


def write_manifest(payload, version):
    files = []
    for file in sorted(payload.rglob("*"), key=lambda path: path.relative_to(payload).as_posix()):
        if file.is_file():
            with file.open("rb") as stream:
                files.append({
                    "path": file.relative_to(payload).as_posix(),
                    "size": file.stat().st_size,
                    "sha256": transfer_and_hash(stream),
                })
    manifest = {"formatVersion": 1, "releaseVersion": version, "files": files}
    with (payload / "bundle-manifest.json").open("x", encoding="utf-8", newline="\n") as stream:
        json.dump(manifest, stream, indent=2)
        stream.write("\n")


def build_setup(args, work):
    compiler = require_path(args.iscc)
    script = work / "DexLankaERP.iss"
    copy_artifact(INSTALLER_DIR / script.name, script)
    command = [str(compiler), f"/DReleaseVersion={args.version}"]
    if args.sign_command:
        command.extend(("/DSignSetup", f"/SDexLankaSigning={args.sign_command}"))
    subprocess.run([*command, str(script)], cwd=work, check=True)
    setup = require_path(work / f"DexLanka-ERP-{args.version}-x64.exe")
    if setup.stat().st_size == 0:
        raise ValueError("ISCC produced an empty setup executable")
    return setup


def build_release(args):
    output = Path(os.path.abspath(args.output_dir))
    require_path(output.parent, directory=True)
    if os.path.lexists(output):
        raise FileExistsError(f"Release output directory already exists: {output}")

    with tempfile.TemporaryDirectory(prefix=".dexlanka-build-", dir=output.parent) as scratch:
        work = Path(scratch)
        inputs = work / "verified-inputs"
        payload = work / "payload"
        java_zip = inputs / "Java 21.zip"
        postgres_zip = inputs / "PostgreSQL 17.zip"
        winsw_exe = payload / "service/dexlanka-api.exe"
        app_jar = payload / "app/erp-api.jar"
        copy_artifact(args.java_zip, java_zip, args.java_sha256)
        copy_artifact(args.postgres_zip, postgres_zip, args.postgres_sha256)
        copy_artifact(args.winsw_exe, winsw_exe, args.winsw_sha256)
        copy_artifact(args.app_jar, app_jar)
        validate_jar(app_jar)
        require_x64_pe(winsw_exe)
        stage_distribution(java_zip, payload / "runtime", "java.exe")
        stage_distribution(postgres_zip, payload / "pgsql", "pg_ctl.exe")
        validate_runtime(payload / "runtime", payload / "pgsql")
        for name in SERVER_SCRIPTS:
            copy_artifact(DEPLOY_DIR / name, payload / "scripts" / name)
        write_manifest(payload, args.version)
        setup = build_setup(args, work) if args.iscc else None

        output.mkdir(mode=0o700)
        try:
            payload.rename(output / payload.name)
            if setup:
                setup.rename(output / setup.name)
        except OSError:
            shutil.rmtree(output)
            raise
    return output


def checksum(value):
    if not re.fullmatch(r"[0-9a-fA-F]{64}", value):
        raise argparse.ArgumentTypeError("expected a 64-character SHA-256 in hexadecimal")
    return value.lower()


def release_version(value):
    if not re.fullmatch(r"\d{1,5}\.\d{1,5}\.\d{1,5}", value, re.ASCII) or any(
        int(part) > 65535 for part in value.split(".")
    ):
        raise argparse.ArgumentTypeError("expected a numeric major.minor.patch version (each part 0–65535)")
    return value


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--app-jar", required=True, type=Path, help="executable windows-package API JAR")
    parser.add_argument("--java-zip", required=True, type=Path, help="approved Windows x64 Java 21 ZIP")
    parser.add_argument("--java-sha256", required=True, type=checksum)
    parser.add_argument("--postgres-zip", required=True, type=Path, help="approved Windows x64 PostgreSQL 17 ZIP")
    parser.add_argument("--postgres-sha256", required=True, type=checksum)
    parser.add_argument("--winsw-exe", required=True, type=Path, help="approved standalone Windows x64 WinSW executable")
    parser.add_argument("--winsw-sha256", required=True, type=checksum)
    parser.add_argument("--version", required=True, type=release_version)
    parser.add_argument("--output-dir", required=True, type=Path, help="new release directory with an existing parent")
    parser.add_argument("--iscc", type=Path, help="optional Inno Setup 6.x ISCC.exe on Windows (minimum 6.3)")
    parser.add_argument("--sign-command", help="optional Inno Setup SignTool command containing $f; write quotes as $q")
    args = parser.parse_args()
    if args.iscc and not IS_WINDOWS:
        parser.error("--iscc requires Windows. Omit it to stage a payload on this host.")
    if args.sign_command and (not args.iscc or "$f" not in args.sign_command):
        parser.error("--sign-command requires --iscc and must contain the Inno SignTool $f placeholder")
    if args.sign_command and ('"' in args.sign_command or any(ord(char) < 32 for char in args.sign_command)):
        # Quotes inside the /S value would be consumed by command-line parsing; Inno expands $q to one.
        parser.error("--sign-command cannot contain double quotes or control characters; write each quote as $q")
    try:
        output = build_release(args)
    except (OSError, ValueError, KeyError, RuntimeError, zipfile.BadZipFile) as error:
        parser.exit(1, f"Release build failed: {error}\n")
    except subprocess.CalledProcessError as error:
        parser.exit(1, f"ISCC failed with exit code {error.returncode}.\n")
    print(f"Staged payload: {output / 'payload'}")
    if args.iscc:
        print(f"Setup executable: {output / f'DexLanka-ERP-{args.version}-x64.exe'}")


if __name__ == "__main__":
    main()
