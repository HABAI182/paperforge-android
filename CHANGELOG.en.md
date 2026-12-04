# Changelog

**English** | [简体中文](CHANGELOG.md)

Notes for versions before 2.0.0 are in Chinese in [CHANGELOG.md](CHANGELOG.md).

## 2.1.5 · 2026-12-04

A maintenance release after 2.1.4 (internal build 20048) that tidies wording and layout and adds a few practical features. Install it over 2.1.4: documents, settings and backups are kept.

### Upgrade note

- Settings → 扫描与拍摄 → 纸张定位 now offers only 智能识别纸张（推荐） and 旧版智能识别. 只找边线 (edges only) and 角点识别 (corner model) rarely confirmed the page in a real phone's preview, so the outline almost never turned green; they are no longer offered. If you had chosen one of them, it becomes 智能识别纸张（推荐） on upgrade, and a settings file or preset that carries one of them no longer applies it.

### Camera and editing

- 添加页面 in the editor gains 在本页后插入拍摄: new shots go right after the current page instead of at the end. A run of shots is inserted in order; the camera title reads 插入新页 and a message says 已插入为第 N 页.
- All 18 camera settings have plain names with a one-line hint (for example 稳住后再等多久拍 · 0.6 秒). The hints for 默认不裁切 and 默认自动拍摄 are clearer: with 默认自动拍摄 off, capture is manual (the default).
- The paper-detection options have plain names; the model each one runs is named in the note below them.
- The crop help says 纸角 (paper corner) instead of 角点.

### Export

- One default scan-export quality, 85, for the export dialog, the setting, manual exports and automatic exports. Export jobs and auto-export rules without a stored quality used 90; they now use 85 too. A quality you set yourself is kept.
- When every page has been recognised and the result still matches the page, the export dialog ticks 文字层 for you and shows 已识别 N/N 页. A tick you set or cleared yourself is never changed back.
- 预计大小 before exporting: an estimate of the PDF size at the current quality, resolution and lossless setting, updated as you change them, with 文字层另加少量 when the text layer is ticked.
- The auto-export rule list shows the quality and text layer the export really uses.

### Reading

- 跳到页码 accepts a page label directly: iii, 标签：iii (Chinese full-width colon) and 标签:iii all work. Before, the full-width colon typed by a Chinese keyboard was not recognised.

### Sharing and stability

- Sharing a large PDF to PaperForge (watermark removal, compression) is processed in the background, so the app no longer freezes.

### Interface

- About: a long button label moves the whole button to the next line instead of squeezing it into a narrow multi-line button; a sentence repeating the status line is gone; Oxygen and Sleeping are credited as two separate people.
- At 115 % and 130 % system font size, buttons in export, the result dialog, 检查更新 and the camera adjustments panel no longer crowd together or get cut off: the result dialog stacks its buttons from 1.15× font size, and option chips wrap.
- 生成 PDF, 清理历史安装包 and the reset confirmations use filled primary buttons; corner rounding is consistent; the camera's 自动/手动, 不裁切 and 只要这一页/两页都要 share one button style.
- Four short animations, each 250 ms or less: the outline changing colour, a new page thumbnail appearing, the multi-select bar switching, and the spread chips appearing. With system animations off or 减少动效 on, they switch instantly.
- Plainer wording in export and 检查更新.

## 2.1.4 · 2026-12-03

A maintenance release after 2.1.3 (internal build 20047) that improves shooting open books, how the outline follows the page, and cleanup of update downloads. Install it over 2.1.3: documents, settings and backups are kept.

### Upgrade note

- The camera now starts in 手动 (manual) mode. On upgrade the camera is switched to 手动 once: the stored 自动 was the old default, not a choice you made. To shoot automatically, tap 自动 on the camera screen or turn on 默认自动拍摄 in settings. The 日常文档 preset is now manual; the 票据 preset still shoots automatically.

### Camera and outline

