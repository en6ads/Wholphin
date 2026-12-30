# Building and contributing

Start with the [native build guide](native.md#development-build) for the Cube’s native libraries, Android build commands and playback tests. The [upstream developer guide](https://github.com/signde/Wholphin/blob/main/DEVELOPMENT.md) covers the rest of the Android app.

## Contributions

Read the [contributing guidelines](https://github.com/signde/Wholphin/blob/main/CONTRIBUTING.md) before opening a pull request. Keep submissions specific to this fork. For playback changes, include the device, firmware, sample details, settings and results before and after the change.

## Preview these docs

Run these commands from the repository root with Python 3.12 in a virtual environment.

```sh
python -m pip install -r docs/requirements.txt
mkdocs build --strict
python tests/docs.py
mkdocs serve --strict
```

Open the local URL printed by MkDocs. Edit the root `CHANGELOG.md` and `native/README.md` directly. The site includes both at build time.

The documentation workflow checks pull requests and pushes to `main`. It deploys to GitHub Pages when a Cube `-fel` release or prerelease is published. Select **GitHub Actions** as the Pages source before the first deployment. Move the unreleased notes under the new version heading before tagging.

## Credits

Thanks to [damontecres and the Wholphin contributors](https://github.com/damontecres/Wholphin)
for the client, and [djnice](https://github.com/djnice/vlc-fel-android) for the
Android FEL work adapted for Cube 3. This fork also uses quietvoid’s libdovi and
Media3’s FFmpeg audio extension. The media-flag artwork is from signde’s Kodi addon.

[en6ads](https://github.com/en6ads) contributed the TrueHD packer, music playback improvements, DTS-HD timing correction, FLAC decoder selection, chroma research and Dolby Vision, VC-1 and PGS subtitle changes.

The packer builds on work by Team Kodi, [SamuriHL](https://github.com/xbmc/xbmc/pull/28541)
and Hendrik Leppkes (LAV Filters). Thanks to dav-hofmann for helping diagnose
and test the Dolby Vision startup fix.

[h1srf](https://github.com/signde/Wholphin/pull/15) enabled Seerr in the Fire TV build.

[GPLv2](https://github.com/signde/Wholphin/blob/main/LICENSE) · [Media artwork license](https://github.com/signde/Wholphin/blob/main/MEDIA_FLAGS_LICENSE.txt) · [Native dependencies](native.md#credits)
