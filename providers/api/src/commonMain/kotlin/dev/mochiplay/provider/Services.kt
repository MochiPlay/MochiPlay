package dev.mochiplay.provider

import kotlinx.coroutines.flow.StateFlow

@kotlinx.serialization.Serializable data class Playlist(val id: String, val title: String, val tracks: List<String> = emptyList(),
    val description: String = "", val cover: String? = null, val folder: String? = null)
@kotlinx.serialization.Serializable data class Library(val saved: Set<String> = emptySet(), val favorites: Set<String> = emptySet(),
    val disliked: Set<String> = emptySet(), val ratings: Map<String,Int> = emptyMap(),
    val pins: List<String> = emptyList(), val lists: List<Playlist> = emptyList(),
    val folders: List<String> = emptyList(), val history: List<String> = emptyList(),
    val pinModes: Map<String,String> = emptyMap())

interface LibraryService {
    suspend fun read(): Library
    /** Update atomically. Unsupported operations must not mutate the library. */
    suspend fun update(action: Action, library: Library): Library
}
@kotlinx.serialization.Serializable data class Person(val id: String, val name: String, val avatar: String? = null,
    val playing: String? = null, val following: Boolean = false, val approved: Boolean = false,
    val requested: Boolean = false)
@kotlinx.serialization.Serializable data class Community(val people: List<Person> = emptyList(), val members: Map<String,Set<String>> = emptyMap(),
    val reactions: Map<String,String> = emptyMap(), val sharing: Boolean = false, val invite: String? = null,
    val requests: Set<String> = emptySet(), val notifications: Boolean = true,
    val profile: String = "", val privateProfile: Boolean = false, val blocked: Set<String> = emptySet(),
    val roles: Map<String,String> = emptyMap(), val queue: List<String> = emptyList(), val reports: List<String> = emptyList())
interface CommunityService {
    val state: StateFlow<Community>
    suspend fun perform(action: Action, subject: String, value: String = "")
}
interface AccountService {
    val accounts: Map<String,String>
    suspend fun perform(action: Action, value: String = "")
    /**
     * Whether this service can run an interactive, multi-step sign-in (for example an Apple ID
     * password exchange followed by two-factor verification). Demo and read-only services keep
     * the default `false`.
     */
    val supportsInteractiveSignIn: Boolean get() = false
    /** Starts one interactive sign-in attempt, or returns null when not supported. */
    suspend fun signIn(): SignInSession? = null
}

/** One piece of information requested from the user during an interactive sign-in. */
data class SignInPrompt(
    val id: String,
    val label: String,
    val message: String = "",
    val secret: Boolean = false,
    /** Alternative to submitting this code, available only while this prompt is active. */
    val requestSms: (() -> Unit)? = null,
    /** When present, submit the selected zero-based index instead of free text. */
    val choices: List<String> = emptyList(),
)

/** Observable state of one interactive sign-in attempt. */
sealed interface SignInState {
    data class Prompt(val prompt: SignInPrompt) : SignInState
    data class Working(val message: String = "") : SignInState
    data class Failed(val message: String, val reason: Reason? = null) : SignInState
    data class Completed(val accountId: String, val displayName: String) : SignInState
    data object Cancelled : SignInState
}

/** A single in-flight interactive sign-in. Input values are never persisted by the UI. */
interface SignInSession {
    val state: kotlinx.coroutines.flow.StateFlow<SignInState>
    suspend fun submit(value: String)
    suspend fun cancel()
}
