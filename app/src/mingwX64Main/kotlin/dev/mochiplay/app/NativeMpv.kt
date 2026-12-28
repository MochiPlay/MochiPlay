@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package dev.mochiplay.app

import dev.mochiplay.provider.AudioFormat
import dev.mochiplay.provider.Quality
import dev.mochiplay.provider.Spatial
import kotlinx.cinterop.*
import platform.windows.*

// libmpv client ABI 2. Load from the application's own directory, never from the working directory.
internal class MissingMpv : Exception()

private fun loadMpv(): HMODULE = memScoped {
    val path = allocArray<UShortVar>(32768)
    if (GetModuleFileNameW(null, path, 32768u).toInt() !in 1 until 32768) throw MissingMpv()
    val file = path.toKString().substringBeforeLast('\\') + "\\libmpv-2.dll"
    val flags = LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR or LOAD_LIBRARY_SEARCH_DEFAULT_DIRS
    LoadLibraryExW(file, null, flags.toUInt()) ?: throw MissingMpv()
}

private typealias MpvSet = CFunction<(COpaquePointer?, CPointer<ByteVar>?, CPointer<ByteVar>?) -> Int>
private typealias MpvFree = CFunction<(COpaquePointer?) -> Unit>

private class MpvApi {
    private val library = loadMpv()
    private fun <T : CPointed> symbol(name: String): CPointer<T> =
        GetProcAddress(library, "mpv_$name")?.reinterpret<T>() ?: throw MissingMpv()

    val create = symbol<CFunction<() -> COpaquePointer?>>("create")
    val option = symbol<MpvSet>("set_option_string")
    val initialize = symbol<CFunction<(COpaquePointer?) -> Int>>("initialize")
    val set = symbol<MpvSet>("set_property_string")
    val get = symbol<CFunction<(COpaquePointer?, CPointer<ByteVar>?) -> CPointer<ByteVar>?>>("get_property_string")
    val command = symbol<CFunction<(COpaquePointer?, CPointer<CPointerVar<ByteVar>>?) -> Int>>("command")
    val wait = symbol<CFunction<(COpaquePointer?, Double) -> CPointer<IntVar>?>>("wait_event")
    val free = symbol<MpvFree>("free")
    val destroy = symbol<MpvFree>("terminate_destroy")
    val createRender = symbol<CFunction<(CPointer<COpaquePointerVar>?, COpaquePointer?, COpaquePointer?) -> Int>>("render_context_create")
    val updateRender = symbol<CFunction<(COpaquePointer?) -> ULong>>("render_context_update")
    val render = symbol<CFunction<(COpaquePointer?, COpaquePointer?) -> Int>>("render_context_render")
    val freeRender = symbol<MpvFree>("render_context_free")
}

private val mpv by lazy { MpvApi() }

internal data class MpvEvent(val type: Int, val reason: Int = 0, val error: Int = 0) {
    companion object {
        const val NONE = 0
        const val START = 6
        const val END = 7
        const val LOADED = 8
        const val AUDIO_RECONFIG = 18
        const val RESTART = 21
        const val EOF = 0
    }
}

