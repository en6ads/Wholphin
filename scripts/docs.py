"""Include the release history, native guide and launcher artwork from the checkout."""
from pathlib import Path

from mkdocs.structure.files import File

ROOT = Path(__file__).resolve().parents[1]


def on_files(files, config):
    changelog = (ROOT / "CHANGELOG.md").read_text(encoding="utf-8")
    files.append(File.generated(config, "CHANGELOG.md", content=changelog.replace("](docs/", "](")))

    native = (ROOT / "native/README.md").read_text(encoding="utf-8")
    native = native.replace("](../docs/", "](../")
    files.append(File.generated(config, "development/native.md", content=native))

    resources = ROOT / "app/src/main/res"
    icon = resources / "mipmap-nodpi/ic_launcher_fel.png"
    logo = resources / "mipmap-xxxhdpi/ic_launcher_foreground.webp"
    files.append(File.generated(config, "assets/wholphin.webp", content=logo.read_bytes()))
    files.append(File.generated(config, "assets/icon.png", content=icon.read_bytes()))


def on_post_page(output, **kwargs):
    # Keep the repository link without querying GitHub for stats or a stable
    # release. The Cube APKs are published as prereleases.
    return output.replace(' data-md-component="source"', '')
