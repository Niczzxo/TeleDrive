# Sector D gaps: Library / Gallery / Music / People / Viewer

Source of truth: `~/workspace/your_files/telecloud-ui-file/telecloud-ui-file.html`
(gallery/music/people/viewer CSS + JS, final override blocks win).
Files edited: `LibraryScreens.kt`, `MusicPlayer.kt`, `ViewerScreens.kt` only.
`EqualizerSheet.kt` / `PlayerMenus.kt` untouched.

## Gaps found in v0.4.0 code (before this pass)

### Gallery / Albums
- Grid button only toggled 3 to 4 columns; no pinch density (UI: pinch 2-5,
  button cycles 2-3-4-5-2, live pinch scale 0.82-1.22, FLIP 340ms).
- No select bar (UI: sticky 48dp bar, equal Share/Delete/Cancel pills);
  share was a header circle, delete missing, no long-press to select.
- Nested grid height was approximated as `rows * 360/cols`, clipping cells.
- Source chips unequal width and missing WhatsApp (UI: 132x40 equal chips).
- Segmented tabs instant colour, no glass track; headings 27sp, date labels
  default size (UI: title 32/800 normal sans, date 18/700).
- Album cards solid white, cover aspect 1.25 (UI: glass card radius 22,
  cover 110dp radius 15, name 16.5, count 13.5).
- Video badge was a bottom-end play circle (UI: bottom-start glass pill).

### Music
- Tab chips unequal; selected Songs was underlined text, others grey pills
  (UI final: all chips 104x40, selected dark pill, rest light glass).
- Song rows solid white cards radius 24, cover 54 (UI: glass row radius 20,
  cover 48 radius 14, title 16.5, sub 13.5); playing row had a blue border
  instead of green title + animated EQ bars.
- Song menu missing Play next / Add to queue; favourite had no toast.
- Albums/Artists/Folders all list rows (UI: Albums 2-column album cards,
  Artists circular cover rows, Folders pale-tile rows).
- Playlists had no Create playlist pill; empty copy differed.
- Mini player solid navy radius 20, no progress bar, plain icon buttons,
  no slide-up entry (UI: dark glass radius 22, cover 47, glass 40dp buttons,
  3dp blue progress, mini-in 400ms, cover tap opens Now Playing).
- Now Playing always dark navy, cover up to 340, queue line before heart row,
  plain controls (UI: light surface in light mode, navy gradient in dark,
  cover min(272, 78%) radius 24, meta 20/15, heart row, queue, seek,
  glass 46dp controls, 68dp blue play, glass bottom row, speed circle).
- Player sheets were forced `darkTheme = true` even in light mode.

### People
- Detail was plain: no teal header, oval was a rounded rect, name left
  aligned, no overflow sheet, rename, merge, choose cover, not-this-person,
  hide, or long-press photo dialog.
- Grid counts were faces-per-photo, cover 92x118 (UI: 86x99 oval arch,
  name 16.5, count 13.5, gaps 20/11); header buttons flat blue, status text
  claimed automatic grouping, search placeholder differed.
- Face Grouping: blue back button (UI white), no Rescan pill, indexing
  status was a paragraph card, facecard copy differed. No trial banner
  (already correct).

### Viewer
- Photo chrome slid full height with default timing (UI: fade + 14dp slide,
  250ms); auto-hide 3s (UI: photo 4s, video 3s).
- Bottom actions ordered Share then Upload (UI: Upload/Download then Share),
  gradient weaker, no press scale, no More button/sheet on photos.
- Double-tap zoom jumped instantly to centre (UI: animated zoom to tapped
  point, pinch max 4); pinch/pan were direct state writes.
- Video chrome/HUD fades used default timing (UI: 250ms chrome, 180ms HUD).
- Returning from viewer reset Gallery/People scroll position.

## Changes made

- Gallery: pinch density 2-5 with live scale feedback and click suppression,
  grid button cycles 2-5 with column toast, exact cell-height math, cell
  placement animation 340ms, stable 48dp select bar (Share/Delete/Cancel
  equal pills, Delete via MediaStore delete request on Android 11+),
  long-press to select, glass segmented tabs with animated colour, equal
  132x40 source chips incl. WhatsApp, 32sp normal heading, 18sp date labels,
  glass album cards, bottom-start video pill badge, scroll state kept.
- Music: equal 104x40 chips in Songs/Albums/Artists/Folders/Playlists order,
  Play all/Shuffle equal 48dp (dark + glass), glass song rows with green
  playing title and animated EQ bars, song menu Play/Play next/Add to
  queue/Add to playlist/favourite with toasts (controller `playNext` /
  `addToQueue` added), Albums grid cards, Artists circular covers, Folders
  pale rows, Create playlist pill + dialog, glass mini player pill with
  progress bar and slide-up entry (cover tap opens Now Playing), Now Playing
  light/dark per system theme with square rounded cover, chevron + title,
  glass controls and queue line; sheets now receive the real theme flag.
  Audio More call and its 7 items unchanged.
- People: sky gradient header buttons, oval arch grid with photo counts,
  teal detail header with oval cover/name/count, Photos grid, long-press
  dialog (This photo / Not this person / Use as cover / Cancel), overflow
  sheet (Rename, Merge people, Choose cover, Not this person, Share photos,
  Hide), merge sheet with blue checks and "Merge N into this person",
  choose-cover and not-this-person sheets, rename/hide dialogs, all persisted
  on-device. Honest note kept everywhere: detection cannot tell who is who,
  entries are organised by the user, no automatic grouping claimed.
  Face Grouping: white back, facecard copy, indexing status row, Rescan
  pill, red clear pill, privacy note, no trial banner.
- Viewer: chrome fade + 14dp slide 250ms, photo auto-hide 4s (video 3s
  unchanged), bottom order Upload/Download then Share with press scale,
  photo More sheet (File info, Upload/Download, Share, Delete only when a
  delete callback is wired), double-tap animated zoom to tapped point
  (300ms UI ease), pinch max 4 with focal pan, follow-finger pager swipe
  unchanged, video controls/HUD/seek functionally unchanged (fade timing
  only), Share + Upload/Download switching intact, back returns to the same
  section with scroll position kept.

## Remaining gaps / risks

- Sector A palette landed during this pass (`LocalTcDarkTheme`,
  `tcCurrentPalette`); Sector D surfaces/text now read it, and Now Playing
  follows the app dark flag. Video viewer sheets still default to the
  system theme unless the caller passes `darkTheme`.
- Viewer time/location caption from the UI file is sample data; real EXIF
  time/location is not passed to the viewer, so it is not shown rather
  than invented.
- Photo More sheet has no Star row: there is no starred-photo store to
  wire it to (Starred currently lists cloud folders only).
- People grouping is user-organised only until an on-device recognition
  model exists; counts are photos in the entry, not verified identity.
- Gallery Delete needs Android 11+ (system delete confirmation); older
  versions get an honest toast.
- Not compiled per instructions; brace/paren balance and import checks
  done by script. Coordinator compile will confirm.
