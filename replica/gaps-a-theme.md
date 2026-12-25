# Sector A gaps: theme / look system + splash / onboarding / permission

Source of truth: `~/workspace/your_files/telecloud-ui-file/telecloud-ui-file.html`
(final cascade values; the file layers several passes, later rules win).
Files edited: `UiTheme.kt`, `Onboarding.kt` only. No compile, no version
bump, no push (coordinator compiles).

## Gaps found in v0.4.0 code

Theme (`UiTheme.kt` before):
- Flat opaque white cards (`TcCard` fill, single 5dp shadow, 24dp radius).
  No glass translucency, no neumorphic dual shadows, no pressed inset
  state anywhere.
- Background was a plain blue-grey vertical gradient + white top glow.
  UI file phone background is a lighter base (`#EEF2F6 -> #DDE6EE ->
  #B9C7D6`) with four colour glows (blue top-left, teal right, violet
  left, orange bottom-right).
- No dark-theme tokens at all: no white-pill/black-text selected state,
  no dark glass, no lightened dark muted/faint text.
- Light muted text too pale (`#656C72`); UI file contrast pass uses
  muted `#3F4A57`, faint `#4E5A68`, nav unselected `#333E4B`, dots
  `#667585` (dots were near-white on light).
- Chips sized by content (unequal widths/heights in a group); UI file
  pill groups are equal-size (onboarding chips 36dp high equal shares,
  chip rows 132x40, segmented buttons 38dp equal, paired pills equal).
- No 52dp action pill with 36dp arrow badge component (Connect / Allow
  access were hand-built at 64dp with a 42dp badge in onboarding).
- No PIN pad component (60dp perfect circles, 12dp gaps, slate raised
  keys, inset pressed), no PIN dots component.
- No floating glass bottom-nav component/tokens (64dp white-glass pill,
  sliding black pill, centre circle, green connected dot). MainActivity
  hand-builds a 56dp opaque bar (not my file; see wiring below).
- No splash at all in the app. UI file: black `#05070A`, centred 80dp
  logo radius 22, scale 0.92 + fade in 450ms, hold to about 1.25s,
  fade out 500ms; reduced motion 150ms.
- No logo asset in `res/drawable` (only `mipmap-anydpi-v26/ic_launcher.xml`
  referencing a missing-looking `@drawable/ic_launcher_foreground`).
  Logo source is `~/workspace/user/files/1000022466_30_zvgz.webp`
  (dark navy tile, blue cloud + paper plane).
- Headings were Bold; UI file headings are Manrope 800, letter-spacing
  -0.02em, line-height 1.14. Manrope is not bundled in the app, so the
  normal system sans is used (no handwriting font anywhere).

Onboarding (`Onboarding.kt` before):
- Page 1: plain ring with cloud icon (no logo, no progress arc, no
  fly-chip), mock rows ticked on a simple timer, wrong sample names
  (Photo.jpg), heading/body copy differed from UI file.
- Page 2: search text was "sample", chips unequal, skeleton was
  shimmer bars, results were generic rows. UI file types "holiday"
  over skeleton, then results with highlight, then Photos chip selected
  and non-matches dimmed, match line "1 photo matches holiday".
