package com.atlas.bigmoe

import com.atlas.bigmoe.chat.Chat
import com.atlas.bigmoe.chat.ConversationSummary
import com.atlas.bigmoe.chat.Profile
import com.atlas.bigmoe.chat.ProfileStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** "Who's chatting?" as Vocal MOE does it: tagged titles, the system prompt note, per-person chats. */
class ProfileTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun c(id: String, title: String, updated: Long = 0) = ConversationSummary(id, title, updated = updated)

    @Test
    fun namesAreNormalizedLikeVocalMoe() {
        assertEquals("Alex B", Profile.normalize("  Alex   B  "))
        assertEquals("Alex Test", Profile.normalize("Alex · Test"))
        assertEquals("", Profile.normalize("   "))
        assertEquals(32, Profile.normalize("a".repeat(50)).length)
    }

    @Test
    fun newChatTitlesAreTaggedWithTheProfilePrefix() {
        assertEquals("Alex · Grocery list", Profile.taggedTitle("Alex", "Grocery list"))
        assertEquals("Alex · Chat", Profile.taggedTitle("Alex", "   "))
        assertEquals("", Profile.taggedTitle("", "Grocery list"))
        val long = Profile.taggedTitle("Alex", "word ".repeat(30))
        assertTrue(long.startsWith("Alex · "))
        assertTrue(long.endsWith("…"))
        assertTrue(long.length <= 60)
    }

    @Test
    fun profileNamesAreReadFromTaggedTitlesOnly() {
        assertEquals("Alex", Profile.extract("Alex · Grocery list"))
        assertNull(Profile.extract("Plain untagged chat"))
        assertNull(Profile.extract(" · Leading separator"))
    }

    @Test
    fun aChatBelongsToThePersonItsTitleNames() {
        assertTrue(Profile.belongsTo("Alex · Plans", "alex"))
        assertFalse(Profile.belongsTo("Blair · Plans", "Alex"))
        assertFalse(Profile.belongsTo("Plain chat", "Alex"))
        assertTrue(Profile.belongsTo("Plain chat", ""))
        assertFalse(Profile.belongsTo("Alex · Plans", ""))
    }

    @Test
    fun drawerShowsOnlyTheCurrentUsersConversations() {
        val list = listOf(c("1", "Blair · Hi"), c("2", "Plain"), c("3", "alex · Yo"), c("4", "Alex · Again"), c("5", ""))
        assertEquals(listOf("3", "4"), Profile.visibleConversations(list, "Alex").map { it.id })
        assertEquals(listOf("1"), Profile.visibleConversations(list, "Blair").map { it.id })
        assertEquals(listOf("2", "5"), Profile.visibleConversations(list, "").map { it.id })
        assertTrue(Profile.visibleConversations(list, "Casey").isEmpty())
        val tagged = list.filter { Profile.extract(it.title) != null }
        assertTrue(Profile.visibleConversations(tagged, "").isEmpty())
        assertTrue(Profile.visibleConversations(emptyList(), "").isEmpty())
    }

    @Test
    fun chatPeopleContainsOnlyTheCurrentUser() {
        fun field(name: String) = Chat::class.java.getDeclaredField(name).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val state = field("_state").get(Chat) as kotlinx.coroutines.flow.MutableStateFlow<com.atlas.bigmoe.chat.ChatUi>
        val profiles = field("profiles")
        val oldState = state.value
        val oldProfiles = profiles.get(Chat)
        val oldResume = field("resumePending").get(Chat)
        val list = listOf(c("1", "Blair · Hi"), c("2", "Plain"), c("3", "Casey · Yo"))
        try {
            val store = ProfileStore(File(tmp.root, ProfileStore.FILE_NAME))
            store.setName("Blair")
            store.setName("Casey")
            store.setName("Alex")
            store.save()
            profiles.set(Chat, store)
            state.value = com.atlas.bigmoe.chat.ChatUi(conversations = list)
            Chat.setProfile("Alex")
            assertEquals(listOf("Alex"), Chat.state.value.people)
            Chat.setProfile("Sam")
            assertEquals("Sam", Chat.state.value.profile)
            assertEquals(listOf("Sam"), Chat.state.value.people)
            Chat.reset()
            assertEquals(listOf("Sam"), Chat.state.value.people)
            state.value = Chat.state.value.copy(conversations = list)
            Chat.setProfile("")
            assertEquals("", Chat.state.value.profile)
            assertTrue(Chat.state.value.people.isEmpty())
            Chat.reset()
            assertTrue(Chat.state.value.people.isEmpty())
        } finally {
            state.value = oldState
            profiles.set(Chat, oldProfiles)
            field("resumePending").set(Chat, oldResume)
        }
    }

    @Test
    fun theSystemPromptIsToldWhoIsChatting() {
        assertEquals("Be concise.", Profile.applyToSystemPrompt("Be concise.", ""))
        assertEquals("You are chatting with Alex.", Profile.applyToSystemPrompt("", "Alex"))
        assertEquals("Be concise.\n\nYou are chatting with Alex.", Profile.applyToSystemPrompt("Be concise.", "Alex"))
        assertEquals(
            "Be concise.\n\nYou are chatting with Alex.",
            Profile.applyToSystemPrompt("Be concise.\n\nYou are chatting with Alex.", "Alex"),
        )
    }

    @Test
    fun aNewChatIsCreatedWithTheTaggedTitleAndTheNoteInItsBody() {
        val plain = Chat.newConversationBody("Grocery list\nmore", "", "")
        assertEquals("Grocery list", plain.getString("title"))
        assertFalse(plain.has("system"))

        val withSystem = Chat.newConversationBody("Grocery list", "Be concise.", "")
        assertEquals("Be concise.", withSystem.getString("system"))

        val tagged = Chat.newConversationBody("Grocery list\nmore", "Be concise.", "Alex")
        assertEquals("Alex · Grocery list more", tagged.getString("title"))
        assertEquals("Be concise.\n\nYou are chatting with Alex.", tagged.getString("system"))
        assertFalse(tagged.has("profile"))
        assertFalse(tagged.has("profile_id"))

        val taggedNoSystem = Chat.newConversationBody("Hi", "", "Blair")
        assertEquals("You are chatting with Blair.", taggedNoSystem.getString("system"))
    }

    @Test
    fun switchingPersonResumesTheirOwnLastChat() {
        val list = listOf(
            c("a1", "Alex · Old", 1_000),
            c("a2", "Alex · New", 3_000),
            c("b1", "Blair · Hi", 5_000),
            c("p1", "Plain", 9_000),
        )
        assertEquals("a1", Profile.resumeFor(list, "Alex", "a1"))
        // Remembered chat deleted, or no longer Alex's: the latest of Alex's.
        assertEquals("a2", Profile.resumeFor(list, "Alex", "gone"))
        assertEquals("a2", Profile.resumeFor(list, "alex", "b1"))
        assertEquals("a2", Profile.resumeFor(list, "Alex", null))
        assertEquals("b1", Profile.resumeFor(list, "Blair", null))
        // Someone with no chats starts a new one; untagged chats are no one's.
        assertNull(Profile.resumeFor(list, "Casey", null))
        assertNull(Profile.resumeFor(listOf(c("p1", "Plain", 9_000)), "Alex", "p1"))
        assertEquals("p1", Profile.resumeFor(list, "", null))
    }

    @Test
    fun whoIsChattingAndTheirLastChatsSurviveRestarts() {
        val file = File(tmp.root, ProfileStore.FILE_NAME)
        ProfileStore(file).apply {
            load()
            setName("  Alex ")
            setLast("Alex", "a1")
            setLast("Blair", "b1")
            save()
        }
        val again = ProfileStore(file).apply { load() }
        assertEquals("Alex", again.name())
        assertEquals("a1", again.lastFor("alex"))
        assertEquals("b1", again.lastFor("Blair"))
        assertEquals(listOf("Alex"), again.people())

        again.forget("a1")
        assertNull(again.lastFor("Alex"))
        assertEquals("b1", again.lastFor("Blair"))
        again.setName("")
        again.save()
        assertEquals("", ProfileStore(file).apply { load() }.name())
    }

    @Test
    fun aMissingOrBrokenStoreMeansNoOneNamed() {
        val file = File(tmp.root, ProfileStore.FILE_NAME)
        assertEquals("", ProfileStore(file).apply { load() }.name())
        file.writeText("not json")
        val s = ProfileStore(file).apply { load() }
        assertEquals("", s.name())
        assertTrue(s.people().isEmpty())
    }
}
