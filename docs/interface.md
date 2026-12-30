# Playback information and library views

## Playback overlay

During full-screen ExoPlayer playback, press the remote’s three-line **Menu** button (☰). Press **Menu** again or **Back** to dismiss the overlay.

- **Video** shows the display mode and decoder. Native Profile 7 playback also shows the enhancement layer and sampled Dolby Vision metadata.
- **Audio** shows the active output. Compare it with the input format on your receiver.
- **Buffer and memory** help diagnose freezes. If the picture stalls, take a photo while the problem is visible.

The [Jellyfin dashboard](troubleshooting/index.md) tells you what the server sent. The overlay helps you check how the Cube plays it.

## Media icons

Open **Settings → More → Advanced Settings → Interface → Media icons**. Icons appear in title details, Recommended rows and library views with **Show details** enabled.

| Style | Appearance |
| --- | --- |
| Color (default) | Green for Profile 7 FEL, tangerine for Profile 7 MEL and white for other Dolby Vision profiles. |
| Monochrome | White icons, including the rating star and Rotten Tomatoes icons. |
| Text labels | Format names in place of artwork. |

For profile-specific labels and icons, install the [HDR Metadata server plugin](https://github.com/signde/jellyfin-plugin-hdr-metadata) and refresh metadata for the titles you want labeled. Missing or conflicting metadata gives you a generic Dolby Vision icon. The plugin cannot label remote streams or files with multiple video tracks.

The plugin only supplies library information. You can [verify FEL playback](video/fel.md#verify-playback) without it.

## Seerr integration

In v1.1.2-fel.7 or later, open **Settings → More → Seerr integration** to connect, or use the login supplied by the Wholphin server plugin. Once connected, open **Discover** to browse and request movies and shows.