- Open books and notebooks (扫描文档 mode): when both facing pages are in view, the camera shows 只要这一页 / 两页都要. The page under the frame centre is preselected (both pages when the centre is near the gutter), and the outline follows the choice; a tap holds until the book leaves the view. A capture with 只要这一页 keeps that page only where the photo's gutter is certain; otherwise the whole spread is kept and the editor asks. Retakes, gallery imports and 书本 mode are unchanged.
- Aimed at one page with part of the neighbouring page in view, the camera also offers the choice, with 两页都要 preselected: unless you tap 只要这一页, the capture is the same as before.
- Fixed: on an open notebook whose facing page is lifted and cut off by the frame, the outline took in the other page as well. It is now cut along this page's own edge, and the gutter is marked even where there is no spine shadow.
- Turning from an open book to one page, the outline switches sooner: when detections flicker between two pages and one, it no longer lags behind, and the page seen again within 1.5 s confirms the switch. A stray frame or two still never moves the outline.
- While the phone moves or refocuses, blurred or out-of-focus preview frames no longer update the outline, so it does not jump onto the desk or a laptop beside the page; it follows again as soon as the phone is steady. In dim light this check does less and the camera behaves as before. Captures and crops are unchanged.
- Fixed: the outline stayed over a book that had moved while a photo was being processed. With no fresh detection for 0.9 s, the outline is taken off.

### Check for updates

- Every downloaded update (about 190 MB each) used to stay on the phone. 检查更新 gains a 历史安装包 section that shows how many old update APKs there are and their size, with a 清理历史安装包 button. The confirmation says what stays (downloads in progress, resumable ones, newer versions not yet installed), and a result line shows the space freed.
- Each time 检查更新 opens, update APKs for the installed version or older are removed on their own (the system would refuse to install them), and the screen shows the space freed.

## 2.1.3 · 2026-12-01

A maintenance release after 2.1.2 (internal build 20046) that improves cropping, flattening and page proportions. Install it over 2.1.2: documents, settings and backups are kept.

### Cropping

- Fixed: on some pages 裁剪与旋转 (Crop & Rotate) showed the finished black-and-white page instead of the original photo, so the crop could not be widened back to the whole photo. It happened when a finished page was turned, auto-oriented, run through text recognition (which can turn and straighten it), split as a book spread or re-detected. Crop & Rotate now always opens the original photo while it exists, turned and cropped the way the page is now; crops that were saved onto the finished page because of this go back onto the photo too.
- Fixed: the bottom edge of the 外扩 / 内缩 / 重置 and 原比例 / A4/A5 / 方形 / 证件 buttons on the crop screen was cut off, more so with larger fonts. The buttons now sit whole below the photo, which takes the remaining height, and 按位置调整 joins the 外扩 / 内缩 / 重置 row. Short windows such as landscape still scroll as a whole.
- Smoother corner dragging: a finger move redraws only the loupe, and the page updates when the finger lifts.

### Flattening and page proportions

- Fixed: a curled or folded ruled page came out with its rules fanned and the page still bowed. Strongly bent ruled pages are no longer given a whole-page perspective correction first, and rules that tilt at a fold are still recognised instead of being cut into pieces.
- Fixed: wrong width-to-height ratios on tilted photos. A page tilted in one direction only (shot from above, leaning slightly forward) could come out about 17% too wide, and small errors in the detected edges were amplified by the camera focal-length estimate (a few pages came out over 40% too wide). The estimate is now used only when it agrees with the lens recorded in the photo (or a typical phone main camera); otherwise that lens is used.

## 2.1.2 · 2026-11-28

A maintenance release after 2.1.1 (internal build 20045) that improves LAN transfer and cropping. Install it over 2.1.1: documents, settings and backups are kept.

### LAN transfer

