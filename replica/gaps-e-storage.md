# Sector E: TeleCloud Telegram storage audit + fix (v0.4.1)

Rafsan's model, explicitly: EACH category gets its OWN separate Telegram
forum group (Photos group, Videos group, Audio group, Documents group,
Others group, All Backup group). Never one merged group. Inside each group,
separate topics are created: a default category topic (Photos group has a
"Photos" topic, and so on), sector topics, and one separate topic per user
folder inside the matching category group. Files route to the correct group
AND the correct topic. All six groups sit inside the TeleCloud chat folder
tab where Telegram allows. The app UI lists each group with its topics and
status.

```
Telegram chat folder tab "TeleCloud"        (createChatFolder/editChatFolder)
├── TeleCloud Photos      (separate forum group)
│   ├── Photos            default topic: general photo uploads
│   ├── Camera, Screenshots   sector topics
│   └── <folder topics>   each image folder = its own topic here
├── TeleCloud Videos      (separate forum group)
│   ├── Videos (default), Camera, Downloads, <video folder topics>
├── TeleCloud Audio       (separate forum group)
│   ├── Audio (default), Music, Voice, <audio folder topics>
├── TeleCloud Documents   (separate forum group)
│   ├── Documents (default), PDFs, Office, <document folder topics>
├── TeleCloud Others      (separate forum group)
│   ├── Others (default), Apps, Archives, <other/mixed folder topics>
└── TeleCloud All Backup  (separate forum group)
    ├── All Backup        default topic: auto-backup lands here
    └── Photos, Videos    sector topics
```

## Why v0.4.0 could look like nothing happened (audit findings)

1. Setup ran silently on login (MainActivity LaunchedEffect) with no
   progress and no visible success; a failure went into the auth message,
   which later status publishes overwrite. No manual setup/retry button
   existed anywhere in Cloud overview or Settings.
2. No sector/default topics were created at all. Groups were created with
   topics enabled, but inside each group there was only the automatic
   General topic. Auto-sorted uploads went to General (topicId null).
3. Folder topics were never wired: `ensureFolderTopic`, `uploadToFolder`,
   `copyFromAllBackupToFolder`, room/topic listing had zero callers.
   Folder creation in the UI created a separate private group per folder
   (TelegramClientManager.createFolder), not a topic in a category group.
4. If the TeleCloud tab failed (Telegram free chat-folder limit),
   `ensureStorage` returned Failure even though all groups existed, and
   the upload path treated any Failure as "rooms not ready" and fell back
   to Saved Messages. Result: empty groups, files in Saved Messages.
5. Reinstall / lost mapping recreated groups and topics (duplicates); no
   search-by-title adoption for groups. A transient GetChat error on a
   mapped group also silently created a duplicate group.
6. Concurrent setup calls (login hook + upload) could race and duplicate.
7. Flood wait while creating 6 groups: real error shown only in the
   transient auth message, no retry UI, partial progress invisible.
8. Auto-sync card and Settings privacy text still said Saved Messages
   always, even when All Backup was the real target. Auto-sync also
   required the full layout before using All Backup.
9. classify gaps: opus/m4v/heif/avif/epub/odt etc fell to Others; APK/ZIP
   MIME types were only caught by extension.

## Fixes in this sector (TelegramStorage.kt, AutoSync.kt, CloudScreens.kt, SettingsScreen.kt)

- Setup is phased with visible progress (`SetupProgress`): checking/
  creating each of the 6 separate groups, creating topics in each group,
  backfilling one topic per existing user folder, then the TeleCloud tab.
  Every created group/topic is persisted immediately (commit), so retry
  after flood wait or app death resumes without duplicates.
- Default + sector topics created in EVERY group at setup
  (`StorageRouting.DEFAULT_SECTORS`, TelegramStorage.kt:129), matched by
  exact name via getForumTopics before creating, ids persisted in
  `sector_topics`. Topic creation failure = exact Telegram error +
  partial layout + Retry in UI; retry creates only what is missing.
- Existing folders backfilled during setup (folderStep,
  TelegramStorage.kt:559): each folder gets its own topic in its category
  group (category from existing mapping, else Others, the mixed default;
  TeleCloudFolder has no category field yet, see wiring below).
- Adoption instead of duplicates: mapped group verified with GetChat;
  transient errors fail honestly instead of recreating; missing/lost
  mapping searches existing chats (getChats main list, 100 most recent,
  exact title + non-channel supergroup) and adopts before creating.
  Folder topics likewise adopt an existing exact-name topic first.
  One setup run at a time; extra callers join the same run.
- Tab failure is now a warning, not setup failure: groups/topics succeed,
  reason kept in `StorageLayout.chatFolderWarning` and shown in UI.
  Uploads therefore use the groups even at Telegram's folder limit.
- Manual "Set up TeleCloud storage" card (`TeleCloudStorageSetupCard`,
  CloudScreens.kt:359) in Cloud overview and Settings: group -> topics
  tree with per-group status, folder topics list, tab status, live
  progress bar + step text, exact failure + Retry button. It also polls
  the persisted layout so login-triggered setup becomes visible there.