/** One client per active request; scans use a separate muted client with no output devices. */
internal class NativeMpv(
    video: Boolean = false,
    probe: Boolean = false,
    pcm: PcmWave? = null,
    allowReferences: Boolean = false,
) : AutoCloseable {
    private val handle = mpv.create() ?: throw MissingMpv()
    private var renderer: COpaquePointer? = null

    init {
        try {
            option("config", "no")
            option("terminal", "no")
            option("input-default-bindings", "no")
            option("access-references", if (allowReferences) "yes" else "no")
            option("autoload-files", "no")
            option("audio-display", "no")
            option("sub-auto", "no")
            option("audio-file-auto", "no")
            option("audio-client-name", "MochiPlay")
            option("pause", "yes")
            option("idle", "yes")
            if (probe) option("ao", "null")
            option("vo", if (video) "libmpv" else "null")
            if (!video && !probe) option("vid", "no")
            if (pcm != null) {
                option("demuxer", "rawaudio")
                option("demuxer-rawaudio-rate", pcm.sampleRate.toString())
                option("demuxer-rawaudio-channels", pcm.channels.toString())
                option("demuxer-rawaudio-format", pcm.encoding)
            }
            check(mpv.initialize(handle) >= 0)
            if (video) memScoped {
                val context = alloc<COpaquePointerVar>()
                val parameters = renderParams(1 to "sw".cstr.ptr)
                check(mpv.createRender(context.ptr, handle, parameters) >= 0)
                renderer = checkNotNull(context.value)
            }
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    private fun option(key: String, value: String) = memScoped {
        check(mpv.option(handle, key.cstr.ptr, value.cstr.ptr) >= 0) { "mpv option: $key" }
    }

    fun set(key: String, value: String) = memScoped {
        check(mpv.set(handle, key.cstr.ptr, value.cstr.ptr) >= 0) { "mpv property: $key" }
    }

    fun get(key: String): String? = memScoped {
        val value = mpv.get(handle, key.cstr.ptr) ?: return null
        try { value.toKString() } finally { mpv.free(value) }
    }

    fun command(vararg arguments: String): Boolean = memScoped {
        val argv = allocArray<CPointerVar<ByteVar>>(arguments.size + 1)
        arguments.forEachIndexed { index, argument -> argv[index] = argument.cstr.ptr }
        argv[arguments.size] = null
        mpv.command(handle, argv) >= 0
    }

    fun event(timeout: Double = 0.0): MpvEvent {
        val raw = checkNotNull(mpv.wait(handle, timeout))
        val type = raw[0]
        if (type != MpvEvent.END) return MpvEvent(type)
        // Win64 mpv_event = int event_id, int error, uint64 reply_userdata, void *data.
        // Copy immediately: the next mpv_wait_event invalidates both this pointer and its payload.
        val end = checkNotNull(raw.reinterpret<CPointerVar<IntVar>>()[2])
        return MpvEvent(type, end[0], end[1])
    }

    fun renderFrame(width: Int, height: Int, buffer: ByteArray, redraw: Boolean): Boolean {
        val context = renderer ?: return false
        if (mpv.updateRender(context) and 1uL == 0uL && !redraw) return false
        return memScoped {
            if (width == 0 || height == 0) {
                val skip = alloc<IntVar> { value = 1 }
                mpv.render(context, renderParams(13 to skip.ptr))
                return@memScoped false
            }
            val size = allocArray<IntVar>(2)
            size[0] = width
            size[1] = height
            val stride = alloc<ULongVar> { value = width.toULong() * 4u }
            val block = alloc<IntVar> { value = 0 }
            buffer.usePinned {
                val params = renderParams(
                    17 to size, 18 to "bgr0".cstr.ptr, 19 to stride.ptr, 20 to it.addressOf(0), 12 to block.ptr,
                )
                mpv.render(context, params) >= 0
            }
        }
    }

    // mpv_render_param on x64: 32-bit enum + alignment padding followed by a pointer.
    private fun MemScope.renderParams(vararg args: Pair<Int, COpaquePointer>): COpaquePointer {
        val params = allocArray<COpaquePointerVar>((args.size + 1) * 2)
        args.forEachIndexed { index, (key, data) ->
            params.reinterpret<LongVar>()[2 * index] = key.toLong()
            params[2 * index + 1] = data
        }
        params[2 * args.size] = null
        params[2 * args.size + 1] = null
        return params
    }

    override fun close() {
        renderer?.let { mpv.freeRender(it) }
        mpv.destroy(handle)
    }

    fun millis(key: String): Long? = get(key)?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }?.let { (it * 1000).toLong() }
    private fun positive(key: String) = get(key)?.toIntOrNull()?.takeIf { it > 0 }

    fun streamFormat(source: AudioFormat? = null): AudioFormat? {
        val codec = get("audio-codec-name") ?: get("current-tracks/audio/codec") ?: return source
        val hz = positive("audio-params/samplerate") ?: positive("current-tracks/audio/demux-samplerate")
        val channels = positive("audio-params/channel-count") ?: positive("current-tracks/audio/demux-channel-count")
        val lossless = codec == "flac" || codec == "alac" || codec == "ape" || codec == "truehd" || codec.startsWith("pcm_")
        return AudioFormat(
            quality = if (lossless) losslessQuality(hz) else source?.quality,
            codec = if (codec.startsWith("pcm_")) "PCM" else codec.uppercase(),
            sampleRate = hz, channels = channels, spatial = spatialLayout(channels),
            bitDepth = source?.bitDepth?.takeIf { lossless },
            bitrate = positive("current-tracks/audio/demux-bitrate") ?: source?.bitrate ?: positive("audio-bitrate"),
            digitalMaster = source?.digitalMaster,
        )
    }

    fun outputFormat(): AudioFormat? {
        val hz = positive("audio-out-params/samplerate") ?: return null
        val channels = positive("audio-out-params/channel-count")
        val bits = when (get("audio-out-params/format")?.removeSuffix("p")) {
            "s16" -> 16
            "s24" -> 24
            "s32", "float" -> 32
            "double" -> 64
            else -> null
        }
        return AudioFormat(codec = "PCM", sampleRate = hz, bitDepth = bits, channels = channels, spatial = spatialLayout(channels))
    }
}

internal fun losslessQuality(hz: Int?) = if (hz != null && hz > 48_000) Quality.HI_RES else Quality.LOSSLESS
internal fun spatialLayout(channels: Int?) = when (channels) {
    2 -> Spatial.STEREO
    6, 8 -> Spatial.SURROUND
    else -> null
}
