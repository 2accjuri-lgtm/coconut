#!/usr/bin/env python3
"""Coconut-Port: baut aus dem 1.21.11-Quelltext (Yarn) die Quellen fuer 26.1.2 und 26.2.

Kette:  src/main (Yarn, 1.21.11)
          -> Loom migrateMappings (Gradle-Task mojangSources) -> build/port/mojang-raw
          -> `port.py mojang`: Yarn-Reste in Strings uebersetzen, Ressourcen + Access Widener
             auf Mojang-Namen -> build/port/mojang/src/main
          -> `port.py gen 26.1.2`: Regeln + Ausschluesse + Overlay (3-Wege-Merge)
             -> versions/26.1.2/work/src/main
          -> `port.py gen 26.2`: dasselbe mit versions/26.1.2/work als Eingabe
             -> versions/26.2/work/src/main

Alle drei Jars:  ./gradlew allJars  (in Coconut-clean)  ->  build/dist/

Je Version liegen in versions/<v>/:
  rules.txt    Regeln, die auf jede erzeugte Datei wirken (eine pro Zeile, # = Kommentar):
                 rename <Regex> => <Ersatz>           Pfad unter src/main umbenennen (.vsh -> .vert)
                 java   <Regex> => <Ersatz>           in allen .java-Dateien ersetzen
                 text   <Glob> <Regex> => <Ersatz>    in passenden Ressourcen ersetzen
               Fuer API-Unterschiede, die immer gleich aussehen (GuiGraphics -> GuiGraphicsExtractor).
  exclude.txt  Dateien, die es in der Version nicht gibt (pflegt `save`)
  overlay/     die angepasste Fassung jeder abweichenden Datei
  base/        die automatisch erzeugte Fassung, aus der overlay/ entstanden ist
               (fehlt sie, ist die Datei nur in dieser Version vorhanden)
Beim Erzeugen wird je Datei  overlay  +  (erzeugt_jetzt - base)  per `git merge-file` gemischt.
Neue Funktionen im 1.21.11-Code kommen so von selbst mit; nur wo sich beide Seiten an
derselben Stelle aendern, gibt es einen Konflikt (Markierungen in der Datei, Build bricht ab).

Bricht `allJars` ab (Konflikt, Compile-Fehler oder MixinCheck-Fehler in 26.x):
  1. in versions/<v>/work/src/main die Stelle fuer die Version anpassen
     (wiederkehrende Umbenennung lieber als Regel in rules.txt, dann `port.py gen <v> --force`)
  2. ./gradlew -p versions/<v> build          baut + prueft Mixins gegen das echte Minecraft
  3. ./gradlew -p versions/<v> runAudit       Client kurz starten, alle Mixins erzwingen (optional)
  4. python versions/tools/port.py save <v>   Aenderungen festhalten, danach wieder allJars
  26.2 baut auf 26.1.2 auf: erst 26.1.2 fertig machen und speichern, dann `port.py gen 26.2`.

Befehle:
  port.py gen <v>        work/ neu erzeugen (bricht ab, wenn work/ ungespeicherte Aenderungen hat)
  port.py save <v>       Aenderungen in work/ als overlay/base/exclude speichern
  port.py status <v>     zeigen, welche Dateien von der automatischen Fassung abweichen
"""
from __future__ import annotations

import argparse
import fnmatch
import hashlib
import json
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

from mappings import YarnToMojang, translate_aw, translate_strings

HERE = Path(__file__).resolve().parent
VERSIONS = HERE.parent
ROOT = VERSIONS.parent
PORT_BUILD = ROOT / "build" / "port"
MOJANG_RAW = PORT_BUILD / "mojang-raw"
MOJANG = PORT_BUILD / "mojang" / "src" / "main"

# Reihenfolge der Kette: Version -> Eingabe
CHAIN = {
    "26.1.2": "mojang",
    "26.2": "26.1.2",
}

TEXT_EXT = {
    ".java", ".json", ".accesswidener", ".vsh", ".fsh", ".vert", ".frag", ".glsl",
    ".properties", ".txt", ".mcmeta", ".md", ".lang",
}


