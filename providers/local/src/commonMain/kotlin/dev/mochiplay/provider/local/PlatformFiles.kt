package dev.mochiplay.provider.local

internal expect fun platformCanonicalPath(path: String): String
internal expect fun platformWriteText(path: String, value: String)
internal expect fun platformAtomicReplace(source: String, target: String)
