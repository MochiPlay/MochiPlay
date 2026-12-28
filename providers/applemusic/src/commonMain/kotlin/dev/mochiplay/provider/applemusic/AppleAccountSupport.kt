package dev.mochiplay.provider.applemusic

import dev.mochiplay.applemusic.internal.platform.AmFile
import dev.mochiplay.applemusic.internal.platform.AmIOException
import dev.mochiplay.applemusic.internal.platform.AmLock
import dev.mochiplay.applemusic.internal.platform.amLogger
import dev.mochiplay.applemusic.internal.platform.AmLogger
import dev.mochiplay.applemusic.internal.platform.amNanoTime
import dev.mochiplay.applemusic.internal.platform.amSynchronized
import dev.mochiplay.applemusic.internal.platform.AmFileOutputStream
import dev.mochiplay.applemusic.internal.platform.use

import dev.mochiplay.applemusic.account.AMPTokens
import dev.mochiplay.applemusic.account.AdiWindowsProfile
import dev.mochiplay.applemusic.account.DEFAULT_STOREFRONT
import dev.mochiplay.applemusic.account.DeviceProfile
import dev.mochiplay.applemusic.account.EstablishWindowsSessionOptions
import dev.mochiplay.applemusic.account.TrustedPhoneNumber
import dev.mochiplay.applemusic.account.WindowsSessionBundle
import dev.mochiplay.applemusic.account.WindowsAuthException
import dev.mochiplay.applemusic.account.WindowsVerificationOptions
import dev.mochiplay.applemusic.account.establishStoreSession
import dev.mochiplay.applemusic.account.establishWindowsSession
import dev.mochiplay.applemusic.account.windowsVerifySMS
import dev.mochiplay.applemusic.account.provisionStoreDevice
import dev.mochiplay.applemusic.fairplay.DeviceIdentity
import dev.mochiplay.applemusic.internal.http.AmHttpClient
import dev.mochiplay.applemusic.internal.http.AmHttpException
import dev.mochiplay.applemusic.internal.crypto.AmCrypto
import dev.mochiplay.applemusic.internal.crypto.AmEncoding
import dev.mochiplay.provider.Reason
import dev.mochiplay.provider.SignInPrompt
import dev.mochiplay.provider.SignInSession
import dev.mochiplay.provider.SignInState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Pluggable boundaries for the account sign-in handshake. Production uses the concrete
 * provisioned Store ADI + Android Store direct login (`dt:66` SAP/UA) + AMP token stack; tests can
 * replace individual steps without touching Apple.
 */
internal class AppleLoginKit(
    val provisionStore: suspend (AmHttpClient, DeviceIdentity, String) -> AdiWindowsProfile =
        { http, identity, storefront -> provisionStoreDevice(http, identity, storefront) },
    val establish: suspend (AmHttpClient, EstablishWindowsSessionOptions) -> WindowsSessionBundle =
        { http, options -> establishStoreSession(http, options) },
    val acquireTokens: suspend (WindowsSessionBundle) -> AMPTokens =
        { bundle -> bundle.storeClient.acquireAmpTokens(bundle.storeSession) },
    val establishSms: suspend (AmHttpClient, EstablishWindowsSessionOptions) -> WindowsSessionBundle =
        { http, options -> establishWindowsSession(http, options) },
) {
    suspend fun establishInteractive(
        http: AmHttpClient,
        options: EstablishWindowsSessionOptions,
        verification: AppleVerification,
        savedProfile: DeviceProfile?,
    ): WindowsSessionBundle {
        // Store direct login accepts a code but cannot choose its delivery channel.
        // Leave that challenge only after the user explicitly requests SMS.
        return try {
            establish(http, options.copy(twoFactorFn = verification))
        } catch (_: SwitchToSms) {
            establishSms(http, options.copy(
                windowsProfile = savedProfile?.let { AdiWindowsProfile.fromDeviceProfile(it) },
                twoFactorFn = verification::smsCode,
                verification = WindowsVerificationOptions(method = windowsVerifySMS, selectPhone = verification::selectPhone),
            ))
        }
    }
}

private class SwitchToSms : Exception()

