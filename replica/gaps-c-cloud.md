# Sector C gaps: Cloud / Files / Tools / Settings / Vault

Source of truth: telecloud-ui-file.html. Files owned: CloudScreens.kt,
CloudFolders.kt, ToolsScreen.kt, SettingsScreen.kt. No compile/push/version.

## Done this pass
- Cloud overview: "Used in TeleCloud" dark card with logo tile + Unlimited pill,
  exact unlimited copy, Updated just now line, Activity placeholder tiles
  removed (no invented numbers). Gallery/Search chips are equal-width pills;
  thumbnail fade respects animations-off. Search empty copy matches UI file.
- Home/cloud folders: equal Upload/Folder pills, folder glyph in colour-tinted
  tile (colours/star/subfolders already present), Auto-sync moved after
  Phone storage per UI file order. No fake counts before login (dark card
  shows Connect Telegram, no numbers).
- Vault (in CloudFolders.kt): first-opening intro on solid background
  (shield stage, pulse ring, staggered pills at UI-file timings, title/sub,
  tap to continue, 2.9s auto), honest pills (PIN protected / kept privately
  on this device / only you; no AES or end-to-end claim, files are not
  encrypted). PIN pad: perfect 66dp circles, 0 in middle column, backspace,
  dots, green open-lock ring 580ms then open, single stage state machine so
  no double-open flicker, animations-off skips intro and shortens unlock.
  New PINs are 4 digits with confirm phase; legacy longer PINs still unlock
  (auto-check from 4 digits, Unlock button fallback). Vault screen: equal
  Add to vault / Lock now pills, "Vault files - N" label, staggered rows
  (420ms, 170/240/310/360ms delays), honest footer, Lock now closes to the
  underlying screen.
- Tools: row copy matches UI file (Duplicates, Recycle bin, Apps), honest
  Compress/Extract copy (ZIP only, chosen destination). Storage analyzer:
  dark storage card first, By type, Largest folders, Largest files, then
  Free up space (Large files / Duplicates) wired to the real tool pages.
  Pastel chips + chevrons come from UiTheme ToolRowContent (Sector A).
- Settings: exact section order Appearance, File management, Security,
  Sharing, Transfers, Folder sync (+ auto-sync card), Storage, Advanced,
  About, Account (Connect / Sign out of Telegram) at the bottom. Theme row
  shows selected theme, Silver Glass subtitle "Frosted glass finish",
  File links naming with connect-first subtitle, Original quality toggle
  added (persisted AppSettings.originalQuality, default on), exact subtitles
  for app lock / confirm deleting / rebuild / cache. No Pro, Remove ads,
  prices or Restore purchase anywhere in the four files. No em dashes.

## Coordinator / other-sector items (not edited here)
- Files list/grid toggle + sort sheet slide-up + document/APK rows live in
  MainActivity.kt (LocalFilesScreen, sort sheet around line 856, grid toggle
  line 679). Same-section back/scroll is MainActivity navigation.
- Saved Messages screen lives in MainActivity.kt SavedMessagesScreen
  (line 1484): UI file order is back, title + "N files - synced", search
  circle, search bar, wide "Upload to Saved Messages" pill, list. Upload
  entry must stay multi-select there.
- Vault origin: Settings onOpenVault (MainActivity lines 398-402) closes
  Settings and switches to Home, so Lock now lands on Home, not back in
  Settings. Fix in MainActivity if return-to-origin is required.
- Original quality toggle is persisted but the upload path
  (MainActivity/TelegramStorage/AutoSync) does not read it yet.
- Logo: no logo drawable exists in res (only launcher mipmap), so cloud
  overview/About/home use a cloud glyph tile. Sector A/coordinator to add
  the real logo asset if wanted.
- Tools Files group keeps an extra "Settings" row (unique prefs: hidden in
  storage scan, full paths) that the UI file does not have; removing it
  would orphan those toggles.
- Vault settings screen (change PIN, auto-lock) from the UI file does not
  exist in the app; vault header lock circle locks instead of opening it.
- Cloud overview Structure tiles use loaded counts only (folderCount is all
  local folders from the caller); subfolder/linked split is not passed in.
- Gallery month grouping needs a date field on TelegramCloudFile
  (TelegramClientManager), not present today.
- Dark theme: UI file settings offer Paper + Silver Glass only; no dark
  theme toggle was added. Contrast relies on Sector A UiTheme.
