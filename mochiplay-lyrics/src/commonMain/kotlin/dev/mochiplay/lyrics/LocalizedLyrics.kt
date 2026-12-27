package dev.mochiplay.lyrics

internal class LocalizedTrack(
    val language: String?,
    val type: String?,
    val lines: MutableMap<String, String> = mutableMapOf(),
)

private fun String?.normalized() = this?.trim()?.replace('_', '-')?.lowercase().orEmpty()

private fun chineseScript(parts: List<String>) = when {
    "hans" in parts -> "hans"
    "hant" in parts -> "hant"
    "hk" in parts || "mo" in parts || "tw" in parts -> "hant"
    "cn" in parts || "sg" in parts || "my" in parts -> "hans"
    else -> null
}

/** Rank a region and its equivalent script before generic and other regional translations. */
internal fun translationRank(language: String?, preferred: String?): Int {
    val tag = language.normalized()
    val target = preferred.normalized()
    if (target.isEmpty()) return 1
    if (tag.isEmpty() || tag == "und") return 0
    if (tag == target) return 6
    val parts = tag.split('-')
    val wanted = target.split('-')
    if (parts.first() != wanted.first()) return 0
    if (parts.first() == "zh") {
        val script = chineseScript(parts)
        val requested = chineseScript(wanted) ?: "hans"
        if (script != null && script != requested) return 0
        if (wanted.drop(1).any { it.length == 2 && it in parts }) return 5
        if (script != null) return if (parts.size == 2 && parts.last() == script) 4 else 3
    }
    return if (parts.size == 1) 3 else 2
}

internal fun List<LocalizedTrack>.selectTrack(preferred: String?, pronunciation: Boolean = false): LocalizedTrack? =
    filter { !it.type.equals("replacement", true) && it.lines.isNotEmpty() }
        .maxByOrNull { translationRank(it.language, preferred) }
        ?.takeIf { pronunciation || translationRank(it.language, preferred) > 0 }

internal fun localizedSheet(
    cues: List<Cue>, duration: Long?, translations: List<LocalizedTrack>,
    transliterations: List<LocalizedTrack>, preferred: String?,
): Sheet {
    val translation = translations.selectTrack(preferred)
    val roman = transliterations.selectTrack(preferred, pronunciation = true)
    if (translation == null && roman == null) return Sheet(cues, duration)
    val resolved = cues.map { cue ->
        val key = cue.itunesKey ?: return@map cue
        val translated = translation?.lines?.get(key)?.takeUnless { it.equals(cue.text, true) }
        val phonetic = roman?.lines?.get(key)?.takeUnless { it.equals(cue.text, true) }
        val useTrack = translated != null && (cue.translation == null ||
            translationRank(translation.language, preferred) > translationRank(cue.translationLanguage, preferred))
        cue.copy(
            translation = if (useTrack) translated else cue.translation,
            translationLanguage = if (useTrack) translation?.language else cue.translationLanguage,
            romanization = cue.romanization ?: phonetic,
            romanizationLanguage = if (cue.romanization == null && phonetic != null) roman?.language else cue.romanizationLanguage,
        )
    }
    return Sheet(resolved, duration)
}
