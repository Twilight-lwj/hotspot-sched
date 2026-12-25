#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
定时热点 App 本地打包脚本：不依赖 Gradle，纯 JDK + Android SDK build-tools。
流水线：aapt2 compile -> aapt2 link(含 assets) -> javac -> d8 -> 合并 classes.dex -> zipalign -> apksigner

用法：
    python3 build_apk.py
环境变量（可选）：
    JAVA_HOME         JDK 目录
    ANDROID_SDK       Android SDK 目录
    HS_KS_PASS        签名口令（默认读 keys/keystore.pass；都没有则随机生成并落盘）
"""
import hashlib
import os
import secrets
import shutil
import subprocess
import sys
import zipfile

VERSION_NAME = "1.7.0"
VERSION_CODE = 11
APP_NAME = "热点管理中枢"
PACKAGE = "com.hotspot.sched"
MIN_SDK = 28
TARGET_SDK = 35

ROOT = os.path.dirname(os.path.abspath(__file__))
BUILD = os.path.join(ROOT, "build")
APK_DIR = os.path.join(ROOT, "发行版")

JAVA_HOME = os.environ.get("JAVA_HOME") or os.path.expanduser(
    "~/.workbuddy/binaries/android-tools/jdk-17.0.21+9")
SDK_CANDIDATES = [
    os.environ.get("ANDROID_SDK", ""),
    os.path.expanduser("~/Android/Sdk"),
    os.path.expanduser("~/Android/android-sdk"),
]
ANDROID_SDK = next((p for p in SDK_CANDIDATES if p and os.path.isdir(p)), "")
if not ANDROID_SDK:
    raise SystemExit("找不到 Android SDK，请设置 ANDROID_SDK")

BUILD_TOOLS = ""
for ver in ("36.0.0", "35.0.0", "34.0.0"):
    cand = os.path.join(ANDROID_SDK, "build-tools", ver)
    if os.path.isdir(cand):
        BUILD_TOOLS = cand
        break
if not BUILD_TOOLS:
    raise SystemExit("找不到 build-tools（需要 34/35/36）")

PLATFORM_JAR = ""
for api in ("android-36", "android-35"):
    cand = os.path.join(ANDROID_SDK, "platforms", api, "android.jar")
    if os.path.isfile(cand):
        PLATFORM_JAR = cand
        break
if not PLATFORM_JAR:
    raise SystemExit("找不到 android.jar（需要 android-35/36 平台）")

KEYSTORE = os.path.join(ROOT, "keys", "hotspot-sched.keystore")
KEY_ALIAS = "hssched"
KEY_PASS_FILE = os.path.join(ROOT, "keys", "keystore.pass")

ENV = dict(os.environ)
ENV["JAVA_HOME"] = JAVA_HOME
ENV["PATH"] = os.path.join(JAVA_HOME, "bin") + os.pathsep + ENV.get("PATH", "")


def run(cmd, capture=False):
    if not capture:
        print("$ " + " ".join(cmd))
    r = subprocess.run(cmd, env=ENV, stdout=subprocess.PIPE if capture else None,
                       stderr=subprocess.STDOUT if capture else None, text=True)
    if capture:
        return r
    if r.returncode != 0:
        raise SystemExit("命令失败（退出码 %d）：%s" % (r.returncode, " ".join(cmd)))
    return r


def ensure_keystore():
    if os.path.isfile(KEYSTORE) and os.path.isfile(KEY_PASS_FILE):
        return open(KEY_PASS_FILE, encoding="utf-8").read().strip()
    os.makedirs(os.path.dirname(KEYSTORE), exist_ok=True)
    password = os.environ.get("HS_KS_PASS") or secrets.token_hex(16)
    run([os.path.join(JAVA_HOME, "bin", "keytool"), "-genkeypair", "-v",
         "-keystore", KEYSTORE, "-alias", KEY_ALIAS,
         "-keyalg", "RSA", "-keysize", "2048", "-validity", "10000",
         "-storepass", password, "-keypass", password,
         "-dname", "CN=HotspotSched, O=HotspotSched, C=CN"])
    with open(KEY_PASS_FILE, "w", encoding="utf-8") as f:
        f.write(password + "\n")
    os.chmod(KEY_PASS_FILE, 0o600)
    os.chmod(KEYSTORE, 0o600)
    return password


def sync_assets():
    """assets 里的调度脚本以仓库根的同名脚本为单一来源。"""
    src = os.path.join(ROOT, "..", "hotspot_schedule.sh")
    dst = os.path.join(ROOT, "assets", "hotspot_schedule.sh")
    if os.path.isfile(src):
        shutil.copyfile(src, dst)
    if not os.path.isfile(dst):
        raise SystemExit("缺少 assets/hotspot_schedule.sh")
    for need in ("index.html", "logic.js", "tokens/tokens.css",
                 "fonts/outfit/Outfit-Regular.ttf", "fonts/outfit/Outfit-Bold.ttf",
                 "fonts/nunito/Nunito-Regular.ttf", "fonts/nunito/Nunito-Bold.ttf"):
        if not os.path.isfile(os.path.join(ROOT, "assets", need)):
            raise SystemExit("缺少 assets/" + need)


def main():
    sync_assets()
    gen = os.path.join(BUILD, "gen")
    classes = os.path.join(BUILD, "classes")
    dex_dir = os.path.join(BUILD, "dex")
    for d in (gen, classes, dex_dir):
        shutil.rmtree(d, ignore_errors=True)
        os.makedirs(d, exist_ok=True)

    aapt2 = os.path.join(BUILD_TOOLS, "aapt2")
    d8 = os.path.join(BUILD_TOOLS, "d8")
    zipalign = os.path.join(BUILD_TOOLS, "zipalign")
    apksigner = os.path.join(BUILD_TOOLS, "apksigner")

    res_zip = os.path.join(BUILD, "res.zip")
    base_apk = os.path.join(BUILD, "base.apk")
    with_dex_apk = os.path.join(BUILD, "with-dex.apk")
    aligned_apk = os.path.join(BUILD, "aligned.apk")

    # 1) 编译资源
    run([aapt2, "compile", "--dir", os.path.join(ROOT, "res"), "-o", res_zip])

    # 2) 链接资源 + 清单 + assets，生成 R.java
    run([aapt2, "link",
         "-o", base_apk,
         "-I", PLATFORM_JAR,
         "--manifest", os.path.join(ROOT, "AndroidManifest.xml"),
         "-A", os.path.join(ROOT, "assets"),
         "--java", gen,
         "--auto-add-overlay",
         "--min-sdk-version", str(MIN_SDK),
         "--target-sdk-version", str(TARGET_SDK),
         "--version-code", str(VERSION_CODE),
         "--version-name", VERSION_NAME,
         res_zip])

    # 3) 编译 Java
    java_files = []
    for base in (os.path.join(ROOT, "java"), gen):
        for dirpath, _dirs, files in os.walk(base):
            for fn in files:
                if fn.endswith(".java"):
                    java_files.append(os.path.join(dirpath, fn))
    java_files.sort()
    run([os.path.join(JAVA_HOME, "bin", "javac"),
         "-encoding", "UTF-8", "--release", "8", "-nowarn",
         "-classpath", PLATFORM_JAR,
         "-d", classes] + java_files)

    # 4) d8 转 dex
    class_files = []
    for dirpath, _dirs, files in os.walk(classes):
        for fn in files:
            if fn.endswith(".class"):
                class_files.append(os.path.join(dirpath, fn))
    run([d8, "--release", "--min-api", str(MIN_SDK), "--lib", PLATFORM_JAR,
         "--output", dex_dir] + class_files)

    # 5) 把 classes.dex 放进 APK 根目录
    if os.path.exists(with_dex_apk):
        os.remove(with_dex_apk)
    shutil.copyfile(base_apk, with_dex_apk)
    with zipfile.ZipFile(with_dex_apk, "a", zipfile.ZIP_DEFLATED) as zf:
        zf.write(os.path.join(dex_dir, "classes.dex"), "classes.dex")

    # 6) 对齐
    run([zipalign, "-f", "-p", "4", with_dex_apk, aligned_apk])

    # 7) 签名
    password = ensure_keystore()
    os.makedirs(APK_DIR, exist_ok=True)
    out_apk = os.path.join(APK_DIR, "%s-%s.apk" % (APP_NAME, VERSION_NAME))
    run([apksigner, "sign",
         "--ks", KEYSTORE, "--ks-key-alias", KEY_ALIAS,
         "--ks-pass", "pass:" + password, "--key-pass", "pass:" + password,
         "--v4-signing-enabled", "false",
         "--out", out_apk, aligned_apk])

    # 8) 校验
    run([apksigner, "verify", "--verbose", "--print-certs", out_apk])
    badging = run([aapt2, "dump", "badging", out_apk], capture=True).stdout
    for line in badging.splitlines():
        if line.startswith(("package:", "sdkVersion", "targetSdkVersion",
                            "application-label:", "launchable-activity:", "uses-permission")):
            print("  " + line)

    # 9) 体积明细
    size = os.path.getsize(out_apk)
    sha = hashlib.sha256(open(out_apk, "rb").read()).hexdigest()
    print("\nAPK 体积明细：")
    with zipfile.ZipFile(out_apk) as zf:
        rows = sorted(((i.file_size, i.compress_size, i.filename) for i in zf.infolist()),
                      reverse=True)
        for raw, comp, name in rows:
            print("  %9d -> %8d  %s" % (raw, comp, name))
    print("\n打包完成：%s（%s 字节，%.1f KB）" % (out_apk, format(size, ","), size / 1024.0))
    print("SHA-256：%s" % sha)


if __name__ == "__main__":
    main()
