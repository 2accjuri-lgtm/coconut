"""Yarn (1.21.11) -> Mojang: Uebersetzung fuer Mixin-Strings und den Access Widener.

migrateMappings (Loom) schreibt Java-Namen um, laesst aber manche Strings in Yarn stehen
(z. B. @At(target = "Lnet/minecraft/client/render/Camera;setPos(DDD)V") oder method = "update").
Die Tabellen kommen aus dem Loom-Cache (Yarn- und Mojang-tiny), verbunden ueber die offiziellen Namen.
"""
from __future__ import annotations

import glob
import os
import re
import sys
from pathlib import Path

LOOM_CACHE = Path.home() / ".gradle" / "caches" / "fabric-loom" / "1.21.11"


def die(msg: str) -> None:
    print(f"port: FEHLER: {msg}", file=sys.stderr)
    sys.exit(1)


# ---------------------------------------------------------------------------
class Tiny:
    """tiny v2 mit Namensraeumen official, intermediary, named."""

    def __init__(self, path: Path):
        self.cls: dict[str, str] = {}          # official -> named
        self.methods: dict[tuple[str, str, str], str] = {}  # (owner_off, name_off, desc_off) -> named
        self.fields: dict[tuple[str, str], str] = {}        # (owner_off, name_off) -> named
        owner = None
        with open(path, encoding="utf-8") as f:
            header = f.readline().rstrip("\n").split("\t")
            ns = header[3:]
            if ns[:1] != ["official"] or "named" not in ns:
                die(f"unerwartete Namensraeume in {path}: {ns}")
            ni = ns.index("named")
            for line in f:
                line = line.rstrip("\n")
                if not line:
                    continue
                if line[0] != "\t":
                    parts = line.split("\t")
                    if parts[0] == "c":
                        owner = parts[1]
                        self.cls[owner] = parts[1 + ni] or owner
                    continue
                if line.startswith("\t\t"):
                    continue  # Parameter, Kommentare
                parts = line[1:].split("\t")
                kind = parts[0]
                if kind == "m":
                    desc, names = parts[1], parts[2:]
                    self.methods[(owner, names[0], desc)] = names[ni] or names[0]
                elif kind == "f":
                    desc, names = parts[1], parts[2:]
                    self.fields[(owner, names[0])] = names[ni] or names[0]


class YarnToMojang:
    def __init__(self):
        yarn_p = LOOM_CACHE / "net.fabricmc.yarn.1_21_11.1.21.11+build.6-v2" / "mappings.tiny"
        moj = sorted(glob.glob(str(LOOM_CACHE / "loom.mappings.1_21_11.layered+hash.*-v2" / "mappings.tiny")),
                     key=os.path.getmtime)
        if not yarn_p.exists() or not moj:
            die("Mapping-Dateien im Loom-Cache fehlen - einmal `gradlew mojangSources` laufen lassen")
        self.yarn = Tiny(yarn_p)
        self.moj = Tiny(Path(moj[-1]))
        if self.moj.cls.get(next(k for k, v in self.yarn.cls.items() if v == "net/minecraft/util/math/RotationAxis")) != "com/mojang/math/Axis":
            die(f"{moj[-1]} ist nicht die Mojang-Zuordnung")
        self.y2off = {v: k for k, v in self.yarn.cls.items()}
        self.y2m = {v: self.moj.cls.get(k, k) for k, v in self.yarn.cls.items()}
        self.mojang_names = set(self.moj.cls.values())
        # Yarn-Methode (owner_off, name_yarn, desc_off) -> Mojang-Name; dazu name_yarn -> {mojang}
        self.m_by_owner: dict[tuple[str, str, str], str] = {}
        self.m_by_name: dict[tuple[str, str], set[str]] = {}
        for (owner, name_off, desc), named in self.yarn.methods.items():
            mname = self.moj.methods.get((owner, name_off, desc), name_off)
            self.m_by_owner[(owner, named, desc)] = mname
            self.m_by_name.setdefault((named, desc), set()).add(mname)
        self.f_by_owner: dict[tuple[str, str], str] = {}
        for (owner, name_off), named in self.yarn.fields.items():
            self.f_by_owner[(owner, named)] = self.moj.fields.get((owner, name_off), name_off)
        # je Klasse (offiziell): Mojang-Methodennamen und Yarn-Name -> [(off-Name, off-Desc)]
        self.moj_names_of: dict[str, set[str]] = {}
        for (owner, _n, _d), named in self.moj.methods.items():
            self.moj_names_of.setdefault(owner, set()).add(named)
        self.yarn_of: dict[str, dict[str, list[tuple[str, str]]]] = {}
        for (owner, name_off, desc), named in self.yarn.methods.items():
            self.yarn_of.setdefault(owner, {}).setdefault(named, []).append((name_off, desc))
        self.m2off = {v: k for k, v in self.moj.cls.items()}

    def selector(self, target_moj: str, sel: str) -> str:
        """Mixin-Selektor `name` / `name(desc)ret` einer Zielklasse (Mojang-Name) uebersetzen."""
        owner = self.m2off.get(target_moj)
        m = re.fullmatch(r"([\w$<>]+)(\(.*)?", sel)
        if not owner or not m or m.group(1).startswith("<"):
            return sel
        name, desc = m.group(1), m.group(2)
        if name in self.moj_names_of.get(owner, ()):
            return sel
        cands = self.yarn_of.get(owner, {}).get(name, [])
        if desc:
            d_off = re.sub(r"L([\w/$]+);", lambda mm: "L" + self.m2off.get(mm.group(1), mm.group(1)) + ";",
                           self.desc(desc))
            cands = [c for c in cands if c[1] == d_off]
        names = {self.moj.methods.get((owner, n, d), n) for n, d in cands}
        if len(names) != 1:
            return sel
        return next(iter(names)) + (desc or "")

    def is_yarn_class(self, name: str) -> bool:
        return name in self.y2m and name not in self.mojang_names

    def cls(self, name: str) -> str:
        return self.y2m.get(name, name)

    def desc(self, desc: str, to_off: bool = False) -> str:
        table = self.y2off if to_off else self.y2m
        return re.sub(r"L([\w/$]+);", lambda m: "L" + table.get(m.group(1), m.group(1)) + ";", desc)

    def member(self, owner_y: str, name: str, desc_y: str | None, field: bool) -> str:
        owner_off = self.y2off.get(owner_y)
        if field:
            return self.f_by_owner.get((owner_off, name), name) if owner_off else name
        if desc_y is None:
            return name
        d_off = self.desc(desc_y, to_off=True)
        if owner_off and (owner_off, name, d_off) in self.m_by_owner:
            return self.m_by_owner[(owner_off, name, d_off)]
        cands = self.m_by_name.get((name, d_off), set())
        return next(iter(cands)) if len(cands) == 1 else name


