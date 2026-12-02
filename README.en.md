# PaperForge

**English** | [简体中文](README.md)

PaperForge is an open-source Android document scanner and PDF workbench. It scans with the camera, crops and flattens pages, removes shadows and show-through, recognises text, reads and annotates PDFs, and converts formats. Scanning and recognition run on the phone. There are no accounts, ads or subscriptions.

**Current version: v2.1.3.** Requires Android 8.0 or later on a 64-bit ARM phone.

[Download](https://github.com/HABAI182/paperforge-android/releases/latest) · [Changelog](CHANGELOG.en.md) · [Install and update](docs/INSTALL.md) · [Provenance and licences](docs/PROVENANCE.md)

![Original photo and PaperForge scan](docs/images/readme-scan-drawing.jpg)

## What it does

- **Scan.**
  - Finds the page edges, then corrects perspective and flattens the page.
  - Removes shadows and show-through.
  - Keeps printed text, handwriting and faint pencil as intact as it can.
  - Keeps colour pages in colour.
- **Edit.** Crop and rotate by hand on the original photo. Filters can be switched and every change undone. Split book spreads, annotate and redact.
- **Recognise.** Offline OCR with confidence-ordered proofreading and name suggestions. Receipt fields can be extracted and exported as CSV or XLSX.
- **PDF and files.** Read PDFs and save annotated copies, merge and split, add watermarks, and convert formats. Organise with folders and batch renaming.
- **Connect.**
  - Browse the phone's documents from a computer on the same network.
  - Check for updates in the app. When GitHub is unreliable, downloads fall back to mirrors.
  - Every download is checked against its SHA-256 and its signature.

## Highlights of v2.1.0

- More accurate flattening of book pages: handwritten notes, short code lines and rows of fractions no longer twist the printed lines beside them.
- Paper cleanup: lines showing through from the back are no longer kept as rules, and small print and lone symbols such as ①② are kept more completely.
- PDF text editing on the page itself: press and drag to select. When a font lacks some characters, only those use a matching font and the rest keep the original. The font panel docks below the page, so you see each choice as you try it.
- Font manager: 63 openly licensed fonts to download (Chinese, Japanese, Korean, Latin, handwriting, calligraphy, monospace and more), from whichever source is reachable.
- Watermark removal handles more scan-app stamps, Word header watermarks and tiled image watermarks. Switching the preview quickly no longer crashes, and the original no longer looks yellow.
- Library: status tags such as "Edited" and "Watermark removed", and the full file name can be viewed and copied.

## Highlights of v2.0.1

- Original-mode exports keep all the detail the camera captured. An unedited full page uses the camera's JPEG as is, and a cropped page keeps the photo's resolution.
- Photos save at JPEG quality 97 and the camera's highest 4:3 resolution. Where the phone offers its own capture enhancement (HDR, night), PaperForge uses it.
- A redesigned crop magnifier: it stays clear of your finger, marks the point with a crosshair and adds arrow-key nudges.
- Edge finding: PageNet v3 finds the top sheet of a stack, and outlines whole multi-colour covers.

See the [changelog](CHANGELOG.en.md) for everything, including known limitations.

| Library | Full text | Select on page |
|---|---|---|
| ![Library](docs/images/readme-library.png) | ![Full text](docs/images/readme-text.png) | ![Selection](docs/images/readme-selection.png) |

Interface screenshots are from an emulator.

## Download and install

1. Download `PaperForge-2.1.3-full-arm64-v8a.apk` from the [releases page](https://github.com/HABAI182/paperforge-android/releases/latest).
2. Optionally check it against `SHA256SUMS.txt` on the same page.
3. Allow installs from unknown sources. Installing over an older PaperForge keeps your documents.

Later updates are available under **Settings → Check for updates**.

## Open source and privacy

- **Local processing.** Scanning, enhancement, OCR and PDF processing run on the phone, and documents are not uploaded.
- **Optional intelligence tool.** It goes online only after you configure your own endpoint and key. It then sends the text you select to that endpoint.
- **Update checks.** These contact only GitHub and its mirrors.
- **Models and third-party components.** PaperForge's own code is open source (AGPL-3.0-or-later), but not every runtime component is: the default text recognition uses Google ML Kit, a proprietary component that runs on the phone. Origins and licences are in [provenance](docs/PROVENANCE.md) and the [third-party notices](LICENSE_NOTICES.md).

## Development

For building and testing, see [docs/INSTALL.md](docs/INSTALL.md), [architecture](docs/ARCHITECTURE.md) and `scripts/build_distribution.py`. Model and code origins are in [provenance](docs/PROVENANCE.md).

## Licence and attribution

PaperForge's own code is released under the [GNU AGPL-3.0-or-later](LICENSE), which matches the bundled MuPDF. Third-party components, models and their licences are listed in [LICENSE_NOTICES.md](LICENSE_NOTICES.md).

Storing black-and-white pages as CCITT G4 in PDFs and saving files received over the LAN to Downloads/PaperForge follow ideas from the open-source scanner [FairScan](https://github.com/pynicolas/FairScan) (GPL-3.0-or-later, The FairScan authors). PaperForge's implementation is its own; no FairScan source code was copied.
