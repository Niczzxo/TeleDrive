# TeleCloud Telegram storage design

Sector C implementation: `app/src/main/java/app/telecloud/cloud/TelegramStorage.kt`
(+ small hooks in `TelegramClientManager.kt`, AutoSync target switch in `AutoSync.kt`).
UI wiring is the coordinator's job; nothing here touches UI files.

## Architecture

Everything lives in the user's own Telegram account. No server, no paid tier.

```
Telegram chat folder tab "TeleCloud"          (createChatFolder / editChatFolder)
├── TeleCloud Photos        forum supergroup  (room)
│   ├── General topic       auto-sorted manual photo uploads
│   └── <folder topics>     user folders created with category = Photos
├── TeleCloud Videos        forum supergroup, same shape
├── TeleCloud Audio         forum supergroup
├── TeleCloud Documents     forum supergroup
├── TeleCloud Others        forum supergroup (APK/ZIP/unknown + mixed folders)
└── TeleCloud All Backup    forum supergroup (auto-backup bucket)
```

Rules implemented:

- **Folder = topic.** A user folder becomes a forum topic inside the room for
  the category chosen at folder creation (default **Others** for mixed-type
  folders — category is a creation-time choice, never guessed from contents).
  Changing a folder's category later creates a new topic in the new room and
  moves the mapping; files already in the old topic stay there (Telegram has
  no topic move) — UI should say so.
- **Manual upload auto-sorts** by type (MIME first, extension fallback) into
  the matching room's General topic. Uploading while inside a folder goes to
  that folder's topic regardless of type.
- **All Backup** collects auto-backup. Copying from All Backup to a folder is
  a copy, not a move: `forwardMessages(sendCopy = true)` — no "forwarded
  from" header, original stays in All Backup.
- **Original quality:** photos/videos are always sent as documents
  (`InputMessageDocument` + `InputFileLocal`), never photo/video messages,
  so Telegram does not compress/resize. Multi-select uploads run as a
  sequential queue with per-file progress from `UpdateFile`.
- **Honest state:** every callback is `StorageResult.Success/Failure` with
  Telegram's own error message; partial setup returns the real partial
  layout. Nothing reports success before TDLib does.

### All Backup backend choice

Its own forum supergroup room inside the TeleCloud tab, **not** Saved
Messages. Why: it sits beside the other rooms, listing/copying uses the same
topic machinery, and backup files don't mix into personal Saved Messages.
Saved Messages remains only the pre-setup fallback for auto-sync, and the
status text says so ("…to Saved Messages (All Backup not set up yet)").
Auto-sync never triggers setup from the background — rooms/tab are created
only when the user runs setup from the UI, so no surprise groups.

### Persistence

SharedPreferences `telecloud_telegram_storage` + org.json (same pattern as
`CloudFolders.kt`): chat folder id, room chatIds per category, All Backup
chatId, folder→topic mappings (folderKey, name, category, roomChatId,
topicId). `folderKey` is caller-supplied (use `TeleCloudFolder.id`).

## TDLib calls used

| Purpose | Call |
|---|---|
| Create room | `createNewSupergroupChat(title, isChannel=false, isForum=true, …)` |
| Verify room | `getChat`, `getSupergroup` (`isForum`), `toggleSupergroupIsForum` if an old room lacks topics |
| Chat folder tab | `createChatFolder`, `getChatFolder`, `editChatFolder` (union of included chats), `updateChatFolders` to adopt an existing "TeleCloud" tab after reinstall |
| Folder topic | `createForumTopic`, `getForumTopics` (verify mapping still exists) |
| Upload | `sendMessage(chatId, MessageTopicForum(topicId) or null, …, InputMessageDocument)`; progress/completion via `updateFile`, failure via `updateMessageSendFailed` |
| Copy | `forwardMessages(toChat, MessageTopicForum, fromChat, ids, null, sendCopy=true, removeCaption=false)` |
| List room / All Backup | `getChatHistory` (same as Saved Messages listing) |
| List one topic | `searchChatMessages` with `topicId = MessageTopicForum` (`getChatHistory` has no topic parameter) |
| Delete | `deleteMessages(revoke=true)` |

Newer/unstable-arity classes are built via default constructor + field
assignment to survive TDLib version bumps (CI pins tdlib/td `ba53e6a`).

## Public API (TelegramStorage)

