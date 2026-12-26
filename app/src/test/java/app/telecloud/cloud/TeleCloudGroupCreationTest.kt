package app.telecloud.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression guard for the v0.4.3 bug: TeleCloud rooms were created
 * with CreateNewSupergroupChat(title, true, false, ...), which is
 * isChannel = true, isForum = false, so Telegram made channels with
 * no topics instead of groups, and setup failed before creating the
 * TeleCloud tab.
 *
 * Every TeleCloud room and folder group is built from
 * [ForumGroupCreation.args]; these tests pin its values so a channel
 * can never ship again.
 */
class TeleCloudGroupCreationTest {

    @Test
    fun forumGroupArgsAreGroupNotChannel() {
        val args = ForumGroupCreation.args(
            "TeleCloud Photos",
            "Private TeleCloud storage room. Files here belong to your account."
        )
        assertFalse("isChannel must be false: rooms are groups", args.isChannel)
        assertTrue("isForum must be true: topics must work", args.isForum)
        assertEquals("TeleCloud Photos", args.title)
    }

    @Test
    fun everyRoomTitleUsesForumGroupArgs() {
        val titles = StorageCategory.entries.map { it.roomTitle } +
            TelegramStorage.ALL_BACKUP_TITLE
        assertEquals(6, titles.size)
        titles.forEach { title ->
            val args = ForumGroupCreation.args(title, "description")
            assertFalse("$title must not be a channel", args.isChannel)
            assertTrue("$title must be a forum group", args.isForum)
        }
    }

    @Test
    fun folderGroupArgsAreForumGroup() {
        // TelegramClientManager.createFolder builds from the same args:
        // folder groups need topics, so they are forum groups too.
        val args = ForumGroupCreation.args(
            "My Folder", "Private file storage created by TeleCloud"
        )
        assertFalse(args.isChannel)
        assertTrue(args.isForum)
    }

    @Test
    fun creationConstantsStayPinned() {
        assertFalse(ForumGroupCreation.IS_CHANNEL)
        assertTrue(ForumGroupCreation.IS_FORUM)
        assertTrue(ForumGroupCreation.selfCheck().isEmpty())
    }

    @Test
    fun storageRoutingSelfCheckPasses() {
        // Includes the ForumGroupCreation guard cases.
        assertEquals(emptyList<String>(), StorageRouting.selfCheck())
    }
}
