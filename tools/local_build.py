#!/usr/bin/env python3
"""بناء APK دون Gradle ولا Android SDK كامل (للبيئات المقيّدة).
يحتاج: javac، وaapt2، وdx.jar، وandroid.jar، ومكتبة cryptography.
البناء المعتمد هو GitHub Actions؛ هذا بديل محلي يُخرج الملف نفسه تقريبًا.

  python3 tools/local_build.py --android-jar A.jar --dx dx.jar --aapt2 aapt2 --out out/mukarrar.apk
"""
import argparse, hashlib, os, re, shutil, struct, subprocess, sys, zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
PKG = "com.almaateeq.mukarrar"
STORE = (".arsc", ".woff2", ".png", ".jpg")


def run(*a):
    r = subprocess.run([str(x) for x in a], capture_output=True, text=True)
    if r.returncode:
        sys.exit("FAILED: %s\n%s\n%s" % (" ".join(map(str, a)), r.stdout, r.stderr))
    return r.stdout + r.stderr


def lp(b):  # length-prefixed
    return struct.pack("<I", len(b)) + b


def sign_v2(apk: bytes, key, cert_der: bytes) -> bytes:
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import padding
    eocd = apk.rfind(b"PK\x05\x06")
    cd_size, cd_off = struct.unpack_from("<II", apk, eocd + 12)
    parts = [apk[:cd_off], apk[cd_off:cd_off + cd_size], apk[eocd:]]
    digests = b""
    n = 0
    for part in parts:
        for i in range(0, len(part), 1 << 20):
            c = part[i:i + (1 << 20)]
            digests += hashlib.sha256(b"\xa5" + struct.pack("<I", len(c)) + c).digest()
            n += 1
    top = hashlib.sha256(b"\x5a" + struct.pack("<I", n) + digests).digest()
    alg = 0x0103  # RSASSA-PKCS1-v1_5 مع SHA-256
    signed = lp(lp(struct.pack("<I", alg) + lp(top))) + lp(lp(cert_der)) + lp(b"")
    sig = key.sign(signed, padding.PKCS1v15(), hashes.SHA256())
    pub = key.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
    signer = lp(signed) + lp(lp(struct.pack("<I", alg) + lp(sig))) + lp(pub)
    value = lp(lp(signer))
    pair = struct.pack("<QI", len(value) + 4, 0x7109871A) + value
    size = len(pair) + 8 + 16
    block = struct.pack("<Q", size) + pair + struct.pack("<Q", size) + b"APK Sig Block 42"
    tail = bytearray(parts[2])
    struct.pack_into("<I", tail, 16, cd_off + len(block))
    return parts[0] + block + parts[1] + bytes(tail)


def load_key(p12: Path, password: bytes):
    from cryptography.hazmat.primitives import serialization
    from cryptography.hazmat.primitives.serialization import pkcs12
    key, cert, _ = pkcs12.load_key_and_certificates(p12.read_bytes(), password)
    return key, cert.public_bytes(serialization.Encoding.DER)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--android-jar", required=True)
    ap.add_argument("--dx", required=True)
    ap.add_argument("--aapt2", required=True)
    ap.add_argument("--out", default=str(ROOT / "out/mukarrar.apk"))
    ap.add_argument("--work", default="/tmp/mukarrar-build")
    a = ap.parse_args()
    w = Path(a.work)
    if w.exists():
        shutil.rmtree(w)
    (w / "res").mkdir(parents=True); (w / "cls").mkdir(); (w / "dex").mkdir()
    app = ROOT / "android/app/src/main"

    assets = w / "assets/www"
    shutil.copytree(ROOT / "www", assets, ignore=shutil.ignore_patterns("fonts"))

    man = (app / "AndroidManifest.xml").read_text(encoding="utf-8")
    man = man.replace("<manifest ", '<manifest package="%s" ' % PKG, 1)
    (w / "AndroidManifest.xml").write_text(man, encoding="utf-8")
    gradle = (ROOT / "android/app/build.gradle").read_text()
    vc = re.search(r"versionCode (\d+)", gradle).group(1)
    vn = re.search(r"versionName '([^']+)'", gradle).group(1)

    run(a.aapt2, "compile", "--dir", app / "res", "-o", w / "res.zip")
    run(a.aapt2, "link", "-o", w / "base.apk", "-I", a.android_jar, "--manifest", w / "AndroidManifest.xml",
        "-A", w / "assets", "--min-sdk-version", "26", "--target-sdk-version", "34",
        "--version-code", vc, "--version-name", vn, w / "res.zip")
    srcs = sorted((app / "java").rglob("*.java"))
    run("javac", "-source", "8", "-target", "8", "-encoding", "UTF-8", "-nowarn", "-Xlint:-options", "-bootclasspath", a.android_jar,
        "-d", w / "cls", *srcs)
    run("java", "-cp", a.dx, "com.android.dx.command.Main", "--dex", "--min-sdk-version=26",
        "--output=" + str(w / "dex/classes.dex"), w / "cls")

    # إعادة التعبئة: المخزَّن بلا ضغط يُحاذى على 4 بايت (شرط أندرويد 11+ لـresources.arsc)
    out = Path(a.out); out.parent.mkdir(parents=True, exist_ok=True)
    tmp = w / "aligned.apk"
    with zipfile.ZipFile(w / "base.apk") as zin, open(tmp, "wb") as fp, zipfile.ZipFile(fp, "w") as zout:
        items = [(i.filename, zin.read(i.filename)) for i in zin.infolist()]
        items.append(("classes.dex", (w / "dex/classes.dex").read_bytes()))
        for name, data in items:
            zi = zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0))
            zi.external_attr = 0o644 << 16
            if name.endswith(STORE):
                zi.compress_type = zipfile.ZIP_STORED
                off = fp.tell() + 30 + len(name.encode("utf-8"))
                zi.extra = b"\0" * ((4 - off % 4) % 4)
            else:
                zi.compress_type = zipfile.ZIP_DEFLATED
            zout.writestr(zi, data)
    key, cert = load_key(ROOT / "android/sideload.p12", b"sideload")
    out.write_bytes(sign_v2(tmp.read_bytes(), key, cert))
    print("OK", out, out.stat().st_size, "bytes")


if __name__ == "__main__":
    main()
