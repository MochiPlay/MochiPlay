package dev.mochiplay.applemusic.account

private data class Territory(val region: String, val locale: String, val timeZone: String)

private val territories = mapOf(
    "143441" to Territory("us", "en_US", "America/New_York"),
    "143442" to Territory("fr", "fr_FR", "Europe/Paris"),
    "143443" to Territory("de", "de_DE", "Europe/Berlin"),
    "143444" to Territory("gb", "en_GB", "Europe/London"),
    "143445" to Territory("at", "de_AT", "Europe/Vienna"),
    "143446" to Territory("be", "nl_BE", "Europe/Brussels"),
    "143447" to Territory("fi", "fi_FI", "Europe/Helsinki"),
    "143448" to Territory("gr", "el_GR", "Europe/Athens"),
    "143449" to Territory("ie", "en_IE", "Europe/Dublin"),
    "143450" to Territory("it", "it_IT", "Europe/Rome"),
    "143451" to Territory("lu", "fr_LU", "Europe/Luxembourg"),
    "143452" to Territory("nl", "nl_NL", "Europe/Amsterdam"),
    "143453" to Territory("pt", "pt_PT", "Europe/Lisbon"),
    "143454" to Territory("es", "es_ES", "Europe/Madrid"),
    "143455" to Territory("ca", "en_CA", "America/Toronto"),
    "143456" to Territory("se", "sv_SE", "Europe/Stockholm"),
    "143457" to Territory("no", "nb_NO", "Europe/Oslo"),
    "143458" to Territory("dk", "da_DK", "Europe/Copenhagen"),
    "143459" to Territory("ch", "de_CH", "Europe/Zurich"),
    "143460" to Territory("au", "en_AU", "Australia/Sydney"),
    "143461" to Territory("nz", "en_NZ", "Pacific/Auckland"),
    "143462" to Territory("jp", "ja_JP", "Asia/Tokyo"),
    "143463" to Territory("hk", "zh_HK", "Asia/Hong_Kong"),
    "143464" to Territory("sg", "en_SG", "Asia/Singapore"),
    "143465" to Territory("cn", "zh_CN", "Asia/Shanghai"),
    "143466" to Territory("kr", "ko_KR", "Asia/Seoul"),
    "143467" to Territory("in", "en_IN", "Asia/Kolkata"),
    "143468" to Territory("mx", "es_MX", "America/Mexico_City"),
    "143469" to Territory("ru", "ru_RU", "Europe/Moscow"),
    "143470" to Territory("tw", "zh_TW", "Asia/Taipei"),
    "143471" to Territory("vn", "vi_VN", "Asia/Ho_Chi_Minh"),
    "143472" to Territory("za", "en_ZA", "Africa/Johannesburg"),
    "143473" to Territory("my", "ms_MY", "Asia/Kuala_Lumpur"),
    "143474" to Territory("ph", "en_PH", "Asia/Manila"),
    "143475" to Territory("th", "th_TH", "Asia/Bangkok"),
    "143476" to Territory("id", "id_ID", "Asia/Jakarta"),
    "143478" to Territory("pl", "pl_PL", "Europe/Warsaw"),
    "143479" to Territory("sa", "ar_SA", "Asia/Riyadh"),
    "143480" to Territory("tr", "tr_TR", "Europe/Istanbul"),
    "143481" to Territory("ae", "ar_AE", "Asia/Dubai"),
    "143482" to Territory("hu", "hu_HU", "Europe/Budapest"),
    "143483" to Territory("cl", "es_CL", "America/Santiago"),
    "143489" to Territory("cz", "cs_CZ", "Europe/Prague"),
    "143491" to Territory("il", "he_IL", "Asia/Jerusalem"),
    "143492" to Territory("ua", "uk_UA", "Europe/Kyiv"),
    "143501" to Territory("co", "es_CO", "America/Bogota"),
    "143503" to Territory("br", "pt_BR", "America/Sao_Paulo"),
    "143505" to Territory("ar", "es_AR", "America/Argentina/Buenos_Aires"),
    "143507" to Territory("pe", "es_PE", "America/Lima"),
    "143515" to Territory("mo", "zh_MO", "Asia/Macau"),
    "143516" to Territory("eg", "ar_EG", "Africa/Cairo"),
    "143561" to Territory("ng", "en_NG", "Africa/Lagos"),
)

private val byRegion = territories.values.associateBy { it.region }

/** Accepts numeric store headers (143462-1,29) or an ISO alpha-2 region. */
fun regionFromStorefront(storefront: String): String {
    val id = storefront.substringBefore('-').substringBefore(',').trim()
    return territories[id]?.region ?: if (id.length == 2 && id.all { it in 'a'..'z' || it in 'A'..'Z' }) {
        id.lowercase()
    } else ""
}

/** Locale and IANA time zone for display; the default is not a region entitlement. */
fun storefrontRegion(storefront: String): Pair<String, String> {
    val territory = byRegion[regionFromStorefront(storefront)] ?: byRegion.getValue("us")
    return territory.locale to territory.timeZone
}