class AppleVerification internal constructor(
    private val ask: suspend (SignInPrompt, Boolean) -> String,
) : suspend () -> String {
    override suspend fun invoke(): String = ask(
        SignInPrompt("code", "Verification code", "Enter the verification code sent to your trusted devices or phone."), true,
    ).trim()

    internal suspend fun smsCode(): String = ask(
        SignInPrompt("sms_code", "Verification code", "Enter the 6-digit code Apple sent by text."), false,
    ).trim()

    internal suspend fun selectPhone(phones: List<TrustedPhoneNumber>): Int {
        if (phones.size == 1) return phones.single().id
        val labels = phones.mapIndexed { index, phone ->
            val suffix = phone.number.filter { it.isDigit() }.takeLast(4)
            "${index + 1}.  •••• $suffix"
        }
        val choice = ask(SignInPrompt(
            id = "sms_phone", label = "Phone number", message = "Choose a trusted phone number.", choices = labels,
        ), false)
        return phones[choice.toInt()].id
    }
}

@Serializable
data class StoredCookie(
    val name: String,
    val value: String,
    val domain: String,
    val path: String = "/",
    val hostOnly: Boolean = true,
    val secure: Boolean = false,
    val expiresAtMs: Long? = null,
    val httpOnly: Boolean = false,
)

/**
 * Everything needed to rebuild an authenticated Store session, ARM/AMP tokens and the
 * FairPlay/Classic DRM clients without asking for the password again. The record lives in the
 * app-private provider vault; the password itself is never stored.
 */
@Serializable
data class StoredAppleAccount(
    val version: Int = 1,
    val accountId: String,
    val email: String,
    val displayName: String = email,
    val storefront: String,
    val region: String,
    /** Store ADI profile (platform "store", 272-byte secondary). */
    val storeProfile: DeviceProfile,
    /** GrandSlam ADI profile used for account authentication. */
    val windowsProfile: DeviceProfile? = null,
    val guid: String = "",
    val userAgent: String = "",
    val machineId: String = "",
    val dsid: String = "",
    val passwordToken: String = "",
    val cookies: List<StoredCookie> = emptyList(),
    val apiToken: String = "",
    val mediaUserToken: String = "",
    val apiTokenExpiresAt: Double = 0.0,
    val mediaUserTokenAcquiredAt: Double = 0.0,
)

@Serializable
private data class StoredDevice(val androidId: String)

@Serializable
private data class StoredActive(val accountId: String)

/** Atomic, app-private persistence for Apple Music sessions and the derived device identifier. */
class AppleAccountVault(directory: AmFile) {
    private val root: AmFile = directory.absoluteFile
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun writeAtomic(target: AmFile, data: ByteArray) {
        if (!root.isDirectory() && !root.mkdirs() && !root.isDirectory()) throw AmIOException("Cannot create account vault")
        val temp = AmFile.createTempFile(".account-", ".tmp", root)
        var backup: AmFile? = null
        try {
            AmFileOutputStream(temp).use { out ->
                out.write(data)
                out.sync()
            }
            if (target.exists()) {
                backup = AmFile(root, ".${target.name}.bak-${amNanoTime()}")
                if (!target.renameTo(backup)) throw AmIOException("Cannot stage credential replacement")
            }
            if (!temp.renameTo(target)) {
                backup?.renameTo(target)
                throw AmIOException("Cannot commit credential file")
            }
            backup?.delete()
        } finally {
            temp.delete()
            backup?.takeIf { it.exists() && target.exists() }?.delete()
        }
    }

    private fun recordAmFile(accountId: String): AmFile =
        AmFile(root, AmEncoding.toHex(accountId.encodeToByteArray()) + ".json")

    fun list(): List<StoredAppleAccount> {
        if (!root.isDirectory()) return emptyList()
        val files = root.listFiles() ?: return emptyList()
        val out = ArrayList<StoredAppleAccount>()
        for (file in files) {
            if (!file.isFile() || !file.name.endsWith(".json") || file.name.startsWith(".")) continue
            val record = try {
                json.decodeFromString(StoredAppleAccount.serializer(), file.readText())
            } catch (_: Exception) {
                continue
            }
            if (record.accountId.isNotBlank() && recordAmFile(record.accountId).name == file.name) out.add(record)
        }
        return out.sortedBy { it.accountId }
    }