- Page 3 was device tiles (Android/iOS/Windows/macOS, "Starred once,
  synced everywhere"). UI file page 3 is six file tiles in a circle
  around the centre logo: Photos, Videos, Documents, APK, ZIP, Music
  clockwise from top, 108dp orbit, dashed orbit ring, connector lines,
  black star badges with gold stars, clockwise pop-in, heading
  "Every file, one cloud."
- Page 4: shield icon in a pale circle, benefit pills unequal widths,
  copy differed. UI file: shield outline draws, fills black, white
  tick draws, pulse ring, equal-size 40dp benefit pills staggered in.
- Brand row used a blue cloud tile instead of the logo; Skip pill was
  opaque white; dots 9dp/30dp pale; next button 64dp (UI file 58dp,
  dots 8dp/24dp, Skip 36dp glass pill, brand logo 27dp + 17sp name).
- Permission primer: folder icon + floating tiles + lock at bottom
  right, "Your files" line under the folder, Allow pill 64dp/42dp
  badge, copy differed. UI file: drawn yellow folder with label inside
  the front ("Your files / Photos · Videos · Docs"), photo/video/doc
  cards float out in a 4.4s loop, lock badge top right dark to green,
  Allow access pill 52dp with 36dp badge, exact primer copy.
- Page transitions were fade only; UI file crossfades with a small
  slide, heading/subcopy slide in staggered, next tap locked 420ms,
  dots clickable.

## Exact values taken from the UI file

- Ink `#12171B`, dark card `#20252B`, blue `#5A8DFF`, sky `#2F9BE8`,
  green `#1F9D55`, red `#D64545`, card white `#FCFEFB`, folder yellow
  `#F3B539`, star gold `#F5B921`, splash black `#05070A`.
- Glass: `linear-gradient(145deg, white .70, white .40)`, strong
  `.86/.66`, soft white `.46`, border white `.72`; dark glass
  `rgba(48,61,78,.80) -> rgba(17,23,32,.86)`, border white `.20`.
- Neumorphism raised: `-6px -6px 14px white .90, 7px 8px 18px
  rgba(110,132,165,.34)` + top inner highlight; small `-3/-3/8` and
  `4/5/10`; pressed inset `3/3/7 rgba(110,132,165,.38)` +
  `-3/-3/7 white .85`; dark raised `-5/-5/12 white .35, 7/9/20
  rgba(10,18,32,.38)`; dark pressed inset black `.45` / white `.18`.
  Dark theme neu light white `.08`, dark black `.60`.
- Radii: card 26, mock/file row 24, tile/result 22, dark card 27,
  pills 999, logo 24% of tile.
- Selected: light black gradient `#1D242C -> #12171B`, white text;
  dark white gradient `#FFFFFF -> #E9EEF4`, ink text, badge inverted.
- Bottom nav: height 64, padding 6, white glass `.96/.88`, border
  white `.90`, sliding pill height 52, selected flex 1.75, centre
  flex 1 circle, label reveal, unselected `#333E4B` (dark `#C6D3E4`),
  green dot 9dp.
- Action pill: height 52, badge 36, arrow 18, padding left 20 right 8
  (connect) / 12 (allow), badge shifts +3 while pressed, press scale
  .975. Black pill press .965, chip .94, circle .90, card .982.
- PIN: keys 60dp circles, gap 12, digit 22 bold, fill white ->
  `#DFE8F1`, border ink `.24` 1.5dp; dark fill white `.26/.12`,
  border white `.42`; dots 13dp gap 12.
- Motion: ease `cubic-bezier(.22,1,.36,1)`, spring
  `cubic-bezier(.34,1.45,.4,1)`; press 160ms; backup loop 4.2s
  (rows start 250/1450/2650ms, 1s each, ring arc, fly-chip); search
  loop 5.6s (skeleton 700, typing to 1900, results to 3400, matched
  to 5200); orbit lines/stars loop 4.6s, tile pop .5s spring stagger
  100ms clockwise, star stagger 250ms; shield draw .95s, tick from
  .55s, benefits stagger 620/780/940/1100ms, pulse 2.6s from 1.15s;
  primer cards/lock loop 4.4s; splash in 450ms, hold to 1.25s, out
  500ms, reduced 150ms.

## Changes made

`UiTheme.kt` (all existing public signatures kept; see API below):
- Tokens above; `TcMuted` deepened to `#3F4A57`, `TcGradient` updated
  to the phone-bg base, `TcFaint/TcSky/TcRed/TcStarGold/TcSplashBlack`,
  radii and easing constants added.
- `LocalTcDarkTheme` + `TcPalette` / `tcPalette(dark)` /
  `tcCurrentPalette()` for light/dark switching.
- `TeleCloudBackground` now paints the four colour glows (dark variant
  included); `TcTopGlow` kept for MainActivity's own background.
- `Modifier.tcGlassSurface(...)`: one-pass frosted fill + hairline
  border + dual neumorphic shadows + pressed inset well.
  `Modifier.tcPressableGlass(...)`: same with press scale + inset while
  pressed. `pressScaleClick` kept, plus a pressedScale overload.
- `WhiteCard` is now a 26dp glass card; `PillChip` glass/black 40dp;
  `BlackCircleButton` black/white circle press .90; `HandHeading`
  ExtraBold -0.02em; `EmptyState` glass orb; `tcShimmer` sweep;
  `ToolRowContent` pastel glass tile with deepened glyph colours;
  `FileTypeBadge` tinted glass tile. `fileKindColor` deepened to the
  UI file tile colours (Docs red, Folders amber, Videos purple,
  Audio teal). This recolours existing rows; intended parity.
- New components: `TcGlassCard`, `TcDarkGlassCard`, `TcWhiteCircleButton`,
  `TcActionPill` / `TcConnectPill`, `TcBlackPill`, `TcEqualPillGroup`,
  `TcSegmentedTabs`, `TcSearchPill`, `TcSwitch`, `TcFloatingBottomNav`
  (+ `TcNavItem`), `TcPinPad`, `TcPinDots`, `TeleCloudLogo`,
  `TcSplashScreen`.

`Onboarding.kt`: rewritten to the UI file structure/order/copy
(normal font, no em dashes):
1. Backup ring with logo, black progress arc, fly-chip, mock card
   Trip.jpg / Notes.pdf / Clip.mp4 with Waiting / % / green tick,
   "Your Telegram, now a cloud drive."
2. Search pill typing "holiday" with caret, equal chips
   All/Photos/Docs/Videos (tap stops the loop state like the UI file),
   skeleton rows, highlighted results, dimmed non-matches, match line,
   "Everything, in its place."
3. Six file tiles Photos/Videos/Documents/APK/ZIP/Music on a 108dp
   orbit around the centre logo, dashed orbit ring, connector lines
   drawing clockwise in a 4.6s loop, star badges popping, clockwise
   tile pop-in, "Every file, one cloud."
4. Shield draw/fill/tick, pulse ring, equal-size benefit pills,
   "Private by design."
5. Permission primer: yellow folder with inside label, photo/video/doc
   cards floating out, lock badge dark to green top right,
   "One last thing.", Allow access 52dp pill; real permission request
   kept from before. Skip goes to primer, Not now finishes, dots
   clickable, next tap lock 420ms, footer dots 8/24dp + 58dp next.
- Animations off: every mock shows its end state, no loops, instant
  page change. The existing `animationsEnabled` parameter and
  `LocalTcAnimationsEnabled` are honoured.

## New component API for other sectors

```kotlin
// Theme switch (coordinator provides at root; default light)
CompositionLocalProvider(LocalTcDarkTheme provides isDark) { ... }
val palette = tcCurrentPalette()          // ink/muted/faint/selected...
val palette2 = tcPalette(dark = true)     // outside composition

// Surfaces (do not add background/shadow/border on top; do not clip a
// parent tightly or the outer dual shadows are cut)
Modifier.tcGlassSurface(shape, strong = false, small = false,
    pressed = false, darkSurface = false, fillColors = null,
    borderColor = null, shadowScale = 1f, dark = null)
Modifier.tcPressableGlass(shape, onClick, enabled = true, strong = false,
    small = false, darkSurface = false, pressedScale = 0.965f, ...)
TcGlassCard(modifier, radius = 26.dp, strong = false, onClick = null) { }
TcDarkGlassCard(modifier, radius = 27.dp, onClick = null) { }

// Pills and controls
TcActionPill(text, onClick, modifier, enabled = true)   // 52dp, 36dp badge
TcConnectPill(text, onClick, modifier, enabled = true)  // same, 15sp
TcBlackPill(text, onClick, modifier, enabled = true, white = false)
TcEqualPillGroup(labels, selectedIndex, onSelect, modifier,
    height = 36.dp, gap = 6.dp, fontSize = 13, enabled = true)
TcSegmentedTabs(labels, selectedIndex, onSelect, modifier)
TcSearchPill(text, modifier, placeholder = true, onClick = null)
TcSwitch(checked, onCheckedChange, modifier, enabled = true)
TcWhiteCircleButton(icon, description, onClick, modifier, size = 42)

// Bottom nav (place with 12dp side/bottom margins)
TcFloatingBottomNav(
    items = listOf(TcNavItem("Home", Icons.Default.Home), ...,
                   TcNavItem("Telegram", Icons.Default.Send,
                             showDot = connected, isCentre = true), ...),
    selectedIndex = i, onSelect = { }, modifier = Modifier)

// PIN
TcPinDots(filled = n, modifier, total = 4)
TcPinPad(onDigit = { }, onBackspace = { }, modifier, keySize = 60.dp)

// Logo + splash
TeleCloudLogo(modifier = Modifier.size(48.dp), bitmap = null)
TcSplashScreen(modifier, logoBitmap = null, animationsEnabled = null) {
    // onFinished
}
```

Existing signatures unchanged: all `Tc*` colour vals, `TcGradient`,
`LocalTcAnimationsEnabled`, `TeleCloudBackground(content)`, `TcTopGlow`,
`Modifier.tcShimmer()`, `HandHeading`, `BlackCircleButton`,
`Modifier.pressScaleClick(enabled, onClick)`, `WhiteCard`,
`LoadingState`, `EmptyState`, `FileKind`, `fileKindOf/Icon/Color`,
`FileTypeBadge`, `tcFormatSize`, `SectionLabel`, `PillChip`,
`ToolRowContent`, `onboardingDone`, `OnboardingScreen(animationsEnabled,
onFinished)`.

## Coordinator wiring still needed (not my files)

1. Splash: MainActivity has no splash state. Add `showSplash` before
   onboarding/home and render `TcSplashScreen { showSplash = false }`
   full-screen. Status bar icons should be light during splash.
2. Dark theme: no dark setting/flag exists yet (SettingsScreen theme is
   Paper / Silver Glass). When a dark flag exists, provide
   `LocalTcDarkTheme` at the root; components switch automatically.
   Screens that hard-code `TcInk`/`TcCard`/white text will not switch
   until they use `tcCurrentPalette()`.
3. Background: MainActivity paints `appSettings.backgroundBrush()` +
   `TcTopGlow()`. For the colour-glow look, wrap content in
   `TeleCloudBackground` instead (onboarding already does its own).
4. Logo asset: add the real logo to `res/drawable` (from
   `1000022466_30_zvgz.webp`) and pass its bitmap to `TeleCloudLogo` /
   `TcSplashScreen`, or replace the drawn mark. Until then the logo is
   a clean-room drawn approximation (dark tile, blue cloud + plane).
5. Bottom nav / Connect pill: MainActivity `BottomPillBar` and the home
   Connect pill can be replaced with `TcFloatingBottomNav` /
   `TcConnectPill` by their sector owners.
6. Manrope font: UI file embeds Manrope; app uses system sans. Bundle
   Manrope (OFL) if exact type is wanted; headings already use 800
   weight and -0.02em spacing.

## Risks / not checked

- Not compiled (per instructions). Import/brace/API checks done by hand;
  coordinator compile may still surface small errors. Watch:
  `PathMeasure.getSegment`, `CubicBezierEasing` spring overshoot
  (y = 1.45), `Role.Tab`, `Modifier.width(IntrinsicSize.Max)`,
  delegated `animateFloatAsState` inside `mapIndexed` in the bottom
  nav, `Double.dp` offsets on the orbit page.
- No real backdrop blur: translucent fills + dual shadows imitate the
  frosted look (the UI file itself removes backdrop-filter from
  in-flow cards for scroll performance). Over busy photo content the
  glass will look flatter than true blur.
- Neumorphic shadows draw outside component bounds. In tight lists or
  clipped parents they can overlap neighbours or be cut; rows/cards
  may need a few dp of spacing (UI file has the same behaviour).
- Visual changes to existing screens via shared components: WhiteCard
  radius 24 -> 26 and glass fill, PillChip fixed 40dp height,
  HandHeading line-height, file-kind colours (Docs red, Folders
  amber), muted text darker. Intended parity, but other sectors
  should eyeball their screens.
- Onboarding on very small heights scrolls; footer and Allow pill stay
  fixed. Not device-tested.
- Splash/onboarding status-bar icon colour is host-controlled and not
  changed here.