def die(msg: str) -> None:
    print(f"port: FEHLER: {msg}", file=sys.stderr)
    sys.exit(1)


def is_text(rel: str) -> bool:
    return Path(rel).suffix.lower() in TEXT_EXT


def read_tree(root: Path) -> dict[str, bytes]:
    out: dict[str, bytes] = {}
    if not root.exists():
        return out
    for p in sorted(root.rglob("*")):
        if p.is_file():
            rel = p.relative_to(root).as_posix()
            data = p.read_bytes()
            if is_text(rel):
                data = data.replace(b"\r\n", b"\n")
            out[rel] = data
    return out


def write_tree(root: Path, files: dict[str, bytes]) -> None:
    if root.exists():
        shutil.rmtree(root)
    for rel, data in files.items():
        p = root / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_bytes(data)


def sha(data: bytes) -> str:
    return hashlib.sha1(data).hexdigest()


def cmd_mojang(args) -> None:
    """build/port/mojang-raw (+ Ressourcen) -> build/port/mojang/src/main"""
    raw = Path(args.raw) if args.raw else MOJANG_RAW
    res = Path(args.res) if args.res else ROOT / "src" / "main" / "resources"
    out = Path(args.out) if args.out else MOJANG
    if not raw.exists():
        die(f"{raw} fehlt - zuerst `gradlew mojangSources`")
    ym = YarnToMojang()
    files: dict[str, bytes] = {}
    fixed = 0
    for rel, data in read_tree(raw).items():
        if rel.endswith(".java"):
            text, n = translate_strings(data.decode("utf-8"), ym)
            fixed += n
            data = text.encode("utf-8")
        files["java/" + rel] = data
    for rel, data in read_tree(res).items():
        if rel.endswith(".accesswidener"):
            data = translate_aw(data.decode("utf-8"), ym).encode("utf-8")
        files["resources/" + rel] = data
    write_tree(out, files)
    print(f"port: Mojang-Stufe -> {out} ({len(files)} Dateien, {fixed} Yarn-Reste in Strings uebersetzt)")


# ---------------------------------------------------------------------------
# Regeln, Ausschluesse, Overlay
# ---------------------------------------------------------------------------
def load_rules(vdir: Path):
    renames, java, text = [], [], []
    p = vdir / "rules.txt"
    if p.exists():
        for n, line in enumerate(p.read_text(encoding="utf-8").splitlines(), 1):
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            kind, _, rest = line.partition(" ")
            rest = rest.strip()
            glob_pat = None
            if kind == "text":
                glob_pat, _, rest = rest.partition(" ")
                rest = rest.strip()
            if " => " not in rest:
                die(f"{p}:{n}: ' => ' fehlt")
            pat, repl = (s.strip() for s in rest.split(" => ", 1))
            if repl == '""':
                repl = ""
            rx = re.compile(pat, re.M)
            if kind == "rename":
                renames.append((rx, repl))
            elif kind == "java":
                java.append((rx, repl))
            elif kind == "text":
                text.append((glob_pat, rx, repl))
            else:
                die(f"{p}:{n}: unbekannte Art '{kind}' (rename/java/text)")
    return renames, java, text


def load_list(p: Path) -> list[str]:
    if not p.exists():
        return []
    return [l.strip() for l in p.read_text(encoding="utf-8").splitlines() if l.strip() and not l.startswith("#")]


def input_dir(ver: str) -> Path:
    src = CHAIN[ver]
    return MOJANG if src == "mojang" else VERSIONS / src / "work" / "src" / "main"


def generate(inp: dict[str, bytes], vdir: Path) -> dict[str, bytes]:
    renames, java, text = load_rules(vdir)
    out: dict[str, bytes] = {}
    for rel, data in inp.items():
        new_rel = rel
        for rx, repl in renames:
            new_rel = rx.sub(repl, new_rel)
        if is_text(new_rel):
            s = data.decode("utf-8")
            if new_rel.endswith(".java"):
                for rx, repl in java:
                    s = rx.sub(repl, s)
            for g, rx, repl in text:
                if fnmatch.fnmatch(new_rel, g) or fnmatch.fnmatch(Path(new_rel).name, g):
                    s = rx.sub(repl, s)
            data = s.encode("utf-8")
        out[new_rel] = data
    return out


