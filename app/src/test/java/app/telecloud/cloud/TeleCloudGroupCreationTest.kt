package app.telecloud.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression guard for the v0.4.3/v0.4.5 bug: TeleCloud rooms were
 * created with the two booleans passed positionally, and Telegram
 * made channels with no topics instead of groups (again in v0.4.5,
 * from the order current TDLib docs list, on the pinned TDLib build).
 * Positional order is never trusted: both creation sites use the
 * no-arg constructor plus named field assignment.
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

    @Test
    fun tdApiFieldsExistAndTakeNamedAssignment() {
        // Reflection on the generated TdApi of the pinned TDLib: the
        // field names both creation sites assign must exist and hold
        // isForum=true / isChannel=false after named assignment.
        val clazz = Class.forName("org.drinkless.tdlib.TdApi\$CreateNewSupergroupChat")
        val request = clazz.getDeclaredConstructor().newInstance()
        val args = ForumGroupCreation.args("TeleCloud Photos", "description")
        clazz.getField("title").set(request, args.title)
        clazz.getField("isForum").setBoolean(request, args.isForum)
        clazz.getField("isChannel").setBoolean(request, args.isChannel)
        clazz.getField("description").set(request, args.description)
        clazz.getField("location").set(request, null)
        clazz.getField("messageAutoDeleteTime").setInt(request, 0)
        clazz.getField("forImport").setBoolean(request, false)
        assertTrue(clazz.getField("isForum").getBoolean(request))
        assertFalse(clazz.getField("isChannel").getBoolean(request))
        assertEquals("TeleCloud Photos", clazz.getField("title").get(request))
    }

    @Test
    fun noPositionalSupergroupConstructorRemains() {
        // Source scan: every CreateNewSupergroupChat in main sources
        // must be the no-arg constructor with named fields.
        val roots = listOf(
            File("src/main/java/app/telecloud/cloud"),
            File("app/src/main/java/app/telecloud/cloud")
        )
        val dir = roots.firstOrNull { it.isDirectory }
            ?: throw AssertionError("main sources not found from " +
                File(".").absolutePath)
        var sites = 0
        dir.listFiles { f -> f.extension == "kt" }?.forEach { file ->
            val text = file.readText()
            Regex("CreateNewSupergroupChat\\(").findAll(text).forEach { m ->
                sites++
                assertTrue(
                    "${file.name}: positional CreateNewSupergroupChat " +
                        "constructor is banned; use named fields",
                    text.startsWith("CreateNewSupergroupChat().apply", m.range.first)
                )
            }
        }
        assertEquals("both creation sites must exist", 2, sites)
    }

    @Test
    fun setupErrorTextDedupesPerGroupRepeats() {
        val wall = listOf(
            "TeleCloud Photos", "TeleCloud Videos", "TeleCloud Audio",
            "TeleCloud Documents", "TeleCloud Others", "TeleCloud All Backup"
        ).joinToString(" ") {
            "Could not set up the \"$it\" group: Telegram created a " +
                "channel instead of a group. Tap Retry setup."
        }
        val short = SetupErrorText.short(wall)
        assertTrue(short.length <= 280)
        assertEquals(1, short.split("channel instead").size - 1)
    }
}
