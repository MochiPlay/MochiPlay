package dev.mochiplay.applemusic.amcore

import dev.mochiplay.applemusic.classic.AccountMaterial
import dev.mochiplay.applemusic.classic.ClassicAsset
import dev.mochiplay.applemusic.classic.ClassicException
import dev.mochiplay.applemusic.classic.ClassicSeedContext
import dev.mochiplay.applemusic.classic.NewClassicSeedContext
import dev.mochiplay.applemusic.classic.ReadMediaD80File
import dev.mochiplay.applemusic.classic.SeedContextOptions
import dev.mochiplay.applemusic.classic.TrackKey
import dev.mochiplay.applemusic.classic.TrackKeyMaterial
import dev.mochiplay.applemusic.classic.deriveAssetKeysWithContext
import dev.mochiplay.applemusic.fairplay.DecryptSBSync
import dev.mochiplay.applemusic.fairplay.FairPlayError
import dev.mochiplay.applemusic.fairplay.FairPlayErrorKind
import dev.mochiplay.applemusic.fairplay.Key
import dev.mochiplay.applemusic.fairplay.MachineID18FromGUID
import dev.mochiplay.applemusic.fairplay.NewKey
import dev.mochiplay.applemusic.fairplay.ParseCKC
import dev.mochiplay.applemusic.fairplay.UnwrapCKC
import dev.mochiplay.applemusic.fairplay.UnwrapCKCVideo
import dev.mochiplay.applemusic.internal.platform.AmFile

/**
 * Unwrapped FairPlay AES-128-CBC content key and IV (`amcore.KeyMaterial`).
 * The key stays inside the module; callers receive defensive copies.
 */
class KeyMaterial(
    val key: Key,
    val keyUri: String,
    ckc: ByteArray,
    contentIv: ByteArray,
    val extended: Boolean = false,
    extendedPayload: ByteArray = ByteArray(0),
) {
    private val ckcBytes: ByteArray = ckc.copyOf()
    private val contentIvBytes: ByteArray = contentIv.copyOf()
    private val extendedPayloadBytes: ByteArray = extendedPayload.copyOf()

    val ckc: ByteArray get() = ckcBytes.copyOf()
    val contentIv: ByteArray get() = contentIvBytes.copyOf()
    val extendedPayload: ByteArray get() = extendedPayloadBytes.copyOf()

    // Go-style method spellings for callers that mirror the upstream API.
    fun CKC(): ByteArray = ckc
    fun KeyURI(): String = keyUri
    fun ContentIV(): ByteArray = contentIv
    fun Key(): Key = key
    fun Extended(): Boolean = extended
    fun ExtendedPayload(): ByteArray = extendedPayload

    fun clone(): KeyMaterial = KeyMaterial(
        key = key,
        keyUri = keyUri,
        ckc = ckcBytes,
        contentIv = contentIvBytes,
        extended = extended,
        extendedPayload = extendedPayloadBytes,
    )
}

/**
 * Port of `amcore/ckc_unwrap.go` `unwrapCKCKeyMaterial`.
 *
 * Standard v1 EncryptedCK responses yield the FairPlay content key directly. ExtendedCK video
 * responses decrypt the payload, derive the video AES key, and expose the decrypted payload.
 * If the CKC is neither a valid v1 response nor an ExtendedCK response, the original v1 error is
 * propagated; when an ExtendedCK block is present but malformed, its payload error is propagated.
 */
fun unwrapCKCKeyMaterial(
    ckcBytes: ByteArray,
    r1: ByteArray,
    antiReplaySeed: ByteArray,
    sk: ByteArray,
    keyUri: String,
): KeyMaterial {
    val message = ParseCKC(ckcBytes)
    val standardError: Throwable
    try {
        val contentKey = UnwrapCKC(message, r1, antiReplaySeed, sk)
        val key = NewKey(contentKey.Key, contentKey.IV)
        return KeyMaterial(
            key = key,
            keyUri = keyUri,
            ckc = ckcBytes,
            contentIv = contentKey.IV,
        )
    } catch (e: Exception) {
        standardError = e
    }

    val video = try {
        UnwrapCKCVideo(message, r1, antiReplaySeed, sk)
    } catch (videoError: FairPlayError) {
        if (videoError.kind == FairPlayErrorKind.NO_EXTENDED_CK) throw standardError
        throw videoError
    } catch (other: Exception) {
        throw other
    }
    val key = NewKey(video.Key.Key, video.Key.IV)
    return KeyMaterial(
        key = key,
        keyUri = keyUri,
        ckc = ckcBytes,
        contentIv = video.Key.IV,
        extended = true,
        extendedPayload = video.Payload,
    )
}