- Fixed: in desktop Chrome/Edge every download (library documents and files sent from the phone) failed with "无法下载 - 网络问题". Downloads now run inside the page with progress ("正在下载 n%") instead of going through the browser's download manager, which does not carry the page's acceptance of the phone's self-signed certificate.
- Downloading library documents on the PC: "下载 PDF" first shows "正在生成 n%" while the phone builds the PDF, and the download starts once it is ready. Long scans no longer fail while the browser waits.
- "下载所选" downloads one ZIP instead of many separate files; documents with the same title are numbered.
- A large library no longer pushes the transfer sections to the bottom: a jump bar (文档库 · 发送到手机 · 从手机领取) stays at the top, the library can be folded away, and it first shows 12 documents with "显示全部".
- PC to phone: the notification shows "正在接收 名称 · 37%" while files arrive and a heads-up "已收到 N 个文件" when they are in; the transfer screen also opens a card naming where the file is, with 打开, 导入 PaperForge and 在下载中查看. The PC page says when everything it sent has been received and checked.
- Received files are kept once. On Android 10 and later, after the checksum passes, a file goes straight to Download/PaperForge with no second copy inside the app; the transfer screen can open, share, import or delete it (with confirmation). On Android 8–9 files stay inside the app, and "移到…" saves to a chosen place and deletes the app's copy.
- Uploads from the PC go in 8 MB pieces: fewer connections, faster large files.

### Cropping

- New setting "默认不裁切" (Scan and capture, off by default): photos and gallery imports keep the whole picture, with no edge detection or flattening, so they process faster. Pages still get the chosen look and can be cropped later. Auto-shutter waits while it is on.
- The camera's top bar has an "自动裁切 / 不裁切" chip, the same setting as "默认不裁切", to switch while scanning.
- "不裁切（全图）" in the crop editor is a one-tap toggle: tap to keep the whole photo, tap again to get the crop back.
- A finer crop frame: thinner lines and hollow corner rings whose centre is the exact corner, no longer hidden under a filled dot. Outside the crop is dimmed and the paper is no longer tinted, so its edge is easier to see. Touch targets are unchanged.
- Notes from "向外留边", "重新检测" and similar now show even when "按位置调整" is closed.

### PDF

- Pages with the "黑白" look are stored as lossless CCITT G4: the same pixels as before, with text pages about half the size. The idea comes from the open-source scanner FairScan (GPL-3.0-or-later); PaperForge's code is its own.

## 2.1.1 · 2026-11-26

A maintenance release after 2.1.0 (internal build 20044): faster processing and a sturdier import, with scan results identical to 2.1.0 pixel for pixel. Install it over 2.1.0: documents, settings and backups are kept.

### Faster, same results

- Page processing (paper-edge detection, flattening, paper cleanup) is faster, and every page comes out pixel-identical to 2.1.0. On a OnePlus Ace 5, importing 14 photos at once finished about 10% sooner; the paper-edge check alone went from about 0.18 s to about 0.02 s per page.

### Gallery import

- A photo that cannot be read (only in the cloud, or deleted meanwhile) is skipped and the import goes on. At the end you see "已导入 N 张，M 张无法读取", naming the photos. Before, it stopped the whole import.
- The progress shows "正在导入图片 i/N".
- "取消" stops the import before the next photo. The pages already imported stay and open, with a note of how many came in.

### Page thumbnails

- Thumbnails in the page grid, the editor's thumbnail strip and the filter previews are cached, so scrolling back no longer redraws them.
- A thumbnail's space is held while it is made, so page cards no longer change height as they fill in.

### Failed processing can be retried

- When a photo is too large and processing runs out of memory, the task now fails with "照片过大或内存不足" and keeps the photo; Retry or Retake it in the task centre. Before, the page stayed "processing" until the app was reopened.

## 2.1.0 · 2026-11-17

A feature release after 2.0.1 (internal build 20043). It focuses on scan quality, PDF text editing, watermark removal, fonts and the library. Install it over 2.0.1: documents, settings and backups are kept.

### Scanning and image quality

