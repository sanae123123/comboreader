#!/usr/bin/env python3
"""把已构建的宿主 APK 和全部插件 APK 整理成一个可发布的 Release 目录。

产物：
  ComboReader-v<版本>-debug.apk           宿主
  ComboReader-plugin-<模块>-v<版本>.apk    每个插件一个
  plugin-updates.json                     检查更新插件读取的清单

用法（先执行 Gradle 构建）：
  python3 tools/prepare_release.py --tag v0.2.3
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import shutil
import sys
import xml.etree.ElementTree as ET
from datetime import datetime, timezone
from pathlib import Path
from typing import NoReturn

ROOT = Path(__file__).resolve().parents[1]
ANDROID = "{http://schemas.android.com/apk/res/android}"


def fail(message: str) -> NoReturn:
    print(f"错误：{message}", file=sys.stderr)
    raise SystemExit(1)


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def check_fresh(apk: Path, source: Path, label: str) -> None:
    if apk.stat().st_mtime + 1 < source.stat().st_mtime:
        fail(f"{label} APK 比 {source.relative_to(ROOT)} 旧，请重新运行 Gradle 构建")


def host_version() -> tuple[str, int]:
    text = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
    name = re.search(r'val appVersionName = "([^"]+)"', text)
    code = re.search(r"val appVersionCode = (\d+)", text)
    if not name or not code:
        fail("app/build.gradle.kts 里找不到 appVersionName / appVersionCode")
    return name.group(1), int(code.group(1))


def plugin_modules() -> list[str]:
    text = (ROOT / "settings.gradle.kts").read_text(encoding="utf-8")
    modules = re.findall(r'include\(":plugins:([^"]+)"\)', text)
    if not modules:
        fail("settings.gradle.kts 里没有找到 :plugins:* 模块")
    return modules


def plugin_meta(module: str) -> dict:
    manifest = ROOT / "plugins" / module / "src/main/AndroidManifest.xml"
    if not manifest.is_file():
        fail(f"找不到插件清单：{manifest}")
    tree = ET.parse(manifest)
    root = tree.getroot()
    package = (root.attrib.get("package") or "").strip()
    if not package:
        fail(f"{manifest} 缺少 package")
    version_code = int(root.attrib.get(ANDROID + "versionCode", "1"))
    version_name = (root.attrib.get(ANDROID + "versionName") or "1.0.0").strip()
    application = root.find("application")
    label = module
    if application is not None:
        raw_label = (application.attrib.get(ANDROID + "label") or "").strip()
        if raw_label and not raw_label.startswith("@"):
            label = raw_label
    return {
        "id": package,
        "module": module,
        "name": label,
        "versionCode": version_code,
        "versionName": version_name,
    }


def main() -> None:
    parser = argparse.ArgumentParser(description="准备 ComboReader GitHub Release 附件")
    parser.add_argument("--tag", required=True, help="Release tag，例如 v0.2.3")
    parser.add_argument(
        "--out",
        default=None,
        help="输出目录，默认 dist/release/<tag>",
    )
    parser.add_argument(
        "--host-apk",
        default=str(ROOT / "app/build/outputs/apk/debug/app-debug.apk"),
        help="宿主 debug APK 路径",
    )
    parser.add_argument(
        "--plugin-dir",
        default=str(ROOT / "build/outputs/plugin-apks/debug"),
        help="插件 APK 目录（aar2apk 的 debug 产物）",
    )
    args = parser.parse_args()

    tag = args.tag.strip()
    if not re.fullmatch(r"v[0-9A-Za-z._+-]+", tag):
        fail(f"tag 看起来不对：{tag}")
    out = Path(args.out).resolve() if args.out else ROOT / "dist" / "release" / tag
    host_apk = Path(args.host_apk).resolve()
    plugin_dir = Path(args.plugin_dir).resolve()
    if not host_apk.is_file():
        fail(f"找不到宿主 APK：{host_apk}（先运行 ./gradlew :app:assembleDebug）")
    if not plugin_dir.is_dir():
        fail(f"找不到插件 APK 目录：{plugin_dir}")

    version_name, version_code = host_version()
    check_fresh(host_apk, ROOT / "app/build.gradle.kts", "宿主")
    if tag.removeprefix("v") != version_name:
        print(
            f"提示：tag {tag} 与宿主版本 {version_name} 不一致；"
            "如果这是有意为之，请确认宿主版本号已经同步修改。",
            file=sys.stderr,
        )

    if out.exists():
        shutil.rmtree(out)
    out.mkdir(parents=True)

    host_name = f"ComboReader-v{version_name}-debug.apk"
    host_out = out / host_name
    shutil.copy2(host_apk, host_out)

    plugins = []
    seen_ids: set[str] = set()
    for module in plugin_modules():
        source = plugin_dir / f"{module}-debug.apk"
        if not source.is_file():
            fail(f"插件 {module} 没有构建产物：{source}")
        manifest = ROOT / "plugins" / module / "src/main/AndroidManifest.xml"
        check_fresh(source, manifest, f"插件 {module}")
        meta = plugin_meta(module)
        if meta["id"] in seen_ids:
            fail(f"插件包名重复：{meta['id']}")
        seen_ids.add(meta["id"])
        file_name = f"ComboReader-plugin-{module}-v{meta['versionName']}.apk"
        shutil.copy2(source, out / file_name)
        plugins.append(
            {
                "id": meta["id"],
                "module": module,
                "name": meta["name"],
                "versionCode": meta["versionCode"],
                "versionName": meta["versionName"],
                "apk": file_name,
                "size": (out / file_name).stat().st_size,
                "sha256": sha256(out / file_name),
            }
        )

    manifest = {
        "schema": 1,
        "release": tag,
        "generatedAt": datetime.now(timezone.utc)
        .replace(microsecond=0)
        .isoformat()
        .replace("+00:00", "Z"),
        "host": {
            "versionCode": version_code,
            "versionName": version_name,
            "apk": host_name,
            "size": host_out.stat().st_size,
            "sha256": sha256(host_out),
        },
        "plugins": plugins,
    }
    manifest_path = out / "plugin-updates.json"
    manifest_path.write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )

    print(f"输出目录：{out}")
    print(
        f"宿主：{host_name}  "
        f"{host_out.stat().st_size} 字节  sha256={manifest['host']['sha256']}"
    )
    for plugin in plugins:
        print(
            f"插件：{plugin['apk']}  "
            f"{plugin['size']} 字节  sha256={plugin['sha256']}  "
            f"({plugin['id']} {plugin['versionName']}#{plugin['versionCode']})"
        )
    print(f"清单：{manifest_path.name}（{len(plugins)} 个插件）")
    print("下一步：node tools/publish_release.mjs --staging " + str(out))


if __name__ == "__main__":
    main()
