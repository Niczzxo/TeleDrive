# Sector B gaps: MainActivity structure / animation parity

Source of truth: `~/workspace/your_files/telecloud-ui-file/telecloud-ui-file.html`.
File edited: `MainActivity.kt` only (plus this note). No compile, no version
bump, no push. Telegram login/storage/auto-sync logic untouched except UI
wiring noted below.

## Gaps found in v0.4.0 MainActivity

- No splash. Nav was a 56dp opaque bar, selected pill drawn per item (no
  sliding pill), label fade only, centre circle 48dp, green dot border
  wrong, nav rode above the keyboard, no icons-only state on the Telegram
  landing, re-tapping the active tab did nothing, system Back left the app
  (no BackHandler, no tab history, scroll lost on every tab switch).
- Route changes were a 250ms crossfade only; UI file slides 34px + fade
  over 340ms, from-left for earlier tabs.
- Telegram landing used a plane glyph in a black circle, 64dp connect pill
  with 42dp badge, "Your storage" benefit copy. Phone screen was
  left-aligned with a cloud glyph tile, helper copy differed, trunk zero
  was sent to Telegram (`+88001...`), Enter did not submit.
- OTP was six boxes with a blue focus border. No twofold halves, no tip,
  join/wind, fold-to-tick, red seam or struck code, no Paste code, Resend
  had no countdown, no never-share warning, and a wrong code published
  stage ERROR which dropped the user back on the phone-entry screen.
- 2FA was left-aligned, no warning, no show/hide, Enter did not submit.
- Country picker was an AlertDialog (centred title/buttons); UI file is
  left-aligned flag + name, dial code right, Cancel bottom-right.
- Search had a This device / Telegram cloud scope toggle and searched one
  scope at a time; UI file has no toggle, combined results, chips always.
- Upload had no animation and no progress wiring at all: MainActivity
  never passed `onProgress` to `uploadAutoSorted`, and the Saved Messages
  fallback had no completion handling in the UI.
- Files header had an extra overflow menu and item-count subtitle; sort
  sheet had no grab handle; no multi-select upload entry. SavedMessages
  had no back circle at root, acct line copy differed, Upload/New folder
  pills 56dp, no Original quality badge, Folders label had no Overview
  action, folder breadcrumb chip said "Cloud" not "Telegram Cloud".
- Vault opened from Settings switched to Home, so Lock now landed on Home.
- Logo was a cloud glyph everywhere; no logo bitmap was decoded.

## Changes made (MainActivity.kt)

- Root: `TeleCloudBackground` wraps content (replacing
  `backgroundBrush()` + `TcTopGlow`), `LocalTcDarkTheme` provided from
  `isSystemInDarkTheme()`, real logo decoded once from
  `R.drawable.telecloud_logo` and passed to splash, landing, phone tile
  and the upload cloud. Splash is Sector A's `TcSplashScreen` overlaid
  before onboarding/home with `showSplash` state (black, 80dp logo,
  scale+fade, hold, fade out).
- Nav: Sector A's `TcFloatingBottomNav` (64dp glass pill, sliding pill,
  centre plane circle, green dot only when connected). Nav + mini player
  + upload mini-pill slide away while the keyboard is open
  (`WindowInsets.ime`, 380ms) and return on focus loss. Active tab re-tap
  sends a scroll-to-top signal to Files/Search/Cloud lists. Tab history +
  BackHandler: overlays close first (returning to the same section), then
  the Files folder stack, then previous tab, then Home. Scroll states for
  Files list/grid, Search and Cloud/Connect are hoisted so returning keeps
  position.
- Transitions: direction-aware slide (about 34px) + fade, 340ms in /
  220ms out, `cubic-bezier(.32,.72,.24,1)`; back direction reverses.
  Dialogs (country, upload) fade + scale 0.92 over 340ms; sort sheet is a
  ModalBottomSheet (slide up) with the UI-file grab handle.
- Home: first-entry fade-up wrapper (450ms) around `CloudFoldersScreen`;
  callbacks route through `selectTab` so history/scroll behaviour holds.
  Section order, dark card, Connect pill 52/36, Vault card, folders,
  library, device chips, storage and auto-sync live in CloudFolders.kt
  (not this sector); Sign out already only shows when connected
  (SettingsScreen). See coordinator wiring below.
- Telegram landing: logo circle, rise stagger (60ms steps), exact benefit
  copy (Private / Everywhere / Free), `TcActionPill` Connect Telegram
  52dp/36dp badge with plane badge icon.
- Phone: centred logo tile + heading + subcopy, country button 58dp,
  exact helper copy with the selected dial code, trunk zero stripped
  before `startLogin`, Enter (IME Done) submits, `TcBlackPill` Send code.
- Country picker: custom dialog, left-aligned flag (32dp) + name, dial
  code right, search field with ink focus border (no blue), Cancel
  bottom-right, fade/scale in.
- OTP twofold (Canvas, 316x120 geometry from the UI file): two capsule
  halves + centre dash, caret chip riding the next slot with blink, half
  fills with ink and tips 4.5 degrees on the dash when it completes,
  sixth digit auto-submits after the join beat, halves join into one bar
  and wind up a notch at a time while checking, success folds into a
  green tick with expanding ring (held about 1.4s at the parent before
  Cloud/2FA swaps in, responsibility dialog waits for the fold), wrong
  code stays on the OTP screen: seam opens, red mark, shake, status line
  shows the rejected code struck through. Paste code button (clipboard
  digits), Resend with 0:30 countdown, "Did not get it?" helper,
  never-share warning card, Verify pill (Checking / Verified states),
  Enter submits, field autofocuses after 380ms.
