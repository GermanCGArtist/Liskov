# Third-Party Notices

Liskov itself is MIT licensed (see `LICENSE`). It bundles or depends on the following open-source components. All are
human-authored upstream projects under OSI-approved licenses.

## Bundled assets

| Component | Version | License | Source | Notes |
|---|---|---|---|---|
| Tabler Icons (icon font) | 3.55.0 (`@tabler/icons-webfont` npm tarball, sha256 `556618d8929b444d149be183c8aad93bc86784b67975968c13499c0b5d5314fc`) | MIT, © 2020-2026 Paweł Kuna | https://github.com/tabler/tabler-icons | Subset to the ~28 glyphs Liskov uses: `TablerIcons.ttf` (outline) and `TablerIconsFilled.ttf` (filled). License text: `liskov-ui/src/main/resources/assets/liskov/fonts/TablerIcons-MIT.txt`. |
| JetBrains Mono | bundled TTF | SIL OFL 1.1 | https://github.com/JetBrains/JetBrainsMono | `JetBrainsMono-OFL.txt` |
| Barlow Condensed | bundled TTF | SIL OFL 1.1 | https://github.com/jpt/barlow | `BarlowCondensed-OFL.txt` |
| Inter | bundled TTF | SIL OFL 1.1 | https://github.com/rsms/inter | `Inter-OFL.txt` |

## Runtime dependencies

| Component | License |
|---|---|
| Dear ImGui (via imgui-java natives) | MIT |
| imgui-java 1.90.0 | Apache-2.0 |
| Fabric Loader / Fabric API | Apache-2.0 |
| Gson | Apache-2.0 |
| SLF4J | MIT |
| Mod Menu (compile-only) | MIT |

Minecraft is proprietary and is not distributed with Liskov.

## Provenance

Icon and font assets are taken unmodified (other than glyph subsetting with fonttools) from the pinned upstream releases
above; Liskov does not add generated artwork. Upstream authorship is relied upon and cannot be independently verified.
To update the icon font, download the new release, record its version and checksum here, and re-run the subset step
(`pyftsubset` with the codepoints listed in `LiskovIcons.java`).