def merge3(ours: bytes, base: bytes, theirs: bytes, rel: str) -> tuple[bytes, int]:
    with tempfile.TemporaryDirectory() as td:
        o, b, t = Path(td, "ours"), Path(td, "base"), Path(td, "theirs")
        o.write_bytes(ours)
        b.write_bytes(base)
        t.write_bytes(theirs)
        r = subprocess.run(["git", "merge-file", "-p", "-L", f"{rel} (Version)", "-L", "base",
                            "-L", f"{rel} (neu erzeugt)", str(o), str(b), str(t)],
                           capture_output=True)
        if r.returncode < 0 or r.returncode > 127:
            die(f"git merge-file fehlgeschlagen fuer {rel}: {r.stderr.decode(errors='replace')}")
        return r.stdout, r.returncode


def manifest_path(vdir: Path) -> Path:
    return vdir / ".gen" / "manifest.json"


def work_dirty(vdir: Path) -> list[str]:
    mp = manifest_path(vdir)
    work = vdir / "work" / "src" / "main"
    if not work.exists():
        return []
    if not mp.exists():
        return ["(kein Manifest)"]
    man = json.loads(mp.read_text(encoding="utf-8"))
    cur = {rel: sha(d) for rel, d in read_tree(work).items()}
    return sorted(k for k in set(man) | set(cur) if man.get(k) != cur.get(k))


def cmd_gen(args) -> None:
    ver = args.version
    vdir = VERSIONS / ver
    if ver not in CHAIN:
        die(f"unbekannte Version {ver}")
    dirty = work_dirty(vdir)
    if dirty and not args.force:
        die(f"{ver}: work/ hat ungespeicherte Aenderungen ({', '.join(dirty[:8])}"
            f"{' ...' if len(dirty) > 8 else ''}) - erst `port.py save {ver}` oder --force")
    inp_dir = Path(args.input) if args.input else input_dir(ver)
    if not inp_dir.exists():
        die(f"Eingabe {inp_dir} fehlt")
    gen = generate(read_tree(inp_dir), vdir)
    write_tree(vdir / ".gen" / "src" / "main", gen)

    exclude = set(load_list(vdir / "exclude.txt"))
    overlay = read_tree(vdir / "overlay" / "src" / "main")
    base = read_tree(vdir / "base" / "src" / "main")
    out = {k: v for k, v in gen.items() if k not in exclude}
    conflicts, merged, dropped, gone_excl = [], [], [], []
    for rel in sorted(exclude):
        if rel not in gen:
            gone_excl.append(rel)
    for rel, ours in overlay.items():
        theirs = gen.get(rel)
        b = base.get(rel)
        if b is None:
            out[rel] = ours  # nur in dieser Version
            continue
        if theirs is None:
            dropped.append(rel)  # im 1.21.11-Code geloescht
            out.pop(rel, None)
            continue
        if theirs == b:
            out[rel] = ours
            continue
        if not is_text(rel):
            out[rel] = ours
            print(f"port: {ver}: Binaerdatei {rel} hat sich geaendert - behalte Versions-Fassung")
            continue
        data, n = merge3(ours, b, theirs, rel)
        out[rel] = data
        merged.append(rel)
        if n:
            conflicts.append(f"{rel} ({n})")
    work = vdir / "work" / "src" / "main"
    write_tree(work, out)
    manifest_path(vdir).write_text(json.dumps({k: sha(v) for k, v in out.items()}, indent=0, sort_keys=True),
                                   encoding="utf-8")
    print(f"port: {ver}: {len(out)} Dateien -> {work.relative_to(ROOT)} "
          f"({len(overlay)} angepasst, davon {len(merged)} mit neuen 1.21.11-Aenderungen gemischt)")
    for rel in dropped:
        print(f"port: {ver}: {rel} gibt es im 1.21.11-Code nicht mehr - Versions-Fassung verworfen")
    for rel in gone_excl:
        print(f"port: {ver}: Ausschluss {rel} trifft nichts mehr")
    if conflicts:
        print(f"port: {ver}: KONFLIKTE in {len(conflicts)} Datei(en) - in work/ aufloesen, dann `port.py save {ver}`:",
              file=sys.stderr)
        for c in conflicts:
            print("   " + c, file=sys.stderr)
        sys.exit(2)


