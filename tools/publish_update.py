#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""发布 Android 安装包到 R2，并把 /android/version 指向新版本。

APK 有 280MB+，超过 Cloudflare Workers 的请求体上限，所以不走 Worker 的
/android/upload，而是用 wrangler 直接写 R2 对象，再调用 /android/release 更新元信息。

用法：
    python tools/publish_update.py --version 1.0.1 --notes "修复 xxx"
    python tools/publish_update.py --version 1.0.1 --notes-file notes.txt
    python tools/publish_update.py --version 1.0.1 --dry-run

Token 来源（按优先级）：
    --token、环境变量 DDT_UPLOAD_TOKEN、../DDTDesktop/update-worker/upload_token.txt
"""
import argparse
import json
import os
import subprocess
import sys
import urllib.request
from urllib.parse import quote

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
APK = os.path.join(ROOT, "app-android", "build", "BetterDDT.apk")
WORKER_DIR = os.path.join(os.path.dirname(ROOT), "DDTDesktop", "update-worker")
BUCKET = "better-ddt-releases"
BASE = "https://ddt-update.orange-trees.com"
PREFIX = "android/BetterDDT-android-"


def apk_version(path):
    for bt in ("34.0.0", "33.0.3", "35.0.0"):
        aapt = os.path.join(r"D:\workspace\_tools\bddt-env\android\build-tools", bt, "aapt2.exe")
        if not os.path.exists(aapt):
            continue
        out = subprocess.run([aapt, "dump", "badging", path],
                             capture_output=True, text=True).stdout
        for part in out.split():
            if part.startswith("versionName="):
                return part.split("=", 1)[1].strip("'\"")
    return ""


def token_from(args):
    if args.token:
        return args.token
    if os.environ.get("DDT_UPLOAD_TOKEN"):
        return os.environ["DDT_UPLOAD_TOKEN"].strip()
    p = os.path.join(WORKER_DIR, "upload_token.txt")
    if os.path.exists(p):
        with open(p, encoding="utf-8") as fh:
            return fh.read().strip()
    return ""


def worker_put(url, token, data, ctype="application/octet-stream", timeout=600):
    req = urllib.request.Request(url, data=data, method="PUT", headers={
        "Content-Type": ctype,
        "User-Agent": "Mozilla/5.0",
        "X-Upload-Token": token,
    })
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def upload_via_worker(apk, version, notes, token):
    """APK 超过 Worker 100MB 请求体限制，走 R2 multipart 分片上传。"""
    init = worker_put(BASE + "/android/mpu/init?v=" + quote(version), token, b"")
    key = init["key"]
    upload_id = init["uploadId"]
    print("分片上传开始:", key)

    chunk_size = 60 * 1024 * 1024
    total = os.path.getsize(apk)
    done = 0
    part_no = 0
    parts = []
    with open(apk, "rb") as fh:
        while True:
            chunk = fh.read(chunk_size)
            if not chunk:
                break
            part_no += 1
            r = worker_put(BASE + "/android/mpu/part?key=" + quote(key, safe="")
                           + "&uploadId=" + quote(upload_id, safe="")
                           + "&part=" + str(part_no), token, chunk)
            parts.append({"partNumber": r["partNumber"], "etag": r["etag"]})
            done += len(chunk)
            print("  part %d：%.0f%%" % (part_no, done * 100.0 / total))

    body = json.dumps({"key": key, "uploadId": upload_id, "parts": parts,
                       "version": version, "notes": notes},
                      ensure_ascii=False).encode("utf-8")
    res = worker_put(BASE + "/android/mpu/complete", token, body, "application/json")
    print("complete:", res.get("ok"), "size:", res.get("size"))
    return key


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--version", help="版本号（不填则取 APK 的 versionName）")
    ap.add_argument("--notes", default="", help="更新说明")
    ap.add_argument("--notes-file", help="从文件读更新说明（UTF-8）")
    ap.add_argument("--apk", default=APK)
    ap.add_argument("--token")
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()

    if not os.path.exists(args.apk):
        sys.exit("APK 不存在：" + args.apk)
    version = (args.version or apk_version(args.apk)).lstrip("vV")
    if not version:
        sys.exit("拿不到版本号，请显式传 --version")

    notes = args.notes
    if args.notes_file:
        with open(args.notes_file, encoding="utf-8") as fh:
            notes = fh.read().strip()

    key = PREFIX + "v" + version + ".apk"
    url = BASE + "/android/download/" + version
    size = os.path.getsize(args.apk)
    print("版本:", version)
    print("APK :", args.apk, "(%.1f MB)" % (size / 1048576.0))
    print("对象:", BUCKET + "/" + key)
    print("说明:", notes or "(空)")

    if args.dry_run:
        print("dry-run：不上传")
        return

    # token 先检查，避免上传完才发现缺失
    token = token_from(args)
    if not token:
        sys.exit("缺少上传 token（--token / DDT_UPLOAD_TOKEN / update-worker/upload_token.txt）")

    # 1) 通过 Worker 分片写入 R2（同 key：android/BetterDDT-android-v<版本>.apk）
    print("分片上传 R2 …")
    try:
        upload_via_worker(args.apk, version, notes, token)
    except Exception as e:
        sys.exit("上传失败：" + str(e))

    # 2) 校验线上版本（Worker 在 complete 时已写入 android/meta/latest.json）
    req = urllib.request.Request(BASE + "/android/version",
                                 headers={"User-Agent": "Mozilla/5.0"})
    with urllib.request.urlopen(req, timeout=15) as resp:
        latest = json.loads(resp.read().decode("utf-8"))
    print("线上版本:", latest.get("version"), "| 下载:", latest.get("url"))
    if latest.get("version") != version:
        sys.exit("线上版本与预期不一致")

if __name__ == "__main__":
    main()
