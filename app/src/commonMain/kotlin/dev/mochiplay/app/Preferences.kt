package dev.mochiplay.app

import okio.FileSystem
import okio.Path.Companion.toPath
import okio.buffer
import okio.use

internal class Preferences(dir: String) {
    private val fs = FileSystem.SYSTEM
    private val file = "$dir/preferences.properties".toPath()
    private var loadFailure: Throwable? = null
    private val data = linkedMapOf<String, String>()

    init {
        if (fs.exists(file)) try {
            val physical = fs.source(file).buffer().use { it.readUtf8().lineSequence().toList() }
            var logical = ""
            for (line in physical) {
                logical += if (logical.isEmpty()) line else line.trimStart(' ', '\t', '\u000c')
                if (logical.trailingBackslashes() % 2 == 1) {
                    logical = logical.dropLast(1)
                    continue
                }
                parse(logical)?.let { (key, value) -> data[key] = value }
                logical = ""
            }
            if (logical.isNotEmpty()) parse(logical)?.let { (key, value) -> data[key] = value }
        } catch (failure: Throwable) {
            data.clear()
            loadFailure = failure
        }
    }

    fun get(key: String): String? = data[key]

    fun set(key: String, value: String?) {
        if (value == get(key)) return
        if (value == null) data.remove(key) else data[key] = value
        save()
    }

    fun removeScope(prefix: String) {
        if (data.keys.removeAll { it.startsWith(prefix) }) save()
    }

    private fun save() {
        check(loadFailure == null) { "Cannot overwrite unreadable preferences: ${loadFailure?.message}" }
        val parent = requireNotNull(file.parent)
        val temp = parent / "preferences.tmp"
        val backup = parent / "preferences.bak"
        fs.createDirectories(parent)
        fs.sink(temp).buffer().use { sink ->
            data.forEach { (key, value) -> sink.writeUtf8("${escape(key, true)}=${escape(value, false)}\n") }
        }
        fs.delete(backup, mustExist = false)
        if (fs.exists(file)) fs.atomicMove(file, backup)
        try {
            fs.atomicMove(temp, file)
            fs.delete(backup, mustExist = false)
        } catch (failure: Throwable) {
            if (fs.exists(backup) && !fs.exists(file)) fs.atomicMove(backup, file)
            throw failure
        } finally {
            fs.delete(temp, mustExist = false)
        }
    }

    private fun parse(line: String): Pair<String, String>? {
        var start = 0
        while (start < line.length && line[start] in " \t\u000c") start++
        if (start == line.length || line[start] == '#' || line[start] == '!') return null
        var separator = line.length
        var valueStart = line.length
        var escaped = false
        for (index in start until line.length) {
            val char = line[index]
            if (!escaped && (char == '=' || char == ':' || char in " \t\u000c")) {
                separator = index
                valueStart = index
                while (valueStart < line.length && line[valueStart] in " \t\u000c") valueStart++
                if (valueStart < line.length && line[valueStart] in "=:") valueStart++
                while (valueStart < line.length && line[valueStart] in " \t\u000c") valueStart++
                break
            }
            escaped = !escaped && char == '\\'
            if (char != '\\') escaped = false
        }
        return unescape(line.substring(start, separator)) to unescape(line.substring(valueStart))
    }

    private companion object {
        fun String.trailingBackslashes(): Int = reversed().takeWhile { it == '\\' }.length

        fun escape(value: String, key: Boolean): String = buildString(value.length) {
            value.forEachIndexed { index, char ->
                when (char) {
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    '\u000c' -> append("\\f")
                    '=', ':', '#', '!' -> append('\\').append(char)
                    ' ' -> if (key || index == 0) append("\\ ") else append(char)
                    else -> if (char.code !in 0x20..0x7e) append("\\u").append(char.code.toString(16).padStart(4, '0')) else append(char)
                }
            }
        }

        fun unescape(value: String): String = buildString(value.length) {
            var index = 0
            while (index < value.length) {
                val char = value[index++]
                if (char != '\\' || index >= value.length) append(char) else when (val escaped = value[index++]) {
                    'n' -> append('\n')
                    'r' -> append('\r')
                    't' -> append('\t')
                    'f' -> append('\u000c')
                    'u' -> {
                        require(index + 4 <= value.length) { "Malformed Unicode escape" }
                        append(value.substring(index, index + 4).toInt(16).toChar())
                        index += 4
                    }
                    else -> append(escaped)
                }
            }
        }
    }
}