- Book-page flattening: near the spine, the page's bend is estimated from its text lines. A "line" that clearly disagrees with the lines above and below it (a handwritten note in the margin, a short code line, a row of fractions) is now left out, so it no longer twists the printed text beside it. Which pages get flattened is unchanged.
- A rule is recognised only where paper lies on both sides of it. Straight lines showing through from the back are no longer kept as rules.
- Small print on ruled pages and lone printed symbols such as ①② are kept more completely. Rule stubs left at the page edge are cleared.
- A ruled notebook lying on a book, or offset sheets: the top sheet is found by its own rules and edges. A sliver of the facing page and a curved page seam are cut along the seam.
- Pages photographed sideways or upside down are turned upright from their content, and sideways pages are flattened too.
- Book mode: left page, right page or both, cut only at a certain gutter. In a two-page spread, the gutter is found from the paper's shadow and splitting is offered.
- The "强力去背景" filter is merged into "练习册".
- The page pipeline is prepared before the first page. Importing photos saves the working copy while processing, so imports finish sooner.
- A new optional detector, "新模型识边（试用）". Settings → 纸张定位 lists the models each engine runs.

### PDF text editing

- The page itself is the editing surface: tap to select a line, press and drag to select several. Editing follows the lines as you see them and splits at column gutters.
- Change the font, colour, weight and size. Edited text can be edited again.
- When a font lacks some characters, only those use a similar font and the rest keep the original. Copy and search still return the right text.
- The font panel docks below the page, so the page stays visible with a live preview while you choose. Done keeps the choice and Cancel restores the original font.
- The page no longer flashes to a loading state after an edit, undo or redo.

### Fonts

- Font manager: 63 openly licensed fonts to download. They cover Simplified and Traditional Chinese, Japanese, Korean, Latin serif and sans, handwriting, calligraphy and monospace, plus Arabic, Hebrew, Devanagari and Thai. Filter by category, or import your own TTF.
- Downloads try nine sources, starting with the one that last worked. Fonts download on demand, so the APK does not grow.
- New built-in fonts, including Zhuque Fangsong, and font families.

### Watermark removal

- PDF watermark objects are removed structurally, and content covered by scanned watermarks is restored.
- More scan-app stamps, Word header watermarks, tiled faint images and page-sized image watermarks are handled.
- Preview: switching quickly between original and removed no longer crashes. The original no longer looks yellow, suspected marks are outlined thinly, and the preview matches the export.

### Library, reading and About

- Status tags: "Edited", "Watermark removed", "Annotated" and "PDF/A". They are independent of the file name, several can show at once, and they follow the app language. A watermark-removed copy that is then edited shows both.
- File names wrap to two lines. The more menu shows the full name at the top, with a copy action.
- Derived documents (annotated, edited and watermark-removed copies) are named in the app language, without stacked suffixes.
- A more compact filter bar and document cards. Text editing can be opened from the reader.
- About: Open Source Licenses and Acknowledgments pages.

### Export, backup and updates

- PDF export: image quality, output resolution and lossless storage are set separately.
- Backups skip files that no longer exist instead of failing, and a page without its image is never reported as restored.
- Updates: cached update catalogs are cross-checked, and release downloads are pinned.

### Camera

- After tapping Scan, the camera starts once the opening animation has finished, and the outline is not redrawn every frame while it is still, so opening is smoother.
- The live outline moves smoothly and leaves no stale outline. A new scan joins the library with its first page. On retake, the new photo shows as soon as its paper is found.

### Known limitations

- On some phones, the first seconds after the camera opens may still drop a few frames.
- Font sources have not been tested from every region. If one source fails, the next is used automatically.

## 2.0.1 · 2026-11-10

A revision of 2.0.0 (internal build 20042). It focuses on original-photo detail, manual cropping and automatic edge finding.

### Original-photo detail

- **Unedited full-frame Original page.** PDF export now embeds the camera's own JPEG, with no downscaling or second compression. Image export copies the file unchanged.
- **Cropped Original page.** It keeps the photo's full resolution, where PDF export at Standard used to shrink it to 2572 px on the long side. It is compressed at quality 95 or higher.
- **Photo JPEG quality is back to 97.** An earlier default-settings migration had set every install to 94. This release clears that value; any other value you chose is kept.
- **Resolution.** The camera now asks for the highest 4:3 resolution it supports.
- **Phone's own capture enhancement.** Where the phone offers it, PaperForge uses it (CameraX Extensions in auto mode, such as HDR or night). Otherwise it falls back to normal capture. You can turn it off under Settings → Capture.

### Manual cropping

