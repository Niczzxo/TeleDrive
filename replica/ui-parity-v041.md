# TeleCloud UI parity v0.4.1 (2026-12-26)

Rafsan tested v0.4.0: "Ui file er moton same look stacture r animation add
hoi nai" (same look, structure and animation as the UI file were not added).
Source of truth: ~/workspace/your_files/telecloud-ui-file/telecloud-ui-file.html.
Sector gap notes: gaps-a-theme.md, gaps-b-main.md, gaps-c-cloud.md,
gaps-d-library.md in this folder.

## Gap list found (v0.4.0 vs UI file)
- Look: flat opaque white cards, single shadow, 24dp radius; no glass
  translucency, no neumorphic dual shadows, no pressed inset; plain
  gradient without colour glows; no dark tokens (white pill/black text);
  muted text too pale; chips unequal sizes; no 52dp/36dp-badge action
  pill; no PIN pad component; hand-built opaque 56dp bottom bar instead
  of floating glass nav with sliding pill; no splash; no logo drawable
  in res; headings Bold not 800/-0.02em.
- Onboarding page 3 was device tiles, not six file tiles in a circle;
  mock loops simplified; copy/samples/brand/dots/next/primer differed.
- Home/Cloud/Tools/Settings section order and copy differed; invented
  activity numbers; counts before login; Settings order and subtitles
  off; Vault intro/PIN/stagger missing or flickery; equal pills missing.
- Login: country picker, OTP plain boxes (no twofold animation), headers
  not centred, warnings/countdown/paste gaps; search scope toggle and
  blue focus border present; upload animation plain; nav stayed above
  keyboard; Vault from Settings returned to Home.
- Gallery pinch density/clipping, select bar unstable; Music tabs
  unequal, mini player plain; People header/grid/dialogs simplified;
  viewer chrome fade timing off, double-tap zoom not to tapped point.

## Changes in v0.4.1
- Theme (UiTheme.kt): exact UI-file tokens, glass + neumorphism surfaces
  (tcGlassSurface/tcPressableGlass, dual shadows, pressed inset), colour
  glow background, dark palette + LocalTcDarkTheme, equal pill groups,
  TcActionPill/TcConnectPill 52dp/36dp badge, TcPinPad 60dp circles,
  TcFloatingBottomNav sliding pill + centre plane circle + green dot,
  TeleCloudLogo, TcSplashScreen (black, 80dp logo, scale/fade, hold,
  fade out; animations-off short). Real logo added:
  res/drawable-nodpi/telecloud_logo.jpg from Rafsan's logo.
- Onboarding rewritten: backup ring loop, holiday search typing loop,
  page 3 six file tiles orbit with connector lines/star badges/clockwise
  pop-in "Every file, one cloud.", shield draw/fill/tick + equal benefit
  pills, permission primer yellow folder/cards float/lock/Allow 52dp.
- MainActivity: splash wired with real logo, TeleCloudBackground root,
  floating nav (keyboard hides nav/mini-player/upload pill, re-tap
  scroll-top, back returns same section/folder/scroll), direction-aware
  slide+fade transitions, login landing/phone/country picker exact,
  twofold OTP canvas (tip/join/wind/fold green tick, wrong red seam +
  shake + struck code, Paste, Resend 0:30, never-share), 2FA centred,
  search combined no toggle/no blue border, upload cloud animation wired
  to real progress (liquid fill %, gulp, green check rings/sparks,
  failure return + Retry, Uploading N of M, Original quality badge from
  Settings toggle, hide mini-pill), Files/Saved Messages order/copy,
  Vault return-to-origin (onVaultClosed wired in CloudFolders).
- Cloud/Folders/Vault: overview dark card "Used in TeleCloud" + logo +
  Unlimited pill, no invented activity numbers, equal chips/pills,
  folder colour tiles, auto-sync order, Vault intro solid bg with
  staggered honest pills, PIN perfect circles + green open-lock ring,
  single stage machine (no double-open), staggered vault files, equal
  Add/Lock now pills.
- Tools: storage analyzer order dark card, By type, Largest folders,
  Largest files, Free up space; copy matched; duplicate card removed.
- Settings: exact order Appearance first ... About (logo), Account at
  bottom; File links naming; Original quality toggle persisted default
  on; no Pro/ads/prices/Restore; no em dashes.
- Gallery: pinch density 2-5 with live scale, grid cycle + toast, stable
  select bar equal pills, glass tabs/chips, album cards, scroll kept.
- Music: equal tabs, Play all/Shuffle equal, glass rows, playing EQ
  bars, menu play next/queue/playlist/favourite, album/artist/folder/
  playlist layouts, mini player glass pill slide-up, Now Playing square
  cover, light/dark surfaces, sheets get real theme flag.
- People: oval arch grid + counts, teal detail header, long-press dialog,
  overflow/merge/choose-cover/not-this-person/rename/hide persisted,
  Face Grouping copy/indexing/rescan/clear/privacy, honest note.
- Viewer: chrome fade+slide 250ms, photo auto-hide 4s, Upload/Download
  then Share order, photo More sheet, double-tap zoom to point, pinch
  focal pan clamped; video controls/HUD/equalizer unchanged functionally.

## Honest partials
- Not device-verified; only Rafsan's Mi 11 Lite test confirms look,
  animation smoothness, install, login, storage, gestures, equalizer.
- No true backdrop blur in Compose surfaces (translucent glass fill +
  dual shadows; UI file itself drops blur on in-flow cards). Neu shadows
  can clip in tight lists.
- Manrope not bundled; system sans at UI-file weights.
- Dark theme: palette provided at root; some hard-coded light colours in
  older screens may not switch until they read tcCurrentPalette().
- Original quality OFF changes badge/copy only; real compression not
  implemented (upload stays original quality).
- People same-person grouping still user-organised (face detection only);
  Vault PIN-private, not E2E encrypted at rest (labelled, honest pills);
  Quality/audio-track state-only; subtitle parsing, PiP, background
  audio pending; chat-folder free-limit and reinstall room recreation
  as v0.4.0. Per-run signing key: uninstall may be needed before update.
- Release tag remains v0.3.0-android (workflow cannot be pushed via
  connector, 403); APK inside is 0.4.1.