- 2FA: centred lock tile (ink tile light, white tile dark), heading
  "Two-step password", Password field with show/hide, never-share
  warning, Unlock pill, Enter submits.
- Search: scope toggle removed; one pill bar (no blue focus border, ink
  cursor), back circle, chip row always visible, device + cloud results
  combined in one list under "On this device" / "Telegram cloud" section
  counts, same chip filters both, result rows animate in.
- Upload cloud animation dialog wired to the real
  `TelegramStorage.uploadAutoSorted` `onProgress` (per-file percent,
  index, phase) and to the Saved Messages fallback completion callback:
  file card rises into the glossy cloud mouth and fades as it is masked,
  liquid fill with sloshing wave surface + percent pill, cloud gulps on
  each file done, final green check draws with rings and sparks, failure
  returns the card tilted with a red badge, status line and Retry
  (re-runs the failed items if their temp copies still exist, otherwise
  reopens the picker). "Uploading N of M" title for multi-select,
  Original quality badge reads the persisted Settings toggle
  (`appSettings.originalQuality`, default on) and the done message only
  claims original quality when it is on. Hide keeps uploading with a
  mini pill above the nav showing progress; tapping it reopens the
  dialog. Preparation errors surface in the same dialog as failure.
- Files: header is title + search/sort/grid circles only (overflow menu
  and subtitle removed; hidden-files toggle, change folder and refresh
  moved into the sort sheet under the sort rows + folders-first switch).
  Long-press a file to multi-select (ring + check badge), action bar
  uploads the selection to the cloud through the same upload path.
  Breadcrumbs, in-folder search (no blue border), grid/list kept.
- SavedMessages (Cloud): back circle always (Home at root, Cloud inside
  a folder), acct line "Connected · name", Upload `TcActionPill` +
  New folder white pill (52dp), Original quality badge + "Select one or
  more files" hint (picker is multi-select), Folders label with count +
  Overview action, breadcrumb chip "Telegram Cloud", Files count label
  inside a folder, create-folder dialog Enter submits.
- Vault return-to-origin: origin is tracked (`vaultFromSettings`); the
  Home screen is passed an `onVaultClosed` callback that reopens Settings
  when the vault was opened from there. See wiring below.
- Normal font everywhere, no em dashes in touched copy, light/dark
  variants for OTP, warnings, upload dialog and nav via Sector A palette
  plus `isSystemInDarkTheme()` in this file's own surfaces.

## Coordinator wiring still needed

1. REQUIRED for compile: `CloudFoldersScreen` needs the new parameter
   MainActivity now passes:
   `onVaultClosed: () -> Unit = {}` and must call it when the vault
   closes (Lock now and PIN cancel), i.e. whenever vaultStage returns
   to 0 after being open. Without it the vault-from-Settings return
   cannot be detected from MainActivity (VaultScreen is private there).
2. Home card-level first-entry stagger, exact Home section order, dark
   card logo and Connect pill 52/36 are in CloudFolders.kt (another
   sector). MainActivity only adds the whole-screen fade-up. Home/Tools
   scroll-to-top on active-tab re-tap and Home scroll preservation need
   a scroll-state parameter on `CloudFoldersScreen` / `ToolsScreen`.
3. Original quality off: the badge and copy now reflect the toggle, but
   uploads are still sent as original documents. Actual compression when
   off needs a TelegramStorage change (not this file); until then "off"
   only changes labelling, which is honest in the done message.
4. Responsibility dialog lives in CloudScreens.kt; it already matches
   the UI file copy and is shown after the OTP fold. Its dialog
   fade/scale is Material's default there.
5. Dark theme: root now provides `LocalTcDarkTheme` from the system
   setting, so Sector A components switch. Screens hard-coding
   `TcInk`/`TcCard`/white (including parts of this file outside the
   surfaces above) still render light until they use `tcCurrentPalette()`
   or a real dark setting exists in Settings.
6. Search cloud rows open the Cloud Search screen (existing behaviour);
   opening the exact cloud file from combined search needs a callback
   into the cloud file viewer.
7. Status bar icon colour during the black splash is host-controlled
   and not changed here.

## Risks / not checked

- Not compiled (per instructions). Brace balance and import/reference
  checks done by hand. Watch at compile: `onVaultClosed` (item 1),
  `Tab.entries`, `WindowInsets.ime` opt-in, `Modifier.animateItem()`,
  `combinedClickable` opt-in, `PathMeasure.getSegment`, Canvas
  `drawText`, `CubicBezierEasing` overshoot values, Sector A API names
  (`TcSplashScreen`, `TcFloatingBottomNav`, `TcNavItem`, `TcActionPill`,
  `TcBlackPill`, `TeleCloudLogo(modifier, bitmap)`,
  `TeleCloudBackground`, `LocalTcDarkTheme`, public `TcEase`).
- OTP success hold: if TDLib goes CHECKING_CODE straight to AUTHORIZED,
  the cloud screen swap is delayed about 1.4s for the tick fold; the
  responsibility dialog and storage setup still run after.
- Resend reuses `startLogin` with the same number; if TDLib rejects a
  resend while already waiting for a code, the error lands on the OTP
  screen as a failed state with the struck code. A dedicated resend API
  in TelegramClientManager would be cleaner.
- Upload percent is per file (UI file behaviour); the liquid resets per
  file in a multi-select queue while the title counts N of M.
- Not device-tested: keyboard nav hide, OTP canvas geometry on narrow
  screens, upload dialog on small heights.
