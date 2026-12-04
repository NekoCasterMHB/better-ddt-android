#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""Build BetterDDT (WebView + Ruffle) APK using Android build-tools only (no Gradle)."""
import os
import shutil
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
# 发版时排除内置语音模型（首次使用由 App 内下载）
NO_MODEL = "--no-model" in sys.argv
APP = os.path.join(ROOT, "app-android")
OUT = os.path.join(APP, "build")
ENV = r"D:\workspace\_tools\bddt-env"
JAVA_HOME = os.path.join(ENV, "jdk", "jdk-17.0.21.1+2")
BT = os.path.join(ENV, "android", "build-tools", "34.0.0")
PLATFORM = os.path.join(ENV, "android", "platforms", "android-34", "android.jar")
KEYSTORE = os.path.join(ROOT, "tools", "debug.keystore")


def keystore_pass():
    """签名密码从本地文件/环境变量读取，不写进仓库。"""
    cfg = os.path.join(ROOT, "tools", "keystore.properties")
    if os.path.exists(cfg):
        with open(cfg, encoding="utf-8") as fh:
            for line in fh:
                line = line.strip()
                if line.startswith("pass="):
                    return line.split("=", 1)[1].strip()
    return os.environ.get("BDDT_KS_PASS", "").strip()


def run(args, **kw):
    print("  $", " ".join(args[:3]), "...")
    r = subprocess.run(args, **kw)
    if r.returncode != 0:
        print("FAILED:", args[0])
        sys.exit(r.returncode)


def main():
    java = os.path.join(JAVA_HOME, "bin", "java.exe")
    javac = os.path.join(JAVA_HOME, "bin", "javac.exe")
    jar = os.path.join(JAVA_HOME, "bin", "jar.exe")
    env = dict(os.environ, JAVA_HOME=JAVA_HOME)

    for d in ("res-flat", "classes", "dex"):
        p = os.path.join(OUT, d)
        shutil.rmtree(p, ignore_errors=True)
        os.makedirs(p, exist_ok=True)
    for f in ("base.apk", "unaligned.apk", "BetterDDT.apk", "classes.dex"):
        fp = os.path.join(OUT, f)
        if os.path.exists(fp):
            os.remove(fp)

    print("[1/6] aapt2 compile res")
    run([os.path.join(BT, "aapt2.exe"), "compile", "--dir", os.path.join(APP, "res"),
         "-o", os.path.join(OUT, "res-flat")])

    flats = [os.path.join(OUT, "res-flat", f) for f in os.listdir(os.path.join(OUT, "res-flat"))
             if f.endswith(".flat")]

    print("[2/6] aapt2 link")
    run([os.path.join(BT, "aapt2.exe"), "link",
         "-o", os.path.join(OUT, "base.apk"),
         "-I", PLATFORM,
         "--manifest", os.path.join(APP, "AndroidManifest.xml"),
         "--min-sdk-version", "24", "--target-sdk-version", "34"] + flats)

    print("[3/6] javac")
    src_roots = [
        os.path.join(APP, "src"),
        os.path.join(APP, "third_party", "sherpa-java", "src"),
    ]
    java_files = []
    for root_src in src_roots:
        for dirpath, _, files in os.walk(root_src):
            java_files += [os.path.join(dirpath, f) for f in files if f.endswith(".java")]
    classes_dir = os.path.join(OUT, "classes")
    # 源文件多（含 sherpa-onnx 的 100+ Java 类）会超过 Windows 命令行长度上限，用 @argfile
    javac_args = os.path.join(OUT, "javac.args")
    with open(javac_args, "w", encoding="utf-8") as fh:
        for path in java_files:
            # javac @argfile 把反斜杠当转义符，统一用正斜杠
            fh.write('"%s"\n' % path.replace("\\", "/"))
    run([javac, "-encoding", "UTF-8", "-source", "11", "-target", "11",
         "-classpath", PLATFORM, "-d", classes_dir, "@" + javac_args], env=env)

    print("[4/6] d8")
    # 先打成 jar，避免 d8 一次传入上千个 .class 超长
    classes_jar = os.path.join(OUT, "classes.jar")
    if os.path.exists(classes_jar):
        os.remove(classes_jar)
    run([jar, "cf", classes_jar, "-C", classes_dir, "."], env=env)
    run([os.path.join(BT, "d8.bat"), "--min-api", "24", "--lib", PLATFORM,
         "--output", os.path.join(OUT, "dex"), classes_jar], env=env)

    print("[5/6] package")
    import zipfile
    base = os.path.join(OUT, "base.apk")
    unaligned = os.path.join(OUT, "unaligned.apk")
    with zipfile.ZipFile(base) as zin, zipfile.ZipFile(unaligned, "w", zipfile.ZIP_DEFLATED) as zout:
        for item in zin.infolist():
            zout.writestr(item, zin.read(item.filename))
        assets_root = os.path.join(APP, "assets")
        for dirpath, _, files in os.walk(assets_root):
            for f in files:
                full = os.path.join(dirpath, f)
                rel = os.path.relpath(full, assets_root).replace("\\\\", "/").replace("\\", "/")
                if NO_MODEL and rel == "sensevoice/model.int8.onnx":
                    print("  (skip assets/" + rel + ")")
                    continue
                # 大模型文件不压缩，避免每次打包耗费大量时间（体积基本不变）
                compress = zipfile.ZIP_STORED if f.endswith((".onnx", ".bin")) else zipfile.ZIP_DEFLATED
                zout.write(full, "assets/" + rel, compress_type=compress)
        # 原生库（sherpa-onnx JNI + onnxruntime）：lib/<abi>/*.so
        libs_root = os.path.join(APP, "libs")
        for dirpath, _, files in os.walk(libs_root):
            for f in files:
                if not f.endswith(".so"):
                    continue
                full = os.path.join(dirpath, f)
                rel = os.path.relpath(full, libs_root).replace("\\\\", "/").replace("\\", "/")
                zout.write(full, "lib/" + rel, compress_type=zipfile.ZIP_STORED)
        zout.write(os.path.join(OUT, "dex", "classes.dex"), "classes.dex")
    run([os.path.join(BT, "zipalign.exe"), "-f", "4",
         os.path.join(OUT, "unaligned.apk"), os.path.join(OUT, "BetterDDT.apk")])

    print("[6/6] sign")
    ks_pass = keystore_pass()
    if not ks_pass:
        print("缺少签名密码：请创建 tools/keystore.properties（pass=...）或设置 BDDT_KS_PASS")
        sys.exit(1)
    run([os.path.join(BT, "apksigner.bat"), "sign", "--ks", KEYSTORE,
         "--ks-pass", "pass:" + ks_pass, "--ks-key-alias", "betterddt",
         "--key-pass", "pass:" + ks_pass, os.path.join(OUT, "BetterDDT.apk")], env=env)

    apk = os.path.join(OUT, "BetterDDT.apk")
    print("APK-OK %s (%.1f MB)" % (apk, os.path.getsize(apk) / 1048576.0))


if __name__ == "__main__":
    main()
