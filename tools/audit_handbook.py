"""Read-only consistency checks for the completed handbook."""
from collections import Counter
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
ROW = re.compile(r"^\| ([A-I]\d\d) \| (P\d) \| (.*?) \| (.*?) \|", re.M)
STATE = re.compile(
    r"^\| ([A-I]\d\d) \| \[(.*?)\]\((.*?)\) \| (P\d) \| (Yes|No) \| (Yes|No) \| (.*?) \|$",
    re.M,
)
LINK = re.compile(r"\]\(([^):\s]+)\)")
FENCE = re.compile(r"^(?:`{3,}|~{3,})")


def read(path):
    return path.read_text(encoding="utf-8-sig")


def check(condition, message):
    if not condition:
        raise SystemExit(message)


def audit():
    plan = read(ROOT / "Java_Spring_Boot_Microservices_Interview_Master_Plan.md")
    progress = read(ROOT / "PROGRESS.md")
    index = read(ROOT / "README.md")
    chapters = sorted((ROOT / "chapters").glob("*/*.md"), key=lambda p: p.name)
    requirements = ROW.findall(plan)
    tracked = STATE.findall(progress)
    plan_ids = [row[0] for row in requirements]
    index_ids = re.findall(r"^- ([A-I]\d\d) · \[", index, flags=re.M)
    check(len(set(plan_ids)) == len(requirements) == len(tracked) == len(chapters) == 68,
          "Expected 68 unique planned, tracked and physical chapters")
    check(plan_ids == index_ids == [p.name[:3] for p in chapters], "Chapter or index order mismatch")
    volume_count = Counter(plan_id[0] for plan_id in plan_ids)
    read_count = Counter()
    files_matched = 0
    for n, ((ident, priority, title, topics), record, chapter) in enumerate(
        zip(requirements, tracked, chapters)
    ):
        expected_path = chapter.relative_to(ROOT).as_posix()
        tracked_id, tracked_title, tracked_path, tracked_priority, generated, confirmed, status = record
        check((ident, title, expected_path, priority) ==
              (tracked_id, tracked_title, tracked_path, tracked_priority), f"{ident}: tracker mismatch")
        check(topics.strip() and generated == "Yes" and status == "COMPLETED AND VALIDATED",
              f"{ident}: missing topics or incomplete status")
        read_count[ident[0]] += confirmed == "Yes"
        check(f"- {ident} · [{title}]({expected_path})" in index, f"{ident}: wrong README target")
        document = read(chapter)
        sections = re.findall(r"^## (\d+)\.", document, flags=re.M)
        check(sections == [str(i) for i in range(1, 14)], f"{ident}: sections out of order")
        check(document.count("<!-- next-lts-addendum -->") == 1
              and re.search(r"<!-- next-lts-addendum -->\s*## 13\.", document),
              f"{ident}: future LTS marker misplaced")
        fences = [m[0] for line in document.splitlines() if (m := FENCE.match(line))]
        check(len(fences) % 2 == 0 and all(fences[i] == fences[i + 1]
              for i in range(0, len(fences), 2)), f"{ident}: unpaired fenced listing")
        nav = document.split("## 13.", 1)[1]
        if n:
            check(chapters[n - 1].name in nav, f"{ident}: previous chapter link missing")
        if n < len(chapters) - 1:
            check(chapters[n + 1].name in nav, f"{ident}: next chapter link missing")
        else:
            check(not re.search(r"I0[89]|Next is", nav), "I07: unexpected successor")

        labs = list((ROOT / "examples").glob(f"{ident}-*"))
        check(len(labs) <= 1, f"{ident}: multiple lab directories")
        if labs:
            check(labs[0].relative_to(ROOT).as_posix() + "/" in index,
                  f"{ident}: lab absent from index")
            for file in labs[0].rglob("*"):
                if (not file.is_file() or {"target", "__pycache__"} & set(file.parts)
                        or file.suffix in {".tmp", ".log", ".md", ".pyc"}):
                    continue
                check(read(file).strip() in document, f"{ident}: listing drift in {file.name}")
                files_matched += 1

    all_read = sum(read_count.values())
    check(f"68 of 68 chapters generated · 68 validated · 0 remaining · {all_read} read" in progress,
          "Summary counts mismatch")
    for volume, count in sorted(volume_count.items()):
        section = re.search(rf"^## Volume {volume} .*\n\n(.*)$", progress, flags=re.M)
        check(section and section[1] == f"**{count} of {count} chapters generated · "
              f"{read_count[volume]} of {count} read**", f"Volume {volume} summary mismatch")

    links = 0
    for document in [*ROOT.glob("*.md"), *chapters]:
        for link in LINK.findall(read(document)):
            path, _, anchor = link.partition("#")
            target = document.parent / path if path else document
            check(target.exists(), f"{document.name}: missing target {link}")
            if anchor:
                slugs = {
                    re.sub("[^a-z0-9 -]", "", line.lstrip("# ").lower()).strip().replace(" ", "-")
                    for line in read(target).splitlines() if line.startswith("#")
                }
                check(anchor in slugs, f"{document.name}: missing anchor {link}")
            links += 1
    print("Validated by volume:", ", ".join(f"{key} {volume_count[key]}" for key in sorted(volume_count)))
    print(f"{len(chapters)} indexed chapters, {files_matched} lab files, {links} local links, {all_read} read")


if __name__ == "__main__":
    audit()
