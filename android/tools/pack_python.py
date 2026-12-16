"""Packs the Python that runs yt-dlp on a phone, from youtubedl-android's
prebuilt package (its Termux build of CPython and QuickJS; none of its own
code is used):

    python tools/pack_python.py library.aar yt-dlp OUT_APP_MAIN

writes jniLibs/<abi>/{libpython.so,libqjs.so} and, beside them,
libpythonhome.so: a zip of Python's library (named so that each phone gets
only its own), with links between libraries made into the names the linker
asks for, and what yt-dlp never uses left out; and assets/yt-dlp.
"""
import io
import re
import shutil
import sys
import zipfile
from pathlib import Path

ABIS = ["arm64-v8a", "x86_64"]
SKIP = re.compile(
    r"/(test|tests|idlelib|tkinter|turtledemo|ensurepip|pydoc_data|lib2to3|__pycache__|site-packages|unittest|config-3[^/]*)/"
    r"|\.(pyc|a|h)$|/share/|/include/|/engines-3/|/ossl-modules/|/pkgconfig/|/cmake/|/terminfo/"
)


def main(aar, ytdlp, out):
    out = Path(out)
    with zipfile.ZipFile(aar) as package:
        for abi in ABIS:
            libs = out / "jniLibs" / abi
            libs.mkdir(parents=True, exist_ok=True)
            for program in ("libpython.so", "libqjs.so"):
                (libs / program).write_bytes(package.read(f"jni/{abi}/{program}"))
            pack(package.read(f"jni/{abi}/libpython.zip.so"), libs / "libpythonhome.so")
    shutil.copyfile(ytdlp, out / "assets" / "yt-dlp")


def pack(data, target):
    target.parent.mkdir(parents=True, exist_ok=True)
    source = zipfile.ZipFile(io.BytesIO(data))
    files, links = {}, {}
    for info in source.infolist():
        if info.is_dir():
            continue
        body = source.read(info)
        if (info.external_attr >> 16) & 0o170000 == 0o120000:
            links[info.filename] = body.decode()
        else:
            files[info.filename] = body

    def follow(name):
        seen = set()
        while name in links and name not in seen:
            seen.add(name)
            name = str(Path(name).parent / links[name]).replace("\\", "/")
        return name

    # The names libraries ask the linker for, wherever they are asked.
    programs = b"".join(b for n, b in files.items() if ".so" in n)
    kept = {}
    for name, body in files.items():
        if not SKIP.search("/" + name) and ("/bin/" not in "/" + name):
            kept[name] = body
    for name in links:
        real = follow(name)
        base = name.rsplit("/", 1)[-1]
        if real in files and "/lib/" in "/" + name and ".so" in base and base.encode() + b"\0" in programs:
            kept[name] = files[real]
    # A library under a name nobody asks for is only where its link led.
    for name in list(kept):
        base = name.rsplit("/", 1)[-1]
        if re.match(r"usr/lib/[^/]+\.so", name) and base.encode() + b"\0" not in programs:
            del kept[name]
    with zipfile.ZipFile(target, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as packed:
        for name in sorted(kept):
            packed.writestr(zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0)), kept[name], zipfile.ZIP_DEFLATED, 9)
    print(f"{target.parent.name}/{target.name}: {len(kept)} files, {target.stat().st_size / 1e6:.1f} MB")


if __name__ == "__main__":
    main(*sys.argv[1:4])