MEMBER_RE = re.compile(r"L([\w/$]+);([\w<>$]+)(\([^)\s\"]*\)[^\s\"]+|:[^\s\"]+)")
CLASS_DESC_RE = re.compile(r"L((?:net/minecraft|com/mojang)/[\w/$]+);")
DOTTED_RE = re.compile(r"\"((?:net\.minecraft|com\.mojang)\.[\w.$]+)\"")


def translate_strings(src: str, ym: YarnToMojang) -> tuple[str, int]:
    """Yarn-Reste in String-Literalen (Mixin-Ziele), die migrateMappings stehen laesst."""
    count = 0

    def member(m: re.Match) -> str:
        nonlocal count
        owner, name, rest = m.group(1), m.group(2), m.group(3)
        if not (ym.is_yarn_class(owner) or CLASS_DESC_RE.search(rest) and any(
                ym.is_yarn_class(c) for c in CLASS_DESC_RE.findall(rest))):
            return m.group(0)
        count += 1
        if rest.startswith(":"):
            new_name = ym.member(owner, name, None, field=True)
            return f"L{ym.cls(owner)};{new_name}:{ym.desc(rest[1:])}"
        new_name = name if name.startswith("<") else ym.member(owner, name, rest, field=False)
        return f"L{ym.cls(owner)};{new_name}{ym.desc(rest)}"

    def string_lit(m: re.Match) -> str:
        s = m.group(0)
        s2 = MEMBER_RE.sub(member, s)
        def cls(mm: re.Match) -> str:
            nonlocal count
            if ym.is_yarn_class(mm.group(1)):
                count += 1
                return "L" + ym.cls(mm.group(1)) + ";"
            return mm.group(0)
        return CLASS_DESC_RE.sub(cls, s2)

    out = re.sub(r"\"(?:[^\"\\\n]|\\.)*\"", string_lit, src)

    def dotted(m: re.Match) -> str:
        nonlocal count
        slash = m.group(1).replace(".", "/")
        if ym.is_yarn_class(slash):
            count += 1
            return '"' + ym.cls(slash).replace("/", ".") + '"'
        return m.group(0)

    out = DOTTED_RE.sub(dotted, out)

    # method = "name" bzw. {"a", "b(...)V"} der Zielklasse aus @Mixin(X.class)
    mt = re.search(r"@Mixin\(\s*(?:value\s*=\s*)?\{?\s*([\w.]+)\.class", out)
    if mt:
        imports = dict((m.group(1).rsplit(".", 1)[1], m.group(1))
                       for m in re.finditer(r"^import\s+([\w.]+);", out, re.M))
        parts = mt.group(1).split(".")
        if parts[0] in imports:
            target = imports[parts[0]].replace(".", "/") + "".join("$" + p for p in parts[1:])

            def sel(m: re.Match) -> str:
                nonlocal count
                new = ym.selector(target, m.group(2))
                if new != m.group(2):
                    count += 1
                return m.group(1) + new + '"'

            def method_attr(m: re.Match) -> str:
                return re.sub(r'(")([^"]+)"', sel, m.group(0))

            out = re.sub(r"\bmethod\s*=\s*(\{[^}]*\}|\"[^\"]*\")", method_attr, out)
    return out, count


def translate_aw(text: str, ym: YarnToMojang) -> str:
    out = []
    for line in text.split("\n"):
        parts = line.split("\t")
        if parts[0].startswith("accessWidener"):
            out.append("accessWidener\tv2\tofficial")
            continue
        if len(parts) >= 3 and parts[1] == "class":
            parts[2] = ym.cls(parts[2])
        elif len(parts) >= 5 and parts[1] in ("method", "field"):
            owner, name, desc = parts[2], parts[3], parts[4]
            if parts[1] == "method":
                parts[3] = name if name.startswith("<") else ym.member(owner, name, desc, field=False)
            else:
                parts[3] = ym.member(owner, name, None, field=True)
            parts[2] = ym.cls(owner)
            parts[4] = ym.desc(desc)
        out.append("\t".join(parts))
    return "\n".join(out)
