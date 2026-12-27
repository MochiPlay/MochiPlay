package dev.mochiplay.applemusic.cloudlibrary

data class CloudIdentity(val cuid: String, val troveId: String)
data class DaapSessionInfo(val sessionId: Long, val revision: Long)
enum class DeleteMode(val wireValue: Long) { EVERYWHERE(0), HONOR_USER_SETTING(1) }

/** A false isDelta requires replacing the snapshot, even if a delta was requested. */
data class TrackDelta(
    val tracks: List<TrackItem>,
    val deletedIds: List<Long>,
    val revision: Long,
    val isDelta: Boolean,
)

data class TrackItem(
    val cloudId: Long,
    val universalId: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String,
    val genre: String,
    val composer: String,
    val comment: String,
    val year: Int,
    val trackNumber: Int,
    val trackCount: Int,
    val discNumber: Int,
    val discCount: Int,
    val compilation: Boolean,
    val rating: Int,
    val durationMs: Long,
    val fileSize: Long,
    val format: String,
    val audioCodec: Long,
    val audioCodecSub: Long,
    val sampleRate: Long,
    val bitRateKbps: Int,
    val matchStatus: Int,
    val available: Int,
    val artworkToken: String,
    val albumCloudId: String,
)

/** Null leaves a field untouched. Empty strings, zero and false explicitly clear values. */
data class TrackEdit(
    val cloudId: Long,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val genre: String? = null,
    val composer: String? = null,
    val comment: String? = null,
    val year: Int? = null,
    val trackNumber: Int? = null,
    val trackCount: Int? = null,
    val discNumber: Int? = null,
    val discCount: Int? = null,
    val compilation: Boolean? = null,
    val rating: Int? = null,
)

internal fun DmapFields.track(): TrackItem {
    val id = u32("miid")
    if (id == 0L) throw CloudProtocolException("items", "Missing track ID")
    return TrackItem(
        id, text("ulid"), text("minm"), text("asar"), text("asal"), text("asaa"),
        text("asgn"), text("ascp"), text("ascm"), u16("asyr"), u16("astn"), u16("astc"),
        u16("asdn"), u16("asdc"), u8("asco") != 0, u8("asur"), u32("astm"), u32("assz"),
        text("asfm"), u32("ascd"), u32("ascs"), u32("assr"), u16("asbr"), u8("aeCM"),
        u8("mavl"), text("aeCT"), text("ajAi"),
    )
}

internal fun DmapWriter.metadata(edit: TrackEdit) = with(edit) {
    require(cloudId in 1..UINT32_MAX)
    u32("miid", cloudId)
    text("minm", title)
    text("asar", artist)
    text("asal", album)
    text("asaa", albumArtist)
    text("asgn", genre)
    text("ascp", composer)
    text("ascm", comment)
    u16("asyr", year)
    u16("astn", trackNumber)
    u16("astc", trackCount)
    u16("asdn", discNumber)
    u16("asdc", discCount)
    u8("asco", compilation?.let { if (it) 1 else 0 })
    u8("asur", rating)
}