def cmd_save(args) -> None:
    ver = args.version
    vdir = VERSIONS / ver
    gen = read_tree(vdir / ".gen" / "src" / "main")
    work = read_tree(vdir / "work" / "src" / "main")
    if not gen or not work:
        die(f"{ver}: erst `port.py gen {ver}`")
    for rel, data in work.items():
        if is_text(rel) and (b"<<<<<<< " in data and b">>>>>>> " in data):
            die(f"{ver}: {rel} enthaelt noch Konfliktmarkierungen")
    overlay, base = {}, {}
    for rel, data in work.items():
        g = gen.get(rel)
        if g is None:
            overlay[rel] = data
        elif g != data:
            overlay[rel] = data
            base[rel] = g
    exclude = sorted(rel for rel in gen if rel not in work)
    write_tree(vdir / "overlay" / "src" / "main", overlay)
    write_tree(vdir / "base" / "src" / "main", base)
    (vdir / "exclude.txt").write_text(
        "# Dateien aus der erzeugten Fassung, die es in dieser Version nicht gibt (pflegt port.py save)\n"
        + "".join(r + "\n" for r in exclude), encoding="utf-8")
    manifest_path(vdir).write_text(json.dumps({k: sha(v) for k, v in work.items()}, indent=0, sort_keys=True),
                                   encoding="utf-8")
    added = len(overlay) - len(base)
    print(f"port: {ver}: gespeichert - {len(base)} angepasste Dateien, {added} nur in {ver}, "
          f"{len(exclude)} ausgeschlossen")


def cmd_status(args) -> None:
    ver = args.version
    vdir = VERSIONS / ver
    overlay = read_tree(vdir / "overlay" / "src" / "main")
    base = read_tree(vdir / "base" / "src" / "main")
    rows = []
    for rel, data in overlay.items():
        b = base.get(rel)
        if b is None:
            rows.append((10**9, rel, "nur in dieser Version"))
            continue
        if not is_text(rel):
            rows.append((0, rel, "binaer"))
            continue
        with tempfile.TemporaryDirectory() as td:
            pb, po = Path(td, "b"), Path(td, "o")
            pb.write_bytes(b)
            po.write_bytes(data)
            r = subprocess.run(["git", "diff", "--no-index", "--numstat", str(pb), str(po)], capture_output=True,
                               text=True)
            parts = (r.stdout.split() + ["0", "0"])[:2]
            plus, minus = (int(x) if x.isdigit() else 0 for x in parts)
        rows.append((plus + minus, rel, f"+{plus} -{minus}"))
    for _, rel, info in sorted(rows, reverse=True):
        print(f"{info:>24}  {rel}")
    print(f"{len(rows)} Dateien, Ausschluesse: {len(load_list(vdir / 'exclude.txt'))}")
    dirty = work_dirty(vdir)
    if dirty:
        print(f"ungespeichert in work/: {len(dirty)} Datei(en)")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    m = sub.add_parser("mojang", help="Mojang-Stufe aus build/port/mojang-raw bauen")
    m.add_argument("--raw")
    m.add_argument("--res")
    m.add_argument("--out")
    m.set_defaults(fn=cmd_mojang)
    g = sub.add_parser("gen", help="work/ einer Version erzeugen")
    g.add_argument("version")
    g.add_argument("--force", action="store_true", help="ungespeicherte Aenderungen in work/ verwerfen")
    g.add_argument("--input", help="andere Eingabe statt der Kette (nur zum Einrichten)")
    g.set_defaults(fn=cmd_gen)
    s = sub.add_parser("save", help="Aenderungen in work/ speichern")
    s.add_argument("version")
    s.set_defaults(fn=cmd_save)
    st = sub.add_parser("status", help="abweichende Dateien zeigen")
    st.add_argument("version")
    st.set_defaults(fn=cmd_status)
    args = ap.parse_args()
    args.fn(args)


if __name__ == "__main__":
    main()