- **A new magnifier.** It shows the photo at 3×. It moves out of the way of your finger and hand, and never covers the point you are placing. It always stays fully on screen and glides when it changes place.
- **Precise markers.** An open crosshair marks the exact point, and the crop line is drawn thin, so you can line it up with the paper edge. The corner being adjusted shows as a ring instead of a solid dot.
- **Corners follow your finger.** A dragged corner moves relative to your finger instead of jumping under the fingertip.
- **Fine adjustment.** After you let go, arrow keys nudge the corner by about 0.1% of the photo's long side per tap. Holding a key repeats.
- **All Android versions.** The magnifier now appears on every version; Android 8 had none.
- **Tool order.** Expand, Shrink and Reset now come before the shape presets (Original, A4/A5, Square, ID). Both rows wrap instead of running off the right edge of the screen.
- **Preset note.** Choosing a shape now shows a note: it shapes the saved page, while the crop outline still follows the paper edge.

### Automatic edge finding

- **PageNet v3.** The page-detection model adds training scenes with printed covers, pens, open notebooks, stacked sheets of the same paper, engineering drawings and light desks.
- **Stacked sheets.** The top sheet's edge is found from where its ruled lines end.
- **Multi-colour book covers.** The whole cover is outlined, not just a central panel.
- **Colour blocks.** Covers made mostly of colour blocks keep their colour instead of being whitened like paper.
- **Edge snapping.** The outline snaps to a nearby continuous paper edge.

### Known limitations

- This release was verified on emulators and the project's test photos. Whether the phone's capture enhancement is available, and how the magnifier feels, still need checking on a real phone.
- When ruled lines on the back show through a printed page, faint traces can remain.

## 2.0.0 · 2026-11-09

This is the first official release since 1.1.0 (internal build 20036). It includes every improvement kept since 1.1.0. The 1.2.0 and 1.3.0 development lines were never published separately, so their contents are part of this release.

### Interface and navigation

- **New three-section layout.** Documents, Workspace and Settings, with a bottom-bar indicator that follows your gesture. Swipe between the three sections and the neighbouring page follows your finger.
- **Workspace cards.** Tools are grouped by purpose into a second layer: scan & OCR, format conversion, PDF tools, organising, tasks & workflows, and connect & intelligence. Frequent tools can be pinned.
- **Redesigned editor.**
  - A persistent thumbnail strip.
  - Main tools: add page, crop, filter, OCR, delete, more.
  - "More" is grouped into six purpose cards.
- **Export result card.** Share or save to the phone are the main actions, and opening in another app is secondary. The save folder can be collapsed.
- **Simpler PDF reader bar.** Just View, Pages, Annotate and Tools. Page mode, full screen, fit page/width and paper colour are all under View.
- **Polish.** Landscape layouts keep more room for the document. Labels and card sizes are now consistent.

### Motion and interaction

- **Cards.** They expand from where you tap and collapse back, and returning keeps your place.
- **Page transitions.** Pages now exit and then enter in one continuous move. Back gestures animate in their direction, category cards arrive in sequence, and buttons respond to a press.
- **Camera outline.** Once the phone is still, the outline shows the final crop and glides to new positions instead of jumping. It was checked only in an emulator; real-phone feel is not yet verified.
- **Reduced motion.** The app follows the system and in-app settings for reduced motion.

### Capture

- **Viewfinder.** The viewfinder is larger, with the controls laid over it. Multi-page capture is the default, and a swipeable mode strip switches between document, original colour, show-through removal and ID modes.
- **After capture.** You can page through the shots and adjust, undo, retake or AI-enhance each one. A page that is still processing shows the cropped photo with a spinner.
- **Hints.** Blur, glare or a cut-off page edge is flagged, but saving is never blocked.
- **Page detection.** It uses PageNet, a model trained by this project, and checks the outline against the photo's real paper edges. The outline is refined again on the full-resolution photo.

### Scan quality