    fun save(record: StoredAppleAccount) {
        writeAtomic(recordAmFile(record.accountId), json.encodeToString(record).encodeToByteArray())
    }

    private fun pendingAmFile(email: String): AmFile =
        AmFile(root, ".pending-" + AmEncoding.toHex(email.trim().lowercase().encodeToByteArray()) + ".json")

    /** Persists an authenticated Store session before music_access so retries skip password/2FA. */
    fun savePending(record: StoredAppleAccount) {
        if (record.email.isBlank() || record.passwordToken.isBlank() || record.dsid.isBlank()) return
        writeAtomic(pendingAmFile(record.email), json.encodeToString(record).encodeToByteArray())
    }

    /** Loads a previously authenticated session awaiting music_access completion, if usable. */
    fun loadPending(email: String): StoredAppleAccount? {
        if (email.isBlank()) return null
        val file = pendingAmFile(email)
        if (!file.isFile()) return null
        return try {
            val record = json.decodeFromString(StoredAppleAccount.serializer(), file.readText())
            if (record.email.equals(email.trim(), ignoreCase = true) &&
                record.storeProfile.state != null &&
                record.passwordToken.isNotBlank() &&
                record.dsid.isNotBlank()
            ) {
                record
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun removePending(email: String) {
        if (email.isBlank()) return
        val file = pendingAmFile(email)
        if (file.exists()) file.delete()
    }

    fun remove(accountId: String) {
        val file = recordAmFile(accountId)
        if (file.exists() && !file.delete()) throw AmIOException("Cannot remove account record")
        if (activeAccountId() == accountId) {
            val marker = AmFile(root, "active.json")
            if (marker.exists()) marker.delete()
        }
    }

    fun clear() {
        if (!root.isDirectory()) return
        for (file in root.listFiles().orEmpty()) if (file.isFile()) file.delete()
    }

    fun activeAccountId(): String {
        val file = AmFile(root, "active.json")
        if (!file.isFile()) return ""
        return try {
            json.decodeFromString(StoredActive.serializer(), file.readText()).accountId
        } catch (_: Exception) {
            ""
        }
    }

    fun setActive(accountId: String) {
        if (accountId.isBlank()) {
            val marker = AmFile(root, "active.json")
            if (marker.exists()) marker.delete()
            return
        }
        writeAtomic(AmFile(root, "active.json"), json.encodeToString(StoredActive(accountId)).encodeToByteArray())
    }

    /** Returns a persistent 16-hex-digit Android ID used for Store/FairPlay device identity. */
    fun deviceAndroidId(): String {
        val file = AmFile(root, "device.json")
        val existing = if (file.isFile()) {
            try {
                json.decodeFromString(StoredDevice.serializer(), file.readText()).androidId
            } catch (_: Exception) {
                ""
            }
        } else ""
        if (existing.matches(Regex("[0-9a-f]{16}"))) return existing
        val generated = AmEncoding.toHex(AmCrypto.secureRandomBytes(8))
        writeAtomic(file, json.encodeToString(StoredDevice(generated)).encodeToByteArray())
        return generated
    }
}

// Only fixed stage names and structured failure metadata belong here. Never log
// submitted values, the state object, exception messages or request/response data.
internal val signInLog: AmLogger = amLogger("dev.mochiplay.applemusic.signin")

internal fun signInFailureSummary(error: Throwable): String {
    val causes = generateSequence(error) { it.cause }.take(8).toList()
    val http = causes.filterIsInstance<AmHttpException>().firstOrNull()
    val auth = causes.filterIsInstance<WindowsAuthException>().firstOrNull()
    val status = http?.statusCode ?: causes.filterIsInstance<WindowsAuthException>().firstNotNullOfOrNull { it.httpStatus }
    val type = causes.joinToString("/") { it::class.simpleName ?: "Throwable" }
    val result = when {
        status == 0 -> " transport=failed"
        status != null && status in 100..599 -> " http=$status"
        else -> ""
    }
    val safeCode = Regex("^[A-Za-z0-9_.-]{1,32}$")
    val failureType = auth?.failureType?.trim().orEmpty().takeIf { safeCode.matches(it) }?.let { " failure_type=$it" }.orEmpty()
    val errorCode = auth?.errorCode?.trim().orEmpty().takeIf { safeCode.matches(it) }?.let { " error_code=$it" }.orEmpty()
    return "event=failed type=$type$result$failureType$errorCode"
}

/**
 * Interactive Apple ID sign-in: email -> password -> optional two-factor code. All state is
 * exposed through [state]; answers are handed straight to the login coroutine and never stored.
 */
class AppleSignInSession(
    private val performSignIn: suspend (email: String, password: String, verification: AppleVerification) -> StoredAppleAccount,
) : SignInSession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<SignInState>(SignInState.Working())
    override val state: StateFlow<SignInState> = _state.asStateFlow()
    private val lock = AmLock()
    private var pending: CompletableDeferred<String>? = null
    private var finished = false

    init {
        // Install the first prompt and its receiver before exposing the session to the UI.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { runSignIn() }
    }

    private suspend fun ask(prompt: SignInPrompt, allowSms: Boolean = false): String {
        val gate = CompletableDeferred<String>()
        amSynchronized(lock) {
            if (finished) throw CancellationException("sign-in cancelled")
            pending = gate
            signInLog.fine("event=prompt field=${prompt.id}")
            val step = if (!allowSms) prompt else prompt.copy(requestSms = {
                val current = takePending(gate)
                current?.completeExceptionally(SwitchToSms())
            })
            _state.value = SignInState.Prompt(step)
        }
        try {
            return gate.await()
        } finally {
            amSynchronized(lock) { if (pending === gate) pending = null }
        }
    }

    private fun takePending(expected: CompletableDeferred<String>? = null): CompletableDeferred<String>? =
        amSynchronized(lock) {
            val current = pending ?: return null
            if (expected != null && current !== expected) return null
            pending = null
            _state.value = SignInState.Working()
            current
        }

    override suspend fun submit(value: String) {
        takePending()?.complete(value)
    }

    private suspend fun runSignIn() {
        try {
            val email = ask(
                SignInPrompt(
                    id = "email",
                    label = "Apple ID",
                    message = "Use the Apple ID that is linked to your Apple Music subscription.",
                ),
            ).trim()
            if (email.isBlank()) throw IllegalArgumentException("Enter your Apple ID.")
            val password = ask(
                SignInPrompt(
                    id = "password",
                    label = "Password",
                    message = "Your password is sent only to Apple to establish this device session.",
                    secret = true,
                ),
            )
            if (password.isBlank()) throw IllegalArgumentException("Enter your Apple ID password.")
            signInLog.fine("event=submitted")
            val record = performSignIn(email, password, AppleVerification(::ask))
            finish(SignInState.Completed(record.accountId, record.displayName))
        } catch (e: CancellationException) {
            finish(SignInState.Cancelled)
        } catch (e: Exception) {
            val networkFailure = generateSequence<Throwable>(e) { it.cause }
                .any { it is AmHttpException && it.statusCode == 0 }
            val message = e.message?.takeIf { it.isNotBlank() } ?: "Sign-in failed"
            finish(SignInState.Failed(message, if (networkFailure) Reason.OFFLINE else null), e)
        }
    }

    private fun finish(result: SignInState, error: Exception? = null) {
        amSynchronized(lock) {
            if (finished) return
            finished = true
            when {
                error != null -> signInLog.fine(signInFailureSummary(error))
                result is SignInState.Completed -> signInLog.fine("event=completed")
                else -> signInLog.fine("event=cancelled")
            }
            _state.value = result
        }
    }

    override suspend fun cancel() {
        val gate = amSynchronized(lock) {
            if (finished) return
            finished = true
            val current = pending
            pending = null
            signInLog.fine("event=cancelled")
            _state.value = SignInState.Cancelled
            current
        }
        gate?.cancel()
        scope.cancel()
    }
}
