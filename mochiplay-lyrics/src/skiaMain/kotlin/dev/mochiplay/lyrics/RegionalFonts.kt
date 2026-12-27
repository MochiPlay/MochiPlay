package dev.mochiplay.lyrics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import dev.mochiplay.lyrics.resources.Res
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private val fontLock = Mutex()
private var japaneseBytes: ByteArray? = null

@Composable
internal fun japaneseFontBytes(): ByteArray? = produceState(japaneseBytes) {
    value = fontLock.withLock {
        japaneseBytes ?: withContext(Dispatchers.Default) {
            Res.readBytes("files/NotoSansJP.ttf")
        }.also { japaneseBytes = it }
    }
}.value

internal fun cjkFamilies(tag: String): List<String> = when {
    tag.startsWith("ko") -> listOf("Noto Sans CJK KR", "Noto Sans KR", "Malgun Gothic", "Apple SD Gothic Neo")
    tag.startsWith("yue") || "-hk" in tag || "-mo" in tag ->
        listOf("Noto Sans CJK HK", "Noto Sans HK", "PingFang HK", "Microsoft JhengHei")
    "-hant" in tag || "-tw" in tag -> listOf("Noto Sans CJK TC", "Noto Sans TC", "PingFang TC", "Microsoft JhengHei")
    else -> listOf("Noto Sans CJK SC", "Noto Sans SC", "PingFang SC", "Microsoft YaHei")
}
