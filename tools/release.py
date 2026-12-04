#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""一键发版（仅 Android）：版本号自增 → 构建（默认不含语音模型）→ 上传 R2 → 更新线上 /android/version。

用法：
    python tools/release.py --notes "本次更新说明"
    python tools/release.py --notes-file notes.txt
    python tools/release.py --no-bump --notes "只重新构建当前版本"
    python tools/release.py --dry-run

说明：
  - 版本号写在 app-android/AndroidManifest.xml：versionCode +1、versionName 末位 +1
  - 构建调用 tools/build_app.py --no-model（发版包不含 230MB 语音模型，App 内可下载）
  - 构建成功后自动 git add/commit/push（--no-git 可跳过）
  - APK 直接写 R2（wrangler，支持大文件），再调 Worker /android/release 更新元信息
  - Token：--token / DDT_UPLOAD_TOKEN / ../DDTDesktop/update-worker/upload_token.txt
"""
import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import urllib.request
import zipfile
from datetime import datetime

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MANIFEST = os.path.join(ROOT, "app-android", "AndroidManifest.xml")
BUILD_SCRIPT = os.path.join(ROOT, "tools", "build_app.py")
APK = os.path.join(ROOT, "app-android", "build", "BetterDDT.apk")
WORKER_DIR = os.path.join(os.path.dirname(ROOT), "DDTDesktop", "update-worker")

BUCKET = "better-ddt-releases"
BASE = "https://ddt-update.orange-trees.com"
PREFIX = "android/BetterDDT-android-"
MODEL_ENTRY = "assets/sensevoice/model.int8.onnx"


def read_version():
    s = open(MANIFEST, encoding="utf-8").read()
    code = int(re.search(r'android:versionCode="(\d+)"', s).group(1))
    name = re.search(r'android:versionName="([^"]+)"', s).group(1)
    return s, code, name


def bump_version(code, name, explicit_name=None, explicit_code=None):
    new_code = explicit_code if explicit_code is not None else code + 1
    if explicit_name:
        new_name = explicit_name.lstrip("vV")
    else:
        parts = name.split(".")
        while len(parts) < 3:
            parts.append("0")
        try:
            parts[-1] = str(int(parts[-1]) + 1)
        except ValueError:
            parts[-1] = "1"
        new_name = ".".join(parts)
    return new_code, new_name


def write_version(text, code, name):
    text = re.sub(r'android:versionCode="\d+"', 'android:versionCode="%d"' % code, text, count=1)
    text = re.sub(r'android:versionName="[^"]+"', 'android:versionName="%s"' % name, text, count=1)
    open(MANIFEST, "w", encoding="utf-8", newline="\n").write(text)


def token_from(args):
    if args.token:
        return args.token
    if os.environ.get("DDT_UPLOAD_TOKEN"):
        return os.environ["DDT_UPLOAD_TOKEN"].strip()
    p = os.path.join(WORKER_DIR, "upload_token.txt")
    if os.path.exists(p):
        return open(p, encoding="utf-8").read().strip()
    return ""


def run(cmd, cwd=None):
    print("  $", " ".join(str(c) for c in cmd[:4]), "...")
    r = subprocess.run(cmd, cwd=cwd)
    if r.returncode != 0:
        sys.exit("命令失败：%s" % cmd[0])


def git_publish(version, notes):
    if not os.path.isdir(os.path.join(ROOT, ".git")):
        print("  （不是 git 仓库，跳过 git）")
        return
    run(["git", "add", "-A"], cwd=ROOT)
    subject = "release: Android v%s" % version
    first = ""
    for line in (notes or "").splitlines():
        if line.strip():
            first = line.strip()
            break
    msg = subject if not first else subject + "\n\n" + first
    r = subprocess.run(["git", "commit", "-m", msg], cwd=ROOT,
                       capture_output=True, text=True)
    out = (r.stdout or "") + (r.stderr or "")
    if r.returncode != 0:
        if "nothing to commit" in out or "无文件要提交" in out or "nothing added" in out:
            print("  （没有需要提交的改动）")
        else:
            print(out)
            sys.exit("git commit 失败")
    else:
        print("  git commit:", subject)
    run(["git", "push"], cwd=ROOT)
    print("  git push 完成")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--notes", default="", help="更新说明")
    ap.add_argument("--notes-file", help="从 UTF-8 文件读更新说明")
    ap.add_argument("--version", help="指定 versionName（默认末位 +1）")
    ap.add_argument("--code", type=int, help="指定 versionCode（默认 +1）")
    ap.add_argument("--no-bump", action="store_true", help="不改版本号，直接构建当前版本")
    ap.add_argument("--keep-model", action="store_true", help="仍然把语音模型打进 APK（调试用）")
    ap.add_argument("--no-git", action="store_true", help="不执行 git add/commit/push")
    ap.add_argument("--token")
    ap.add_argument("--dry-run", action="store_true")
    args = ap.parse_args()

    if not os.path.exists(MANIFEST):
        sys.exit("找不到 AndroidManifest.xml")
    if not os.path.exists(BUILD_SCRIPT):
        sys.exit("找不到 tools/build_app.py")

    text, code, name = read_version()
    if args.no_bump:
        new_code, new_name = code, name
    else:
        new_code, new_name = bump_version(code, name, args.version, args.code)

    notes = args.notes
    if args.notes_file:
        notes = open(args.notes_file, encoding="utf-8").read().strip()
    if not notes:
        notes = "BetterDDT %s 更新（%s）%s" % (
            new_name, datetime.now().strftime("%Y-%m-%d"),
            "" if args.keep_model else "；本版不内置语音模型，首次使用请在 设置→语音设置 下载")

    print("版本：%s (code %s) → %s (code %s)" % (name, code, new_name, new_code))
    print("APK ：", APK)
    print("说明：", notes)

    if args.dry_run:
        print("dry-run：退出")
        return

    # 1) 写入新版本号
    write_version(text, new_code, new_name)

    # 2) 构建（默认排除语音模型）
    cmd = [sys.executable, BUILD_SCRIPT]
    if not args.keep_model:
        cmd.append("--no-model")
    run(cmd, cwd=ROOT)

    if not os.path.exists(APK):
        sys.exit("构建产物不存在：" + APK)

    # 3) 安全校验：发版包不应包含语音模型
    with zipfile.ZipFile(APK) as z:
        names = set(z.namelist())
    if not args.keep_model and MODEL_ENTRY in names:
        sys.exit("发版包里仍然包含语音模型，终止发布")
    size = os.path.getsize(APK)
    print("APK 大小：%.1f MB" % (size / 1048576.0))

    # 3.5) git 提交并推送（与本次发的版本对应）
    if not args.no_git:
        git_publish(new_name, notes)

    # 4) 上传 R2
    key = PREFIX + "v" + new_name + ".apk"
    url = BASE + "/android/download/" + new_name
    npx = shutil.which("npx") or "npx"
    run([npx, "wrangler", "r2", "object", "put", BUCKET + "/" + key,
         "--file=" + APK,
         "--content-type=application/vnd.android.package-archive",
         "--remote"], cwd=WORKER_DIR)

    # 5) 更新线上版本信息
    token = token_from(args)
    if not token:
        sys.exit("缺少上传 token（--token / DDT_UPLOAD_TOKEN / upload_token.txt）")
    meta = {"version": new_name, "key": key, "url": url, "notes": notes}
    data = json.dumps(meta, ensure_ascii=False).encode("utf-8")
    req = urllib.request.Request(
        BASE + "/android/release", data=data, method="PUT",
        headers={"Content-Type": "application/json; charset=utf-8",
                 "User-Agent": "Mozilla/5.0",
                 "X-Upload-Token": token})
    try:
        with urllib.request.urlopen(req, timeout=30) as resp:
            print("release:", resp.status, resp.read().decode("utf-8")[:200])
    except Exception as e:
        sys.exit("release 失败：" + str(e))

    # 6) 校验线上（Worker 对默认 UA 会 403，必须带浏览器 UA）
    req = urllib.request.Request(BASE + "/android/version",
                                 headers={"User-Agent": "Mozilla/5.0"})
    with urllib.request.urlopen(req, timeout=15) as resp:
        latest = json.loads(resp.read().decode("utf-8"))
    print("线上版本：", latest.get("version"), "|", latest.get("url"))
    if latest.get("version") != new_name:
        sys.exit("线上版本与预期不一致")
    print("发版完成：v%s（%.1f MB）" % (new_name, size / 1048576.0))


if __name__ == "__main__":
    main()
