#!/usr/bin/env python3
"""Build assets/emoji.tsv (shortcode<TAB>emoji, in emoji-data sort order) from iamcal/emoji-data emoji.json."""
import json, sys
src = sys.argv[1] if len(sys.argv) > 1 else "data/emoji.json"
out = sys.argv[2] if len(sys.argv) > 2 else "assets/emoji.tsv"
data = sorted(json.load(open(src)), key=lambda e: e["sort_order"])
seen, rows = set(), []
for e in data:
    if not e.get("has_img_google"):
        continue  # not in Noto Color Emoji -> would render as tofu
    ch = "".join(chr(int(cp, 16)) for cp in e["unified"].split("-"))
    for n in e["short_names"]:
        if n not in seen:
            seen.add(n); rows.append(f"{n}\t{ch}")
open(out, "w", encoding="utf-8").write("\n".join(rows) + "\n")
print(f"{len(rows)} shortcodes -> {out}")
