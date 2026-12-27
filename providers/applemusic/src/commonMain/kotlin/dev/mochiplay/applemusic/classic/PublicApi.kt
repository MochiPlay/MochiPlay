package dev.mochiplay.applemusic.classic

import dev.mochiplay.applemusic.internal.platform.AmFile

import dev.mochiplay.applemusic.internal.platform.AmInputStream
import dev.mochiplay.applemusic.internal.platform.AmOutputStream
import dev.mochiplay.applemusic.internal.platform.AmRandomAccessFile

// PascalCase aliases matching the exported Go API names, alongside the idiomatic camelCase implementations.

fun NewClassicSeedContext(opts: SeedContextOptions = SeedContextOptions()): ClassicSeedContext = newClassicSeedContext(opts)

fun ReadMediaD80File(path: String): ByteArray = readMediaD80File(path)
fun ReadMediaD80File(file: AmFile): ByteArray = readMediaD80File(file)

fun DeriveAssetKeysWithContext(
    sinfs: List<SinfEntry>, isVideo: Boolean, includeSubtitles: Boolean, ctx: ClassicSeedContext?,
): Map<String, TrackKeyMaterial> = deriveAssetKeysWithContext(sinfs, isVideo, includeSubtitles, ctx)

fun ExtractClassicAssets(doc: Map<String, Any?>?): List<ClassicAsset> = extractClassicAssets(doc)

fun OrderClassicAudioAssets(assets: List<ClassicAsset>, maxBitRate: Int): List<ClassicAsset> =
    orderClassicAudioAssets(assets, maxBitRate)

fun OrderClassicAssets(assets: List<ClassicAsset>, videoQuality: String, preferVideo: Boolean): List<ClassicAsset> =
    orderClassicAssets(assets, videoQuality, preferVideo)

fun VerifyClassicChunks(data: ByteArray, chunks: ChunksInfo?, expectedMD5: String, expectedSize: Long): ChunkVerificationReport =
    verifyClassicChunks(data, chunks, expectedMD5, expectedSize)

fun VerifyClassicReader(input: AmInputStream, chunks: ChunksInfo?, expectedMD5: String, expectedSize: Long): ChunkVerificationReport =
    verifyClassicReader(input, chunks, expectedMD5, expectedSize)

fun DescribeClassicAsset(asset: ClassicAsset): AssetDescription = describeClassicAsset(asset)

fun DecryptMP4(data: ByteArray, keysByTrack: Map<String, TrackKey>, patchBoxes: Boolean): Pair<ByteArray, DecryptStats> =
    decryptMP4(data, keysByTrack, patchBoxes)

fun DecryptMP4Stream(
    input: AmInputStream, output: AmOutputStream, keysByTrack: Map<String, TrackKey>,
    opts: DecryptStreamOptions = DecryptStreamOptions(), seekable: AmRandomAccessFile? = null,
): DecryptStats = decryptMp4Stream(input, output, keysByTrack, opts, seekable)

fun InspectTrackCodecs(data: ByteArray): Map<String, List<String>> = inspectTrackCodecs(data)

fun OpenFMP4Segmenter(
    src: RangeSource, fileSize: Long, keysByTrack: Map<String, TrackKey>, opts: FMP4Options = FMP4Options(),
): FMP4Segmenter = openFMP4Segmenter(src, fileSize, keysByTrack, opts)

fun OpenRandomAccess(
    src: RangeSource, fileSize: Long, keysByTrack: Map<String, TrackKey>, opts: RandomAccessOptions = RandomAccessOptions(),
): RandomAccessReader = openRandomAccess(src, fileSize, keysByTrack, opts)

fun ReaderAtSource(r: ReaderAt?): RangeSource? = readerAtSource(r)

fun DeriveVideoKeyIV(sinf2: ByteArray): TrackKey = deriveVideoKeyIV(sinf2)
fun DeriveVideoKeyIVWithContext(sinf2: ByteArray, ctx: ClassicSeedContext?): TrackKey = deriveVideoKeyIVWithContext(sinf2, ctx)
fun DeriveAudioKeyIV(sinf2: ByteArray): TrackKey = deriveAudioKeyIV(sinf2)
fun DeriveAudioKeyIVWithContext(sinf2: ByteArray, ctx: ClassicSeedContext?): TrackKey = deriveAudioKeyIVWithContext(sinf2, ctx)
fun DeriveTextKeyIV(sinf2: ByteArray): TrackKey = deriveTextKeyIV(sinf2)
fun DeriveTextKeyIVWithContext(sinf2: ByteArray, ctx: ClassicSeedContext?): TrackKey = deriveTextKeyIVWithContext(sinf2, ctx)
fun DeriveTrackKeyIV(sinf2: ByteArray, track: String): TrackKey = deriveTrackKeyIV(sinf2, track)
fun DeriveTrackKeyIVWithContext(sinf2: ByteArray, track: String, ctx: ClassicSeedContext?): TrackKey =
    deriveTrackKeyIVWithContext(sinf2, track, ctx)

fun ParseSinf2Metadata(sinf2: ByteArray): Pair<ULong, ULong> = parseSinf2Metadata(sinf2)
fun IVFromSinf2(sinf2: ByteArray): ByteArray = ivFromSinf2(sinf2)
fun Sinf2KeyID(sinf2: ByteArray): ByteArray? = sinf2KeyID(sinf2)
fun Sinf2TrackType(sinf2: ByteArray): Pair<UInt, Boolean> = sinf2TrackType(sinf2)
fun DeriveSeed(x16: ByteArray, context384: ByteArray, key60: ByteArray, meta10Raw: ULong, meta18Raw: ULong): ByteArray =
    deriveSeed(x16, context384, key60, meta10Raw, meta18Raw)
