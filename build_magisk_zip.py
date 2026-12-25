#!/usr/bin/env python3
"""把热点调度脚本打包成 Magisk 模块 zip（可直接在 Magisk/KernelSU/APatch 中刷入）。"""
import os
import stat
import zipfile

ROOT = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(ROOT, "hotspot_sched_magisk_v1.0.zip")
FILES = [
    ("magisk/module.prop", "module.prop", 0o644),
    ("magisk/service.sh", "service.sh", 0o755),
    ("hotspot_schedule.sh", "hotspot_schedule.sh", 0o755),
    ("hotspot.conf", "hotspot.conf", 0o644),
]


def main():
    with zipfile.ZipFile(OUT, "w", zipfile.ZIP_DEFLATED) as zf:
        for src, dst, mode in FILES:
            path = os.path.join(ROOT, src)
            if not os.path.isfile(path):
                raise SystemExit(f"缺少文件: {path}")
            info = zipfile.ZipInfo(dst)
            info.external_attr = (stat.S_IFREG | mode) << 16
            info.compress_type = zipfile.ZIP_DEFLATED
            with open(path, "rb") as f:
                zf.writestr(info, f.read())
    print(f"已生成: {OUT} ({os.path.getsize(OUT)} B)")


if __name__ == "__main__":
    main()
