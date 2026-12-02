#!/usr/bin/env python3
"""
Builds Vault's built-in logo library (app/src/main/assets/logos/) from the Simple Icons npm package.

    python3 -I tools/logos.py path/to/unpacked/simple-icons/package

Keeps icons with no license of their own or a public-domain one (CC0, Unlicense); the others are left out.
Writes two files:
  index.tsv  slug, title, brand colour, search keys (letters and digits only, comma separated)
  paths.tsv  slug, the icon's SVG path (24 x 24)
"""
import json
import os
import re
import sys

FREE = {"CC0-1.0", "Unlicense"}


def norm(s):
    return re.sub(r"[^a-z0-9]", "", s.lower())


def main(pkg, out):
    icons = json.load(open(os.path.join(pkg, "data", "simple-icons.json"), encoding="utf-8"))
    os.makedirs(out, exist_ok=True)
    kept = skipped = 0
    with open(os.path.join(out, "index.tsv"), "w", encoding="utf-8", newline="\n") as index, \
         open(os.path.join(out, "paths.tsv"), "w", encoding="utf-8", newline="\n") as paths:
        for e in sorted(icons, key=lambda e: e["slug"]):
            lic = e.get("license")
            if lic and lic.get("type") not in FREE:
                skipped += 1
                continue
            svg = open(os.path.join(pkg, "icons", e["slug"] + ".svg"), encoding="utf-8").read()
            ds = re.findall(r'<path d="([^"]+)"', svg)
            if len(ds) != 1 or 'viewBox="0 0 24 24"' not in svg:
                skipped += 1
                continue
            aliases = e.get("aliases", {})
            names = [e["title"], e["slug"]] + aliases.get("aka", []) + list(aliases.get("loc", {}).values())
            keys = []
            for n in names:
                k = norm(n)
                if k and k not in keys:
                    keys.append(k)
            title = e["title"].replace("\t", " ")
            index.write(f'{e["slug"]}\t{title}\t{e["hex"]}\t{",".join(keys)}\n')
            paths.write(f'{e["slug"]}\t{ds[0]}\n')
            kept += 1
    print(f"kept {kept}, left out {skipped}")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2] if len(sys.argv) > 2 else "app/src/main/assets/logos")