- **Cleaner, whiter paper.** There is less shadow, show-through, paper texture and speckle. Book-gutter shadows and dark corners outside the page are cleaned up.
- **More complete text.** Printed text, including punctuation and thin serif strokes, handwriting and faint pencil are kept better, with more natural stroke tone. On ruled paper, strokes that cross a rule no longer break.
- **Better geometry.**
  - After perspective correction, long lines and text rows are straightened.
  - Ruled pages are flattened, with headers aligned to the rules.
  - Book spreads can be split into two pages at the detected spine.
- **Engineering drawings.** Construction, hidden and centre lines and 3D sketches are kept more completely, and vertical lines are made upright.
- **Colour pages.** Book covers and coloured paper keep their colour, and so do large colour pictures on ordinary pages.
- **Output.** Resolution is higher, and workbook PDFs use lossless page images by default.

### Editing and repair

- **Manual crop.** It works on the original photo and can extend past the old page edge. Saving reprocesses the page, and the change can be undone.
- **Crop, rotation and filters.** Crop and small-angle rotation share one draft. Filters are regenerated from the original, so pages are never enhanced twice.
- **Adjustments.** They preview live, with side-by-side comparison in landscape. Filters are simplified to Original, Workbook, Strong background removal and Grey.
- **Flatten and repair, on device.** Flatten, show-through removal, thin-text enhancement and super-resolution create a separate copy and keep the original.
- **Annotation.** Mark pages with pen, text or mosaic. Annotated PDF copies appear in the library as "<name> Annotated", and the reader shows the marks.
- **Watermark tools.** Add visible watermarks, or manually clean watermark objects from PDFs and Office files you are entitled to modify.

### OCR, reading and documents

- **OCR proofreading.**
  - OCR shows confidence, and lines can be reviewed from least confident up.
  - Missed lines are recognised again.
  - When no matching model is installed, OCR falls back to an offline engine.
- **Text selection.** Selecting text on the page and the full-text view are improved, and the reader shows the whole text.
- **Receipts.** The app extracts date, merchant, amount and other fields, lets you review them, and exports CSV or XLSX traced back to the page.
- **Naming.** Names and categories are suggested from the recognised text, and batch renames can be previewed offline.
- **Shared PDFs.** PDFs shared into the app open as documents first. You can choose "process and share", or save locally.
- **Editor and library.** The editor exports PDF directly. The library is now the single source for conversion, PDF tools and batch work.

### Organising

- **Folders.** They sit above the list and can be created, renamed, moved and removed, including subfolders and empty folders, with undo. Backups include empty folders.
- **Exports and naming.** Exported files appear in the library at once. New scans are named "PaperForge MM-DD-YYYY HH.MM".
- **Thumbnails.** They are sharper and no longer turn rules into dots, and previews are cached.
- **LAN.** After pairing, you can browse the library from a computer's browser, view covers, search by category and download several files at once.

### Performance and reliability

- **Speed and memory.** Image processing is parallelised and uses less memory on large photos. Routine scans finish in the background, and each result can be undone.
- **Fixes.**
  - Exports no longer take overly long, and an interrupted export can resume.
  - Empty folders now refresh after a restore.
- **Updates.**
  - Optional automatic checks and Wi-Fi downloads.
  - When GitHub is unreachable, updates are fetched from a mirror, and downloads resume.
  - Every file must match its SHA-256 and the installed PaperForge's signature.
  - Mid-download mirror switching has not yet been tested end to end on a real network.

### Open-source licence

- From this release, PaperForge's own code is released under the GNU AGPL-3.0-or-later (see [LICENSE](LICENSE)).
- Third-party components keep their own licences. Google ML Kit text recognition is a proprietary component that runs on the device (see [third-party notices](LICENSE_NOTICES.md)).

### Known limitations

- **Stacked sheets.** When a sheet lies on a book or other sheets, automatic cropping may include the paper beneath. Adjust the outline in the camera or the editor.
- **Not yet validated on real devices.** The smooth outline animation and mid-download mirror switching have not been tested on a real phone or network.
- **Quality.**
  - Strokes can look slightly grainy when zoomed in.
  - Very faint strokes away from rules can still break.
  - Pale printed stripes on a cover may be darkened as if they were rules.