/** Kotlin-friendly wrapper matching the Go camelCase helper name. */
fun unwrapCkcKeyMaterial(
    ckcBytes: ByteArray,
    r1: ByteArray,
    antiReplaySeed: ByteArray,
    sk: ByteArray,
    keyUri: String,
): KeyMaterial = unwrapCKCKeyMaterial(ckcBytes, r1, antiReplaySeed, sk, keyUri)

/**
 * Port of `amcore/classic_dispatch.go` `ClassicDispatch`.
 *
 * Pairs the non-fragmented Classic assets returned for one dispatch with the exact account's
 * [ClassicSeedContext]. The context is shared because it is thread-safe; assets, keys, and
 * headers are defensively copied so callers can mutate their views independently.
 */
class ClassicDispatch(
    val masterUrl: String = "",
    val title: String = "",
    val accountId: String = "",
    cdnHeaders: Map<String, String> = emptyMap(),
    assets: List<ClassicAsset> = emptyList(),
    val seedCtx: ClassicSeedContext? = null,
    deriveKeys: ((ClassicAsset, Boolean) -> Map<String, TrackKey>)? = null,
) {
    private val deriveHook: ((ClassicAsset, Boolean) -> Map<String, TrackKey>)? = deriveKeys
    private val cdnHeaders: Map<String, String> = cdnHeaders.toMap()
    private val assetList: List<ClassicAsset> = assets.map(::cloneAsset)

    fun MasterURL(): String = masterUrl
    fun Title(): String = title
    fun AccountID(): String = accountId
    fun CDNHeaders(): Map<String, String> = cdnHeaders.toMap()
    fun Assets(): List<ClassicAsset> = assetList.map(::cloneAsset)

    fun clone(): ClassicDispatch = ClassicDispatch(
        masterUrl = masterUrl,
        title = title,
        accountId = accountId,
        cdnHeaders = cdnHeaders.toMap(),
        assets = assetList.map(::cloneAsset),
        seedCtx = seedCtx,
        deriveKeys = deriveHook,
    )

    fun Clone(): ClassicDispatch = clone()

    /**
     * Whether any usable seed material exists: a custom derivation hook, bound account fields or
     * fallback seed in the context, or at least one asset carrying pre-derived track keys.
     */
    fun hasSeedMaterial(): Boolean {
        if (deriveHook != null) return true
        if (seedCtx != null && (seedCtx.hasAccountMaterial() || seedCtx.fallbackSeed() != null)) return true
        return assetList.any { it.trackKeys.isNotEmpty() }
    }

    fun HasSeedMaterial(): Boolean = hasSeedMaterial()

    /**
     * Derives per-track AES-128 keys/IVs for [asset]. Order matches the Go reference:
     * custom hook -> valid pre-derived TrackKeys -> ClassicSeedContext derivation.
     */
    fun deriveKeys(asset: ClassicAsset, includeSubtitles: Boolean = false): Map<String, TrackKey> {
        deriveHook?.let { return it(cloneAsset(asset), includeSubtitles) }

        if (asset.trackKeys.isNotEmpty()) {
            val out = LinkedHashMap<String, TrackKey>()
            for ((name, trackKey) in asset.trackKeys) {
                if (name == "subtitle" && !includeSubtitles) continue
                if (trackKey.key.size != 16 || trackKey.iv.size != 16) continue
                out[name] = TrackKey(trackKey.key.copyOf(), trackKey.iv.copyOf())
            }
            if (out.isEmpty()) throw ClassicException("amcore: classic asset has no valid pre-derived track keys")
            return out
        }

        val derived: Map<String, TrackKeyMaterial> = deriveAssetKeysWithContext(
            asset.sinfs,
            asset.isVideo(),
            includeSubtitles,
            seedCtx,
        )
        val out = LinkedHashMap<String, TrackKey>(derived.size)
        for ((name, material) in derived) {
            out[name] = TrackKey(material.key.copyOf(), material.iv.copyOf())
        }
        return out
    }

    fun DeriveKeys(asset: ClassicAsset, includeSubtitles: Boolean = false): Map<String, TrackKey> =
        deriveKeys(asset, includeSubtitles)

    private companion object {
        fun cloneAsset(a: ClassicAsset): ClassicAsset = ClassicAsset(
            flavor = a.flavor,
            url = a.url,
            fileSize = a.fileSize,
            fileExtension = a.fileExtension,
            kind = a.kind,
            md5 = a.md5,
            sinfs = a.sinfs.map { dev.mochiplay.applemusic.classic.SinfEntry(it.id, it.sinf2.copyOf()) },
            trackKeys = a.trackKeys.mapValues { TrackKey(it.value.key.copyOf(), it.value.iv.copyOf()) },
            chunks = a.chunks?.let {
                dev.mochiplay.applemusic.classic.ChunksInfo(it.chunkSize, it.hashes.toList())
            },
            metadata = LinkedHashMap(a.metadata),
            artworkUrl = a.artworkUrl,
        )
    }
}