- Routing (all as documents, original quality; sendMessage carries
  MessageTopicForum(topicId), TelegramStorage.kt:1446-1448):

| Upload | Group | Topic | Code |
|---|---|---|---|
| Photo (manual multi-select) | TeleCloud Photos | Photos | classify:141, uploadAutoSorted:1221 |
| Video | TeleCloud Videos | Videos | same |
| Audio | TeleCloud Audio | Audio | same |
| PDF/office/text/epub | TeleCloud Documents | Documents | same |
| APK/ZIP/unknown | TeleCloud Others | Others | same |
| Upload inside a folder | that folder's category group | that folder's own topic | uploadToFolder:1249 |
| Auto-backup | TeleCloud All Backup | All Backup | uploadToAllBackup:1287, AutoSync.kt:266 |
| Copy All Backup -> folder | folder's category group | folder topic, original stays | copyFromAllBackupToFolder:1507, forwardMessages sendCopy:1567 |

  General topic is used only if setup has not created topics yet (old
  layout), never as the intended destination.
- Folder type to group is pure and explicit
  (`StorageRouting.categoryForFolderType`, :178): image->Photos,
  video->Videos, audio->Audio, document->Documents, mixed/other->Others.
- `StorageRouting.selfCheck()` (:195) holds 12 classify cases + 5 folder
  cases + default-topic presence; empty return = pass. Extension routing
  also verified by parsing the source sets with python (all cases pass).
  No compile was run in this sector (coordinator compiles).
- Auto-sync: target is the All Backup group/topic whenever that group
  exists; Saved Messages only while setup has not created it, and the
  card/status/notification text says exactly that, with the setup hint.
- Flood wait: real TDLib text kept, prefixed with a plain explanation and
  retry guidance; 300ms pacing between topic creations reduces triggers.

## Coordinator wiring needed (MainActivity.kt / CloudFolders.kt, not edited here)

1. Login hook: replace the silent ensureStorage call with the progress
   overload and surface it, for example keep a setup state shown on Home/
   Cloud, or at minimum set the auth message on success too:
   `TelegramStorage.get(context).ensureStorage(onProgress = { p -> /* show p.message + p.completedSteps/p.totalSteps */ }) { result -> /* Success: show groups ready (+ chatFolderWarning if set); Failure: show message + Retry that calls the same */ }`
   The manual card in Cloud overview/Settings already works without this.
2. Folder creation: when a folder is created, ask/record its type
   (image/video/audio/document/mixed; TeleCloudFolder needs a category
   field) and call
   `storage.ensureFolderTopic(folder.id, folder.name, StorageRouting.categoryForFolderType(type)) { ... }`
   showing failure honestly. Stop using telegramManager.createFolder
   (separate group per folder) for TeleCloud folders.
3. Upload inside a folder: call `storage.uploadToFolder(folder.id,
   folder.name, category, items, ...)` instead of uploadAutoSorted.
4. Copy from All Backup UI: `storage.copyFromAllBackupToFolder(messageIds,
   folder.id, folder.name, category) { ... }`.
5. Upload fallback: on ensureStorage Failure, if `partial?.isSetUp` is
   true the groups exist; upload to groups and show the topic/tab reason
   instead of silently using Saved Messages.
6. Optional stub/API upgrade: SearchChats/SearchChatsOnServer are not in
   the local TdApi stub, so adoption uses getChats (100 most recent main
   chats, exact title). If Rafsan has more than 100 recent chats and the
   mapping is lost, an older TeleCloud group may not be adopted and a new
   one created. Adding SearchChats to the stub + pinned API would fix it.

## Limits and how they surface

- Chat folder limit (free accounts): tab not created, exact Telegram
  reason in the setup card, groups/topics fully usable from chat list.
- Flood wait: exact error + wait/retry guidance, partial tree visible in
  the card, retry idempotent (persisted ids + getForumTopics name match).
- Permission/owner issues (group deleted, forum mode off): forum mode is
  re-enabled via toggleSupergroupIsForum; other errors surface verbatim.
- Topic list checks read the first 100 topics per group; a group with
  more than 100 topics could miss a name match and duplicate one topic.
- Not device-verified here: group/topic creation, tab creation, routing
  and flood behaviour need Rafsan's phone test after coordinator compile.

## Test steps for Rafsan (v0.4.1)

1. Sign in, open Cloud overview or Settings: the TeleCloud storage card
   lists 6 groups with topics and status. Tap "Set up TeleCloud storage"
   and watch each step (creating groups, creating topics, tab).
2. In Telegram: TeleCloud tab (if allowed) with 6 separate groups; open
   TeleCloud Photos and see Photos/Camera/Screenshots topics; same shape
   in Videos/Audio/Documents/Others/All Backup.
3. Run setup again: no duplicate groups or topics.
4. Upload a photo + video + PDF + APK together: each lands in its own
   group, in the default topic (Photos/Videos/Documents/Others), as a
   document at original size.
5. Create a folder (after coordinator wiring): its own topic appears in
   the matching group; upload inside it lands in that topic.
6. Auto-sync a new photo: it appears in All Backup group, All Backup
   topic; status text says so. Before setup it must say Saved Messages
   and why.
