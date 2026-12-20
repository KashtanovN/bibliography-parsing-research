"""Check local Markdown links and heading fragments without network requests."""

from collections import Counter
from pathlib import Path
import re
from urllib.parse import unquote, urlsplit

ROOT = Path(__file__).resolve().parents[2]
FENCE = re.compile(r"^ {0,3}(`{3,}|~{3,})(.*)$")
INLINE_CODE = re.compile(r"(?<!`)(`+)(?!`).*?(?<!`)\1(?!`)")
LINK = re.compile(r'''(?<!\\)\]\(\s*(<[^>\n]+>|(?:[^\s()]+|\([^()\n]*\))*)(?:\s+["'][^\n]*?["'])?\s*\)''')
DEFINITION = re.compile(r"^ {0,3}\[[^\]\n]+\]:\s*(<[^>\n]+>|\S+)", re.M)


def markdown_text(path):
    lines = []
    opening = None
    for line in path.read_text(encoding="utf-8").splitlines():
        match = FENCE.match(line)
        if opening:
            if match and match[1][0] == opening[0] and len(match[1]) >= len(opening) and not match[2].strip():
                opening = None
        elif match:
            opening = match[1]
        else:
            lines.append(line)
    return "\n".join(lines)


def headings(path):
    text = markdown_text(path)
    slugs = Counter()
    anchors = set()
    for heading in re.findall(r"^ {0,3}#{1,6}\s+(.+?)\s*$", text, flags=re.M):
        heading = re.sub(r"\s+#+$", "", heading)
        heading = re.sub(r"\[([^\]]+)\]\([^)]*\)", r"\1", heading)
        slug = re.sub(r"[^\w\- ]", "", heading.lower()).replace(" ", "-")
        anchor = slug if not slugs[slug] else f"{slug}-{slugs[slug]}"
        while anchor in anchors:
            slugs[slug] += 1
            anchor = f"{slug}-{slugs[slug]}"
        anchors.add(anchor)
        slugs[slug] += 1
    return anchors


def destinations(path):
    text = INLINE_CODE.sub(" ", markdown_text(path))
    for match in LINK.finditer(text):
        yield match[1].strip("<>")
    for match in DEFINITION.finditer(text):
        yield match[1].strip("<>")


def check_link(path, raw, root=ROOT):
    if not raw:
        return None
    url = urlsplit(raw)
    if url.scheme or url.netloc:
        return None
    relative = unquote(url.path)
    if relative.startswith("/"):
        target = root / relative.lstrip("/")
    else:
        target = path.parent / relative if relative else path
    if not target.resolve().is_relative_to(root.resolve()) or not target.exists():
        return f"missing or out-of-repository target: {raw}"
    if url.fragment and target.suffix.lower() == ".md":
        if unquote(url.fragment) not in headings(target):
            return f"missing heading: {raw}"
    return ""


def main():
    files = [ROOT / "README.md", *sorted((ROOT / "docs").rglob("*.md"))]
    count = 0
    failures = []
    for path in files:
        for raw in destinations(path):
            error = check_link(path, raw)
            if error is not None:
                count += 1
                if error:
                    failures.append(f"{path.relative_to(ROOT)}: {error}")
    for failure in failures:
        print(failure)
    print(f"Checked {count} local links in {len(files)} Markdown files; {len(failures)} errors")
    return bool(failures)


if __name__ == "__main__":
    raise SystemExit(main())