/** Convenience factory; accepts pre-cloned inputs so callers cannot mutate internals. */
fun newClassicDispatch(
    masterUrl: String = "",
    title: String = "",
    accountId: String = "",
    cdnHeaders: Map<String, String> = emptyMap(),
    assets: List<ClassicAsset> = emptyList(),
    seedCtx: ClassicSeedContext? = null,
    deriveKeys: ((ClassicAsset, Boolean) -> Map<String, TrackKey>)? = null,
): ClassicDispatch = ClassicDispatch(masterUrl, title, accountId, cdnHeaders, assets, seedCtx, deriveKeys)

/**
 * Port of `amcore/classic_seed.go` `loadClassicSeedContext`.
 *
 * Reads optional `media_d80.bin` and `IC-Info.sids` from [stateDir]. Account material is used only
 * when a non-empty [androidId] and exactly 60 bytes of [profileData] are supplied. If account
 * inputs are invalid, falls back to the media seed; if that is also unavailable, returns an empty
 * context so callers can surface a precise derivation error later.
 */
fun loadClassicSeedContext(
    stateDir: AmFile? = null,
    androidId: String? = null,
    profileData: ByteArray? = null,
    override: ClassicSeedContext? = null,
): ClassicSeedContext {
    if (override != null) return override

    var fallback: ByteArray? = null
    if (stateDir != null) {
        try {
            val seedFile = AmFile(stateDir, "media_d80.bin")
            if (seedFile.exists()) fallback = ReadMediaD80File(seedFile)
        } catch (_: Exception) {
            // Ignore an invalid or unreadable media seed; account material may still be valid.
        }
    }

    var accountMaterial: AccountMaterial? = null
    if (stateDir != null && !androidId.isNullOrEmpty()) {
        try {
            val sidsFile = AmFile(stateDir, "IC-Info.sids")
            if (sidsFile.exists() && profileData != null && profileData.size == 60) {
                accountMaterial = AccountMaterial(sidsFile.readBytes(), androidId, profileData.copyOf())
            }
        } catch (_: Exception) {
            // Invalid account inputs fall through to the media-seed-only context below.
        }
    }

    val opts = SeedContextOptions(accountMaterial = accountMaterial, fallbackSeed = fallback)
    try {
        return NewClassicSeedContext(opts)
    } catch (_: Exception) {
        // Mirror the Go warning-and-fallback path without writing account details to logs.
        try {
            return NewClassicSeedContext(SeedContextOptions(fallbackSeed = fallback))
        } catch (_: Exception) {
            return ClassicSeedContext()
        }
    }
}

/** Java File/String convenience overload. */
fun loadClassicSeedContext(
    stateDir: String?,
    androidId: String? = null,
    profileData: ByteArray? = null,
    override: ClassicSeedContext? = null,
): ClassicSeedContext =
    loadClassicSeedContext(stateDir?.let(::AmFile), androidId, profileData, override)

/**
 * Port of `Client.bindClassicSeedFromSubKeyBag`: decrypts a 708-byte subKeyBag sbsync with the
 * account DSID/GUID-derived machine id and binds its h3 record2 fields into [ctx]. Returns false
 * on any malformed input, invalid MAC, or already-bound account fields.
 */
fun bindClassicSeedFromSubKeyBag(
    ctx: ClassicSeedContext?,
    bag: ByteArray?,
    packet: ByteArray?,
    dsid: Long,
    guid: String,
    androidId: String,
    profileData: ByteArray?,
): Boolean {
    if (ctx == null || bag == null || packet == null) return false
    if (ctx.hasAccountMaterial()) return false
    if (guid.isBlank() || androidId.isBlank() || profileData == null || profileData.size != 60) return false
    return try {
        val machineId18 = MachineID18FromGUID(guid)
        val decoded = DecryptSBSync(packet, dsid, machineId18)
        if (!decoded.MACOK) return false
        ctx.bindSubKeyBag(bag, decoded.Plaintext, dsid.toULong(), machineId18, androidId, profileData)
    } catch (_: Exception) {
        false
    }
}
