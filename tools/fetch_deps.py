#!/usr/bin/env python3
"""手动解析 Flutter embedding 的 AndroidX 依赖（Gradle daemon 本机 TCP 被拦截时的绕行）。
从 Google Maven / Maven Central 拉 POM 递归解析 compile/runtime 依赖，下载 AAR/JAR 到 deps/。
"""
import os, re, sys, urllib.request, xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEPS = os.path.join(ROOT, "deps")
REPOS = ["https://dl.google.com/dl/android/maven2/",
         "https://repo.maven.apache.org/maven2/"]
NS = "{http://maven.apache.org/POM/4.0.0}"

SEEDS = [
    ("androidx.lifecycle", "lifecycle-common", "2.7.0"),
    ("androidx.lifecycle", "lifecycle-common-java8", "2.7.0"),
    ("androidx.lifecycle", "lifecycle-process", "2.7.0"),
    ("androidx.lifecycle", "lifecycle-runtime", "2.7.0"),
    ("androidx.fragment", "fragment", "1.7.1"),
    ("androidx.annotation", "annotation", "1.8.1"),
    ("androidx.tracing", "tracing", "1.2.0"),
    ("androidx.core", "core", "1.13.1"),
    ("androidx.window", "window-java", "1.2.0"),
    ("com.getkeepsafe.relinker", "relinker", "1.4.5"),
]

def path_of(g, a, v, ext):
    return f"{g.replace('.', '/')}/{a}/{v}/{a}-{v}.{ext}"

def fetch(rel):
    for repo in REPOS:
        try:
            with urllib.request.urlopen(repo + rel, timeout=60) as r:
                return r.read()
        except Exception:
            continue
    return None

def ver_key(v):
    parts = re.split(r"[.\-]", v)
    return tuple((0, int(p)) if p.isdigit() else (1, p) for p in parts)

def parse_pom(data):
    root = ET.fromstring(data)
    props = {}
    pel = root.find(f"{NS}properties")
    if pel is not None:
        for c in pel:
            props[c.tag.replace(NS, "")] = c.text or ""
    packaging = root.findtext(f"{NS}packaging") or "jar"
    deps = []
    for d in root.findall(f"{NS}dependencies/{NS}dependency"):
        g = d.findtext(f"{NS}groupId"); a = d.findtext(f"{NS}artifactId")
        v = d.findtext(f"{NS}version"); scope = d.findtext(f"{NS}scope") or "compile"
        typ = d.findtext(f"{NS}type") or "jar"
        if scope in ("test", "provided", "system") or not v:
            continue
        m = re.fullmatch(r"\$\{(.+)\}", v.strip())
        if m:
            v = props.get(m.group(1), v)
        if v.startswith("[") or v.startswith("("):
            v = v.strip("[]()").split(",")[0]
        deps.append((g.strip(), a.strip(), v.strip(), typ.strip()))
    return packaging.strip(), deps

def main():
    os.makedirs(DEPS, exist_ok=True)
    chosen = {}   # (g,a) -> v
    queue = list(SEEDS)
    packaging = {}
    while queue:
        g, a, v = queue.pop(0)
        key = (g, a)
        if key in chosen and ver_key(chosen[key]) >= ver_key(v):
            continue
        chosen[key] = v
        data = fetch(path_of(g, a, v, "pom"))
        if data is None:
            print("POM MISSING", g, a, v); continue
        pkg, deps = parse_pom(data)
        packaging[key] = pkg
        for dg, da, dv, _typ in deps:
            if (dg, da) not in chosen or ver_key(dv) > ver_key(chosen[(dg, da)]):
                queue.append((dg, da, dv))
    print(f"{len(chosen)} artifacts")
    for (g, a), v in sorted(chosen.items()):
        ext = "aar" if packaging.get((g, a)) == "aar" else "jar"
        out = os.path.join(DEPS, f"{a}-{v}.{ext}")
        if os.path.exists(out) and os.path.getsize(out) > 0:
            print("cached", out); continue
        data = fetch(path_of(g, a, v, ext))
        if data is None and ext == "jar":
            ext = "aar"; data = fetch(path_of(g, a, v, ext))
            out = os.path.join(DEPS, f"{a}-{v}.{ext}")
        if data is None:
            print("DOWNLOAD FAIL", g, a, v); sys.exit(1)
        open(out, "wb").write(data)
        print("got", os.path.basename(out), len(data))

if __name__ == "__main__":
    main()
