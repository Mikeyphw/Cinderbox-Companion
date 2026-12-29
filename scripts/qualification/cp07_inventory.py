#!/usr/bin/env python3
"""Read-only CP pack audit. Reports aggregates and hashes; never copies pack contents."""
import argparse
import collections
import hashlib
import json
import pathlib
import re
import struct
import xml.etree.ElementTree as ET

CP = "pathoschild.contentpatcher"
MAX_JSON = 16 * 1024 * 1024
TOKEN = re.compile(r'"(?:\\.|[^"\\])*"|//[^\r\n]*|/\*.*?\*/', re.S)
TRAILING = re.compile(r'"(?:\\.|[^"\\])*"|,(?=\s*[}\]])', re.S)


def read_json(path):
    if path.stat().st_size > MAX_JSON:
        raise ValueError("oversize")
    source = path.read_text(encoding="utf-8-sig")
    clean = TOKEN.sub(lambda m: m[0] if m[0].startswith('"') else " ", source)
    clean = TRAILING.sub(lambda m: m[0] if m[0].startswith('"') else "", clean)
    duplicates = 0
    def pairs(items):
        nonlocal duplicates
        obj = {}
        for k, v in items:
            if k in obj:
                duplicates += 1
            obj[k] = v
        return obj
    def reject(value):
        raise ValueError("nonstandard JSON number")
    return json.loads(clean, object_pairs_hook=pairs, parse_constant=reject), duplicates


def files(root):
    return sorted((p for p in root.rglob("*") if p.is_file() and not p.is_symlink()
                   and p.resolve().is_relative_to(root.resolve())), key=lambda p: p.relative_to(root).as_posix())


def digest_tree(root, paths):
    h = hashlib.sha256()
    for p in paths:
        rel = p.relative_to(root).as_posix().encode()
        h.update(len(rel).to_bytes(4, "big"))
        h.update(rel)
        with p.open("rb") as f:
            h.update(hashlib.file_digest(f, "sha256").digest())
    return h.hexdigest()


def token_count(value):
    if isinstance(value, str):
        return value.count("{{")
    if isinstance(value, list):
        return sum(map(token_count, value))
    if isinstance(value, dict):
        return sum(token_count(k) + token_count(v) for k, v in value.items())
    return 0


def static_text(v):
    return isinstance(v, str) and "{{" not in v and "}}" not in v


def potential_cp05(patch):
    target = patch.get("Target")
    if not static_text(target) or not all(t.strip().lower().startswith(
            ("data/", "characters/dialogue/", "characters/schedules/", "strings/"))
            for t in target.split(",")):
        return False
    if any(k in patch for k in ("FromFile", "TargetField", "MoveEntries", "TextOperations")):
        return False
    entries, fields = patch.get("Entries"), patch.get("Fields")
    if isinstance(entries, dict) and entries and not fields:
        return all(static_text(k) and (v is None or static_text(v)) for k, v in entries.items())
    if isinstance(fields, dict) and fields and not entries:
        return all(static_text(k) and isinstance(v, dict) and v and
                   all(i.isascii() and i.isdecimal() and static_text(s) for i, s in v.items())
                   for k, v in fields.items())
    return False


def png_info(path, stats):
    with path.open("rb") as f:
        head = f.read(33)
        if len(head) != 33 or head[:8] != b"\x89PNG\r\n\x1a\n" or head[12:16] != b"IHDR":
            raise ValueError("PNG header")
        w, h, depth, kind = struct.unpack(">IIBB", head[16:26])
        if not w or not h:
            raise ValueError("PNG dimensions")
        stats["png_pixels"] += w*h
        stats["max_png_pixels"] = max(stats["max_png_pixels"], w*h)
        stats["max_png_width"] = max(stats["max_png_width"], w)
        stats["max_png_height"] = max(stats["max_png_height"], h)
        alpha = kind in (4, 6)
        while not alpha:
            chunk = f.read(8)
            if len(chunk) != 8:
                break
            length, tag = struct.unpack(">I4s", chunk)
            if tag == b"tRNS":
                alpha = True
                break
            if tag in (b"IDAT", b"IEND"):
                break
            f.seek(length + 4, 1)
        stats["png_alpha_capable" if alpha else "png_no_alpha_channel"] += 1
    # Optional actual whole-image opacity; never implies all patch regions qualify.
    try:
        from PIL import Image
    except ImportError:
        return
    if w*h > 16_000_000:
        stats["png_opacity_unchecked"] += 1
        return
    with Image.open(path) as im:
        if alpha:
            lo, hi = im.convert("RGBA").getchannel("A").getextrema()
        else:
            im.verify()
            lo = hi = 255
        stats["png_decoded"] += 1
        if lo == 255:
            stats["png_fully_opaque"] += 1
        elif hi == 0:
            stats["png_fully_transparent"] += 1
        else:
            stats["png_mixed_or_partial_alpha"] += 1


