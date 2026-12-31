#!/usr/bin/env python3
"""把 deps/*.aar 的 AndroidManifest 条目合并进主 Manifest（手动替代 AGP manifest merger）。
只合并 uses-permission 与 application 子元素（provider/activity/service/receiver/meta-data），
按 android:name 去重，主 Manifest 已有的优先。"""
import glob, os, sys, zipfile
import xml.etree.ElementTree as ET

A = "{http://schemas.android.com/apk/res/android}"
ET.register_namespace("android", "http://schemas.android.com/apk/res/android")

def main(src, deps_dir, out, app_id="com.jamie.prowl"):
    tree = ET.parse(src)
    root = tree.getroot()
    app = root.find("application")
    have_perm = {e.get(f"{A}name") for e in root.findall("uses-permission")}
    have_comp = {}
    for e in app:
        n = e.get(f"{A}name")
        if n:
            have_comp[(e.tag, n)] = e
    added = []
    for aar in sorted(glob.glob(os.path.join(deps_dir, "*.aar"))):
        with zipfile.ZipFile(aar) as z:
            try:
                data = z.read("AndroidManifest.xml")
            except KeyError:
                continue
        lib = ET.fromstring(data)
        for e in lib.findall("uses-permission"):
            n = e.get(f"{A}name")
            if n and n not in have_perm:
                root.insert(0, e)
                have_perm.add(n)
                added.append(f"permission {n}")
        lib_app = lib.find("application")
        if lib_app is None:
            continue
        for e in lib_app:
            n = e.get(f"{A}name")
            key = (e.tag, n)
            if n and key in have_comp:
                # startup provider 等：把子 meta-data 并入已有元素
                existing = have_comp[key]
                have_child = {c.get(f"{A}name") for c in existing}
                for c in e:
                    if c.get(f"{A}name") not in have_child:
                        existing.append(c)
                continue
            app.append(e)
            if n:
                have_comp[key] = e
            added.append(f"{e.tag} {n}")
    data = ET.tostring(root, encoding="unicode").replace("${applicationId}", app_id)
    open(out, "w", encoding="utf-8").write('<?xml version="1.0" encoding="utf-8"?>\n' + data)
    print("merged:", "; ".join(added) if added else "(none)")

if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2], sys.argv[3],
         sys.argv[4] if len(sys.argv) > 4 else "com.jamie.prowl")