- `TelegramStorage.get(context)` singleton; `classify(name, mime)` static.
- `layout()`, `isSetUp()`, `folderMappings()`, `folderMapping(key)`, `forgetFolder(key)` (local only).
- `ensureStorage(cb)` — create/verify rooms + All Backup + tab. Idempotent.
- `ensureFolderTopic(folderKey, folderName, category = OTHERS, cb)`.
- `uploadAutoSorted(items, deleteSourcesAfterUpload, waitForUploadComplete, onProgress, onComplete)`
- `uploadToFolder(folderKey, folderName, category, items, …)` — ensures topic first.
- `uploadToAllBackup(items, …)` — used by AutoSync.
- `copyFromAllBackupToFolder(messageIds, folderKey, folderName, category, cb)`, generic `copyMessages(...)`.
- `listRoomFiles(category, fromMessageId, limit, cb)`, `listAllBackupFiles(...)`,
  `listFolderFiles(folderKey, …)`, `listChatFiles(chatId, topicId, …)` →
  `StorageFilePage(files, nextFromMessageId, canLoadMore)`.
- `deleteMessages(chatId, messageIds, cb)`.
- Callbacks on main thread. Upload completion: `waitForUploadComplete=true`
  waits for TDLib upload-finished; `false` = Telegram accepted the message
  and TDLib continues in background (old auto-sync contract).
  `deleteSourcesAfterUpload` deletes temp copies only after upload
  completion, never while TDLib is still reading them.

`TelegramClientManager` additions (auth behaviour unchanged):
`addUpdateListener/removeUpdateListener`, `sendRaw(...)`,
`savedMessagesChatIdOrZero`, `currentUserIdOrZero`, `toCloudFile` now
`internal` so both layers list files identically.

## Implemented vs partial vs not feasible

Implemented: tab + 6 forum rooms ensure/verify/recreate, folder topics
create/verify/recreate, auto-sort + in-folder + All Backup uploads as
documents with progress queue, copy-without-header from All Backup,
room/topic/All Backup listing with paging, delete, persisted mapping,
AutoSync → All Backup with honest Saved Messages fallback (dedupe
MediaStore ID + SHA-256, Wi-Fi/charging, notifications untouched).

Partial / limits to know:
- **Chat folder tab can fail** if the account hit Telegram's free
  chat-folder limit. Rooms still work; `ensureStorage` returns Failure with
  the real layout in `partial`, and `layout.hasChatFolderTab` is false.
- **Reinstall adoption:** rooms are re-created if no mapping is persisted
  (old rooms remain in Telegram, untouched). The tab is adopted by name only
  if `updateChatFolders` arrived before setup runs. Folder topics likewise
  re-created; old topics remain.
- **Topic verify** searches by folder name (limit 100); a renamed-in-Telegram
  topic or >100 same-name matches can cause a duplicate topic to be created.
- **Upload wait** has no timeout: with `waitForUploadComplete=true` a stalled
  network leaves the queue on that file (progress shows the truth) instead of
  faking completion. UI should offer cancel later if wanted.
- **Copy refusal:** messages Telegram won't copy return null entries; the
  result is Failure with copied count + the ids that did copy in `partial`.
- Room titles are `TeleCloud Photos` etc. (identifiable outside the tab);
  rename the constants in `StorageCategory`/`ALL_BACKUP_TITLE` if exact
  `Photos`-style titles are preferred — only affects newly created rooms.

Not feasible in TDLib/Telegram: moving a topic between groups, moving files
between topics without copy+delete, a real folder hierarchy inside Telegram
(subfolders stay an app-side concept), guaranteeing "no website"-style
proofs — n/a here.

## Test steps for Rafsan (after coordinator wires a setup button)

1. Sign in to Telegram in TeleCloud. Run storage setup once.
   Expect: success message; in the Telegram app a **TeleCloud** tab appears
   with 6 groups: TeleCloud Photos/Videos/Audio/Documents/Others/All Backup,
   each with topics enabled (General topic visible).
2. Run setup again. Expect: success, **no duplicate** groups/tab.
3. Create a folder "Family" with category Photos. Expect: a "Family" topic
   inside TeleCloud Photos in Telegram.
4. Upload a photo + a PDF + an APK from the main upload button.
   Expect: photo in TeleCloud Photos (General), PDF in Documents, APK in
   Others — each as a **document** (file icon, original size, no compression;
   compare byte size with the original).
5. Open folder "Family", upload a video there. Expect: it lands in the
   Family topic even though it is a video.
6. Turn on auto-sync, take a new photo. Expect: it appears in
   **TeleCloud All Backup**; status text says "Synced … to All Backup".
   (Before step 1, status must instead say Saved Messages / not set up.)
7. Copy that photo from All Backup into "Family". Expect: file exists in
   **both** All Backup and the Family topic, with no "Forwarded from" header.
8. Kill the app mid-upload of a large video, reopen. Expect: progress/state
   is honest (still uploading or failed), never shown as done if it isn't.
9. Delete the Family topic inside Telegram, then upload to Family again.
   Expect: topic recreated, upload succeeds.
10. If your Telegram already has the max free chat folders: setup should
    report rooms ready but tab creation failed with Telegram's reason —
    not a fake success.
