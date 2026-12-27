package dev.mochiplay.applemusic.internal.plist

/** Kotlin Multiplatform representation of Apple XML and Binary (bplist00) property lists. */
sealed interface PlistValue {
    data class Dict(val entries: Map<String, PlistValue>) : PlistValue {
        operator fun get(key: String): PlistValue? = entries[key]
        fun string(key: String): String? = (entries[key] as? Str)?.value
        fun long(key: String): Long? = (entries[key] as? IntVal)?.value
        fun int(key: String): Int? = long(key)?.toInt()
        fun bool(key: String): Boolean? = (entries[key] as? BoolVal)?.value
        fun bytes(key: String): ByteArray? = (entries[key] as? Data)?.value
        fun dict(key: String): Dict? = entries[key] as? Dict
        fun array(key: String): Arr? = entries[key] as? Arr
        fun toAnyMap(): Map<String, Any?> = entries.mapValues { it.value.toAny() }
    }

    data class Arr(val items: List<PlistValue>) : PlistValue {
        operator fun get(index: Int): PlistValue = items[index]
        val size: Int get() = items.size
    }

    data class Str(val value: String) : PlistValue
    data class IntVal(val value: Long) : PlistValue
    data class Real(val value: Double) : PlistValue
    data class BoolVal(val value: Boolean) : PlistValue
    data class DateVal(val epochMillis: Long) : PlistValue
    data class Data(val value: ByteArray) : PlistValue {
        override fun equals(other: Any?): Boolean = other is Data && value.contentEquals(other.value)
        override fun hashCode(): Int = value.contentHashCode()
    }
    data class Uid(val value: Long) : PlistValue

    fun toAny(): Any? = when (this) {
        is Dict -> entries.mapValues { it.value.toAny() }
        is Arr -> items.map { it.toAny() }
        is Str -> value
        is IntVal -> value
        is Real -> value
        is BoolVal -> value
        is DateVal -> epochMillis
        is Data -> value
        is Uid -> value
    }

    companion object {
        @Suppress("UNCHECKED_CAST")
        fun fromAny(value: Any?): PlistValue = when (value) {
            is PlistValue -> value
            is Map<*, *> -> Dict(value.entries.associate { (k, v) -> k.toString() to fromAny(v) })
            is List<*> -> Arr(value.map { fromAny(it) })
            is String -> Str(value)
            is Boolean -> BoolVal(value)
            is Byte -> IntVal(value.toLong())
            is Short -> IntVal(value.toLong())
            is Int -> IntVal(value.toLong())
            is Long -> IntVal(value)
            is Float -> Real(value.toDouble())
            is Double -> Real(value)
            is ByteArray -> Data(value)
            null -> Str("")
            else -> Str(value.toString())
        }
    }
}

class PlistException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