def audit_component(root, manifest):
    paths = files(root)
    stats = collections.Counter()
    actions, suffixes = collections.Counter(), collections.Counter()
    docs = {}
    for p in paths:
        suffix = p.suffix.lower()
        suffixes[suffix or "(none)"] += 1
        stats["bytes"] += p.stat().st_size
        try:
            if suffix == ".json":
                doc, dup = read_json(p)
                stats["json_parsed"] += 1
                stats["json_duplicate_keys"] += dup
                if dup:
                    stats["json_duplicate_files"] += 1
                if isinstance(doc, dict) and isinstance(doc.get("Changes"), list):
                    docs[p.resolve()] = doc
                    stats["change_documents"] += 1
            elif suffix == ".png":
                png_info(p, stats)
            elif suffix == ".tmx":
                if p.stat().st_size > MAX_JSON:
                    raise ValueError("oversize TMX")
                tree = ET.parse(p).getroot()
                width, height = int(tree.get("width", "0")), int(tree.get("height", "0"))
                stats["tmx_parsed"] += 1
                stats["map_cells"] += width*height
                stats["max_map_cells"] = max(stats["max_map_cells"], width*height)
                stats["map_layers"] += sum(1 for _ in tree.iter("layer"))
                stats["map_tilesheets"] += sum(1 for _ in tree.iter("tileset"))
                for prop in tree.iter("property"):
                    if prop.get("name", "").lower() in ("warp", "npcwarp"):
                        stats["map_warp_properties"] += 1
        except (OSError, ValueError, ET.ParseError, SyntaxError, OverflowError, RecursionError):
            stats[suffix.lstrip(".") + "_errors"] += 1
    root_doc = (root / "content.json").resolve()
    reachable, active = set(), set()
    def visit(path, depth=0):
        if path in active:
            stats["include_cycles"] += 1
            return
        if depth > 128:
            stats["include_depth_limit"] += 1
            return
        if path in reachable:
            return
        if path not in docs:
            stats["include_unresolved_static"] += 1
            return
        reachable.add(path)
        active.add(path)
        stats["max_static_include_depth"] = max(stats["max_static_include_depth"], depth)
        for patch in docs[path]["Changes"]:
            if not isinstance(patch, dict):
                stats["nonobject_patch"] += 1
                continue
            action = patch.get("Action", "")
            if isinstance(action, str) and action.lower() == "include":
                source = patch.get("FromFile")
                if not static_text(source):
                    stats["include_dynamic_or_nonstring"] += 1
                    continue
                for item in source.split(","):
                    candidate = (root / item.strip().replace("\\", "/")).resolve()
                    if candidate.is_relative_to(root.resolve()):
                        visit(candidate, depth+1)
                    else:
                        stats["include_outside_root"] += 1
        active.remove(path)
    visit(root_doc)
    # All physical change documents, including dynamic/unreferenced includes; count each once.
    for path, doc in docs.items():
        for patch in doc["Changes"]:
            if not isinstance(patch, dict):
                continue
            action = patch.get("Action")
            action = action if isinstance(action, str) and action in ("Load", "Include", "EditData", "EditImage", "EditMap") else "Other"
            actions[action] += 1
            stats["patches"] += 1
            stats["static_reachable_patches"] += path in reachable
            stats["conditional_patches"] += bool(patch.get("When"))
            tokens = token_count(patch)
            stats["token_markers"] += tokens
            stats["tokenized_patches"] += bool(tokens)
            if action == "EditData":
                stats["cp05_static_shape_candidates"] += potential_cp05(patch)
            if action == "EditImage":
                stats["image_overlay_declared"] += str(patch.get("PatchMode", "")).lower() == "overlay"
            if action == "EditMap":
                stats["map_patch_with_warps"] += bool(patch.get("AddWarps"))
    stats["static_reachable_documents"] = len(reachable)
    stats["other_change_documents"] = len(docs)-len(reachable)
    return {"id": manifest["UniqueID"], "version": manifest.get("Version"),
            "format": docs.get(root_doc, {}).get("Format"), "sha256_tree": digest_tree(root, paths),
            "file_types": dict(sorted(suffixes.items())), "actions": dict(sorted(actions.items())),
            "metrics": dict(sorted(stats.items()))}


def audit(root):
    root = root.resolve()
    manifests, components = [], []
    failures = 0
    for path in files(root):
        if path.name.lower() != "manifest.json":
            continue
        try:
            manifest, _ = read_json(path)
            pack = manifest.get("ContentPackFor") or {}
            mid = manifest.get("UniqueID")
            if not isinstance(mid, str) or not mid:
                raise ValueError("manifest ID")
            target = pack.get("UniqueID", "") if isinstance(pack, dict) else ""
            manifests.append({"id": mid, "version": manifest.get("Version"), "for": target})
            if target.lower() == CP:
                components.append(audit_component(path.parent, manifest))
        except (OSError, ValueError, AttributeError, TypeError, RecursionError):
            failures += 1
    total, actions = collections.Counter(), collections.Counter()
    for component in components:
        for k, v in component["metrics"].items():
            total[k] = max(total[k], v) if k.startswith("max_") else total[k] + v
        actions.update(component["actions"])
    return {"name": root.name, "manifests": manifests, "manifest_errors": failures,
            "cp_components": components, "metrics": dict(sorted(total.items())), "actions": dict(actions)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("roots", nargs="+", type=pathlib.Path)
    parser.add_argument("--output", type=pathlib.Path)
    args = parser.parse_args()
    if any(not r.is_dir() for r in args.roots):
        parser.error("all roots must be extracted directories")
    report = {"schema": 1, "kind": "cp07-static-inventory", "packs": [audit(r) for r in args.roots],
              "limitations": ["Physical patch definitions counted once; dynamic include instances/conditions not evaluated.",
                              "CP05 shape counts are upper-bound candidates, not runtime eligibility or cache hits.",
                              "PNG opacity refers to whole files; patch slices need runtime validation. Decode requires Pillow.",
                              "Map metrics are TMX XML metadata, not reconstructed map output."]}
    data = json.dumps(report, indent=2, ensure_ascii=False) + "\n"
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(data, encoding="utf-8")
    else:
        print(data, end="")


if __name__ == "__main__":
    main()
