"""Check the rendered Pages site and links into it from the repository."""
from html.parser import HTMLParser
from pathlib import Path
import re
from urllib.parse import unquote, urljoin, urlsplit

ROOT = Path(__file__).resolve().parents[1]
SITE = ROOT / "site"
BASE = "https://signde.github.io/Wholphin/"


class Page(HTMLParser):
    def __init__(self, path):
        super().__init__()
        self.ids = set()
        self.links = []
        self.feed(path.read_text(encoding="utf-8"))
        self.close()

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if "id" in attrs:
            self.ids.add(attrs["id"])
        if tag in ("a", "link", "script", "img"):
            url = attrs.get("href") or attrs.get("src")
            if url:
                self.links.append(url)


pages = {path: Page(path) for path in SITE.rglob("*.html")}
assert SITE / "index.html" in pages, "Run mkdocs build --strict first"
assert (SITE / "search/search_index.json").is_file()
assert not (SITE / "requirements.txt").exists()
errors = []


def check(source, url):
    parsed = urlsplit(url)
    if parsed.netloc != urlsplit(BASE).netloc:
        return
    if parsed.path.startswith("/firetv-passthrough/"):
        return
    if not url.startswith(BASE):
        errors.append(f"{source}: outside Pages project: {url}")
        return
    path = SITE / unquote(parsed.path.removeprefix(urlsplit(BASE).path))
    if path.is_dir():
        path /= "index.html"
    if not path.is_file() or (parsed.fragment and path in pages
                              and unquote(parsed.fragment) not in pages[path].ids):
        errors.append(f"{source}: missing target: {url}")


for path, page in pages.items():
    for link in page.links:
        check(path.relative_to(SITE), urljoin(BASE + path.relative_to(SITE).as_posix(), link))

readme = (ROOT / "README.md").read_text(encoding="utf-8")
anchors = set(re.findall(r'<a name="([^"]+)">', readme))
for heading in re.findall(r"^#+ (.+)$", readme, re.M):
    anchors.add(re.sub(r"[^\w -]", "", heading.lower()).replace(" ", "-"))

for link in re.findall(r"\]\(([^)]+)\)", readme):
    if link.startswith(BASE):
        check("README.md", link)
    elif link.startswith("#"):
        if link[1:] not in anchors:
            errors.append(f"README.md: missing anchor: {link}")
    elif not urlsplit(link).scheme:
        if not (ROOT / urlsplit(link).path).exists():
            errors.append(f"README.md: missing file: {link}")
# Support replies reference the checklist and log instructions directly.
check("Support", BASE + "troubleshooting/#capture-a-playback-log")
template = (ROOT / ".github/ISSUE_TEMPLATE/01-playback.yml").read_text(encoding="utf-8")
assert BASE + "troubleshooting/" in template, "Missing checklist link in playback issue form"
assert not errors, "\n".join(sorted(set(errors)))

print(f"PASS: README and {len(pages)} HTML pages, search index and internal links")
