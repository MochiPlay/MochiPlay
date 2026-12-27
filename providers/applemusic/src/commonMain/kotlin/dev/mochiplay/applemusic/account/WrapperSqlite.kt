package dev.mochiplay.applemusic.account

import dev.mochiplay.applemusic.internal.platform.AmFile
import dev.mochiplay.applemusic.internal.platform.AmIOException
import dev.mochiplay.applemusic.internal.platform.AmFileNotFoundException


// Pure-Kotlin, read-only port of account/wrapper_sqlite.go. The reference is
// deliberately a small SQLite reader, not a general SQL engine: it walks table
// B-trees, decodes records/overflow pages, validates/replays a WAL, and parses
// CREATE TABLE text only to obtain column names and an INTEGER PRIMARY KEY
// rowid alias. Index B-trees, WITHOUT ROWID tables, and WAL-index sidecars are
// outside the reference and therefore outside this port.

class WrapperSqliteException(message: String, cause: Throwable? = null) : Exception(message, cause)

private const val SQLITE_HEADER_MAGIC = "SQLite format 3\u0000"
private const val MASK32 = 0xFFFFFFFFL

data class WrapperSqliteSchema(val columns: List<String>, val rowidAlias: Int)
data class WrapperSqliteRows(val rows: List<Map<String, Any?>>, val columns: List<String>)

/** Public facade for the read-only wrapper SQLite parser. */
object WrapperSqlite {
    fun openReadOnly(file: AmFile): WrapperSqliteDatabase = openSQLiteReadOnly(file)
}

private fun be16(b: ByteArray, off: Int): Int =
    ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

private fun be32(b: ByteArray, off: Int): Long =
    ((b[off].toLong() and 0xFFL) shl 24) or
        ((b[off + 1].toLong() and 0xFFL) shl 16) or
        ((b[off + 2].toLong() and 0xFFL) shl 8) or
        (b[off + 3].toLong() and 0xFFL)

private fun le32(b: ByteArray, off: Int): Long =
    (b[off].toLong() and 0xFFL) or
        ((b[off + 1].toLong() and 0xFFL) shl 8) or
        ((b[off + 2].toLong() and 0xFFL) shl 16) or
        ((b[off + 3].toLong() and 0xFFL) shl 24)

private fun be64(b: ByteArray, off: Int): Long =
    ((b[off].toLong() and 0xFFL) shl 56) or
        ((b[off + 1].toLong() and 0xFFL) shl 48) or
        ((b[off + 2].toLong() and 0xFFL) shl 40) or
        ((b[off + 3].toLong() and 0xFFL) shl 32) or
        ((b[off + 4].toLong() and 0xFFL) shl 24) or
        ((b[off + 5].toLong() and 0xFFL) shl 16) or
        ((b[off + 6].toLong() and 0xFFL) shl 8) or
        (b[off + 7].toLong() and 0xFFL)

internal fun walChecksumBytes(
    data: ByteArray,
    offset: Int,
    length: Int,
    s0: Long,
    s1: Long,
    bigEndian: Boolean,
): Pair<Long, Long> {
    var a = s0 and MASK32
    var b = s1 and MASK32
    var i = offset
    val end = offset + length
    while (i + 8 <= end) {
        val x0: Long
        val x1: Long
        if (bigEndian) {
            x0 = be32(data, i)
            x1 = be32(data, i + 4)
        } else {
            x0 = le32(data, i)
            x1 = le32(data, i + 4)
        }
        a = (a + x0 + b) and MASK32
        b = (b + x1 + a) and MASK32
        i += 8
    }
    return a to b
}

class WrapperSqliteDatabase internal constructor(
    private val mainData: ByteArray,
    val pageSize: Int,
    internal var pageCount: Long,
) {
    internal var usableSize: Int = 0
    internal var encoding: Long = 0
    private var walPages: Map<Long, ByteArray>? = null

    internal fun loadWAL(wal: ByteArray) {
        if (wal.size < 32) return
        val magic = be32(wal, 0)
        val bigEndian: Boolean
        when (magic) {
            0x377f0682L -> bigEndian = false
            0x377f0683L -> bigEndian = true
            else -> return // Empty or uninitialized WAL header.
        }
        val format = be32(wal, 4)
        if (format != 3007000L) throw WrapperSqliteException("sqlite: unsupported wal format $format")
        val walPageSize = be32(wal, 8)
        if (walPageSize != pageSize.toLong()) {
            throw WrapperSqliteException("sqlite: wal page size $walPageSize != db page size $pageSize")
        }
        val salt1 = be32(wal, 16)
        val salt2 = be32(wal, 20)
        val hdrSum1 = be32(wal, 24)
        val hdrSum2 = be32(wal, 28)
        var checksums = walChecksumBytes(wal, 0, 24, 0L, 0L, bigEndian)
        var s0 = checksums.first
        var s1 = checksums.second
        if (s0 != hdrSum1 || s1 != hdrSum2) return

        val frameSize = 24 + pageSize
        val committed = LinkedHashMap<Long, ByteArray>()
        val pending = LinkedHashMap<Long, ByteArray>()
        var off = 32
        while (off + frameSize <= wal.size) {
            val pgNum = be32(wal, off)
            val dbSize = be32(wal, off + 4)
            val fSalt1 = be32(wal, off + 8)
            val fSalt2 = be32(wal, off + 12)
            if (fSalt1 != salt1 || fSalt2 != salt2) break
            val fSum1 = be32(wal, off + 16)
            val fSum2 = be32(wal, off + 20)
            val pageData = wal.copyOfRange(off + 24, off + frameSize)

            checksums = walChecksumBytes(wal, off, 8, s0, s1, bigEndian)
            checksums = walChecksumBytes(wal, off + 24, pageSize, checksums.first, checksums.second, bigEndian)
            val ns0 = checksums.first
            val ns1 = checksums.second
            if (ns0 != fSum1 || ns1 != fSum2) break
            s0 = ns0
            s1 = ns1
            if (pgNum == 0L) break
            pending[pgNum] = pageData
            if (dbSize > 0L) {
                committed.putAll(pending)
                pending.clear()
                pageCount = dbSize
                val it = committed.keys.iterator()
                while (it.hasNext()) {
                    if (it.next() > dbSize) it.remove()
                }
            }
            off += frameSize
        }
        if (committed.isNotEmpty()) walPages = committed
    }

    internal fun page(pgNum: Long): ByteArray {
        if (pgNum == 0L) throw WrapperSqliteException("sqlite: invalid page 0")
        walPages?.get(pgNum)?.let { return it.copyOf() }
        val off = (pgNum - 1L) * pageSize.toLong()
        val end = off + pageSize.toLong()
        if (off < 0L || end > mainData.size.toLong()) {
            throw WrapperSqliteException("sqlite: page $pgNum out of range")
        }
        return mainData.copyOfRange(off.toInt(), end.toInt())
    }

    fun readTableRows(tableName: String): List<Map<String, Any?>> =
        readTableRowsWithColumns(tableName).rows

    fun readTableRowsWithColumns(tableName: String): WrapperSqliteRows {
        val masterRows = try {
            scanTableBTree(1L)
        } catch (e: WrapperSqliteException) {
            throw WrapperSqliteException("sqlite: scan sqlite_master: ${e.message}", e)
        }
        var rootPage = 0L
        var ddl = ""
        var found = false
        for (r in masterRows) {
            if (r.values.size < 5) continue
            val typ = r.values[0] as? String ?: ""
            val name = r.values[1] as? String ?: ""
            if (typ.equals("table", ignoreCase = true) && name.equals(tableName, ignoreCase = true)) {
                val rp = sqliteAsInt64(r.values[3])
                if (rp == null || rp <= 0L || rp > 0xFFFFFFFFL) {
                    throw WrapperSqliteException("sqlite: invalid rootpage for table \"$tableName\"")
                }
                ddl = r.values[4] as? String ?: ""
                rootPage = rp
                found = true
                break
            }
        }
        if (!found) throw WrapperSqliteException("sqlite: table \"$tableName\" not found")
        val schema = try {
            parseSQLiteCreateTable(ddl)
        } catch (e: WrapperSqliteException) {
            throw WrapperSqliteException("sqlite: parse schema for \"$tableName\": ${e.message}", e)
        }
        val rawRows = try {
            scanTableBTree(rootPage)
        } catch (e: WrapperSqliteException) {
            throw WrapperSqliteException("sqlite: scan table \"$tableName\": ${e.message}", e)
        }
        val out = ArrayList<Map<String, Any?>>(rawRows.size)
        for (r in rawRows) {
            val rowMap = LinkedHashMap<String, Any?>(schema.columns.size)
            for (i in schema.columns.indices) {
                var value: Any? = if (i < r.values.size) r.values[i] else null
                if (i == schema.rowidAlias && value == null) value = r.rowid
                rowMap[schema.columns[i]] = value
            }
            out.add(rowMap)
        }
        return WrapperSqliteRows(out, schema.columns)
    }

    private fun scanTableBTree(rootPage: Long): List<WrapperRawRow> {
        val visited = HashSet<Long>()
        val rows = ArrayList<WrapperRawRow>()
        walkTableBTree(rootPage, 0, visited, rows)
        return rows
    }

    private fun walkTableBTree(pgNum: Long, depth: Int, visited: MutableSet<Long>, out: MutableList<WrapperRawRow>) {
        if (depth > 64) throw WrapperSqliteException("sqlite: btree depth exceeded")
        if (!visited.add(pgNum)) throw WrapperSqliteException("sqlite: cycle detected at page $pgNum")
        val pg = page(pgNum)
        val hdrOff = if (pgNum == 1L) 100 else 0
        if (hdrOff + 8 > pg.size) throw WrapperSqliteException("sqlite: truncated btree page header")
        val pageType = pg[hdrOff].toInt() and 0xFF
        val cellCount = be16(pg, hdrOff + 3)
        when (pageType) {
            0x05 -> {
                if (hdrOff + 12 + cellCount * 2 > pg.size) {
                    throw WrapperSqliteException("sqlite: truncated interior page cell pointers")
                }
                val rightMost = be32(pg, hdrOff + 8)
                val ptrBase = hdrOff + 12
                for (i in 0 until cellCount) {
                    val cellOff = be16(pg, ptrBase + i * 2)
                    if (cellOff + 4 > pg.size) throw WrapperSqliteException("sqlite: interior cell out of bounds")
                    val leftChild = be32(pg, cellOff)
                    walkTableBTree(leftChild, depth + 1, visited, out)
                }
                walkTableBTree(rightMost, depth + 1, visited, out)
            }
            0x0d -> {
                if (hdrOff + 8 + cellCount * 2 > pg.size) {
                    throw WrapperSqliteException("sqlite: truncated leaf page cell pointers")
                }
                val ptrBase = hdrOff + 8
                for (i in 0 until cellCount) {
                    val cellOff = be16(pg, ptrBase + i * 2)
                    if (cellOff < hdrOff + 8 + cellCount * 2 || cellOff >= usableSize) {
                        throw WrapperSqliteException("sqlite: leaf cell offset out of bounds")
                    }
                    out.add(readTableLeafCell(pg, cellOff))
                }
            }
            else -> throw WrapperSqliteException("sqlite: unsupported btree page type 0x${pageType.toString(16).padStart(2, '0')}")
        }
    }

    private fun readTableLeafCell(pg: ByteArray, cellOff: Int): WrapperRawRow {
        val first = readSQLiteVarint(pg, cellOff)
        val pSizeU = first.value
        val n1 = first.bytes
        if (pSizeU > (64UL shl 20)) throw WrapperSqliteException("sqlite: cell payload too large")
        val payloadSize = pSizeU.toInt()
        var pos = cellOff + n1

        val second = readSQLiteVarint(pg, pos)
        val rowidU = second.value
        pos += second.bytes

        val u = usableSize
        val x = u - 35
        val m = ((u - 12) * 32 / 255) - 23
        var localSize = payloadSize
        var hasOverflow = false
        if (payloadSize > x) {
            hasOverflow = true
            val k = m + ((payloadSize - m) % (u - 4))
            localSize = if (k <= x) k else m
        }
        if (pos + localSize > u) throw WrapperSqliteException("sqlite: local cell payload exceeds usable page size")

        val payload: ByteArray
        if (!hasOverflow) {
            payload = pg.copyOfRange(pos, pos + localSize)
        } else {
            if (pos + localSize + 4 > u) throw WrapperSqliteException("sqlite: missing overflow page pointer")
            payload = ByteArray(payloadSize)
            pg.copyInto(payload, 0, pos, pos + localSize)
            var written = localSize
            var ovfPage = be32(pg, pos + localSize)
            val seenOvf = HashSet<Long>()
            while (written < payloadSize) {
                if (ovfPage == 0L) throw WrapperSqliteException("sqlite: truncated overflow chain")
                if (!seenOvf.add(ovfPage)) throw WrapperSqliteException("sqlite: cycle in overflow chain")
                val opg = page(ovfPage)
                if (opg.size < 4) throw WrapperSqliteException("sqlite: truncated overflow page")
                ovfPage = be32(opg, 0)
                var chunk = u - 4
                val rem = payloadSize - written
                if (rem < chunk) chunk = rem
                if (opg.size < 4 + chunk) throw WrapperSqliteException("sqlite: truncated overflow page")
                opg.copyInto(payload, written, 4, 4 + chunk)
                written += chunk
            }
        }
        return WrapperRawRow(rowidU.toLong(), decodeRecord(payload))
    }

    private fun decodeRecord(payload: ByteArray): List<Any?> {
        val first = readSQLiteVarint(payload, 0)
        val hdrSizeU = first.value
        val n = first.bytes
        if (hdrSizeU < n.toULong() || hdrSizeU > payload.size.toULong()) {
            throw WrapperSqliteException("sqlite: invalid record header size")
        }
        val hdrSize = hdrSizeU.toInt()
        val serialTypes = ArrayList<ULong>()
        var pos = n
        while (pos < hdrSize) {
            val item = readSQLiteVarint(payload, pos, hdrSize)
            serialTypes.add(item.value)
            pos += item.bytes
        }

        var bodyPos = hdrSize
        val vals = ArrayList<Any?>(serialTypes.size)
        for (st in serialTypes) {
            fun need(n: Int, what: String) {
                if (bodyPos + n > payload.size) throw WrapperSqliteException("sqlite: truncated $what")
            }
            when {
                st == 0UL -> vals.add(null)
                st == 1UL -> {
                    need(1, "int8")
                    vals.add(payload[bodyPos].toLong())
                    bodyPos++
                }
                st == 2UL -> {
                    need(2, "int16")
                    vals.add(be16(payload, bodyPos).toShort().toLong())
                    bodyPos += 2
                }
                st == 3UL -> {
                    need(3, "int24")
                    val v = ((payload[bodyPos].toInt() and 0xFF) shl 24) or
                        ((payload[bodyPos + 1].toInt() and 0xFF) shl 16) or
                        ((payload[bodyPos + 2].toInt() and 0xFF) shl 8)
                    vals.add((v shr 8).toLong())
                    bodyPos += 3
                }
                st == 4UL -> {
                    need(4, "int32")
                    vals.add(be32(payload, bodyPos).toInt().toLong())
                    bodyPos += 4
                }
                st == 5UL -> {
                    need(6, "int48")
                    val v = ((payload[bodyPos].toLong() and 0xFFL) shl 56) or
                        ((payload[bodyPos + 1].toLong() and 0xFFL) shl 48) or
                        ((payload[bodyPos + 2].toLong() and 0xFFL) shl 40) or
                        ((payload[bodyPos + 3].toLong() and 0xFFL) shl 32) or
                        ((payload[bodyPos + 4].toLong() and 0xFFL) shl 24) or
                        ((payload[bodyPos + 5].toLong() and 0xFFL) shl 16)
                    vals.add(v shr 16)
                    bodyPos += 6
                }
                st == 6UL -> {
                    need(8, "int64")
                    vals.add(be64(payload, bodyPos))
                    bodyPos += 8
                }
                st == 7UL -> {
                    need(8, "float64")
                    vals.add(Double.fromBits(be64(payload, bodyPos)))
                    bodyPos += 8
                }
                st == 8UL -> vals.add(0L)
                st == 9UL -> vals.add(1L)
                st == 10UL || st == 11UL -> throw WrapperSqliteException("sqlite: reserved serial type $st")
                st >= 12UL && (st and 1UL) == 0UL -> {
                    val szU = (st - 12UL) / 2UL
                    if (szU > (payload.size - bodyPos).toULong()) throw WrapperSqliteException("sqlite: truncated blob")
                    val sz = szU.toInt()
                    vals.add(payload.copyOfRange(bodyPos, bodyPos + sz))
                    bodyPos += sz
                }
                else -> {
                    val szU = (st - 13UL) / 2UL
                    if (szU > (payload.size - bodyPos).toULong()) throw WrapperSqliteException("sqlite: truncated text")
                    val sz = szU.toInt()
                    vals.add(decodeText(payload.copyOfRange(bodyPos, bodyPos + sz)))
                    bodyPos += sz
                }
            }
        }
        return vals
    }

    private fun decodeText(raw: ByteArray): String {
        return when (encoding) {
            2L -> decodeUtf16(raw, littleEndian = true)
            3L -> decodeUtf16(raw, littleEndian = false)
            else -> raw.decodeToString()
        }
    }

    private fun decodeUtf16(raw: ByteArray, littleEndian: Boolean): String {
        val n = raw.size / 2
        val units = IntArray(n)
        for (i in 0 until n) {
            val a = raw[i * 2].toInt() and 0xFF
            val b = raw[i * 2 + 1].toInt() and 0xFF
            units[i] = if (littleEndian) (a or (b shl 8)) else ((a shl 8) or b)
        }
        val sb = StringBuilder(n)
        var i = 0
        while (i < n) {
            val u = units[i]
            if (u in 0xD800..0xDBFF) {
                if (i + 1 < n && units[i + 1] in 0xDC00..0xDFFF) {
                    sb.append(units[i].toChar()).append(units[i + 1].toChar())
                    i += 2
                } else {
                    sb.append('\uFFFD')
                    i++
                }
            } else if (u in 0xDC00..0xDFFF) {
                sb.append('\uFFFD')
                i++
            } else {
                sb.append(u.toChar())
                i++
            }
        }
        return sb.toString()
    }
}

private data class WrapperRawRow(val rowid: Long, val values: List<Any?>)
internal data class WrapperVarint(val value: ULong, val bytes: Int)

internal fun readSQLiteVarint(b: ByteArray, offset: Int = 0, limit: Int = b.size): WrapperVarint {
    val end = minOf(limit, b.size)
    if (offset >= end) throw WrapperSqliteException("sqlite: truncated varint")
    var v = 0UL
    for (i in 0 until 8) {
        if (offset + i >= end) throw WrapperSqliteException("sqlite: truncated varint")
        val c = b[offset + i].toInt() and 0xFF
        v = (v shl 7) or (c and 0x7F).toULong()
        if (c and 0x80 == 0) return WrapperVarint(v, i + 1)
    }
    if (offset + 9 > end) throw WrapperSqliteException("sqlite: truncated 9-byte varint")
    v = (v shl 8) or (b[offset + 8].toLong() and 0xFFL).toULong()
    return WrapperVarint(v, 9)
}

internal fun sqliteAsInt64(v: Any?): Long? = v as? Long

internal fun sqliteRowField(row: Map<String, Any?>, name: String): Pair<Any?, Boolean> {
    if (row.containsKey(name)) return row[name] to true
    for ((k, v) in row) {
        if (k.equals(name, ignoreCase = true)) return v to true
    }
    return null to false
}

internal fun sqliteHasColumns(cols: List<String>, vararg required: String): Boolean =
    required.all { req -> cols.any { it.equals(req, ignoreCase = true) } }

/** Parse CREATE TABLE text only for ordered column names and a rowid alias. */
internal fun parseSQLiteCreateTable(ddl: String): WrapperSqliteSchema {
    var rowidAlias = -1
    val start = ddl.indexOf('(')
    if (start < 0) throw WrapperSqliteException("missing column list")
    val end = findMatchingParen(ddl, start)
    if (end < 0) throw WrapperSqliteException("unclosed column list")
    val tail = ddl.substring(end + 1).uppercase()
    if (tail.contains("WITHOUT") && tail.contains("ROWID")) {
        throw WrapperSqliteException("WITHOUT ROWID tables are not supported")
    }

    val body = ddl.substring(start + 1, end)
    val columns = ArrayList<String>()
    val colTypes = ArrayList<String>()
    val tablePKCols = ArrayList<String>()
    for (rawItem in splitSQLTopLevel(body)) {
        val item = rawItem.trim()
        if (item.isEmpty()) continue
        var toks = tokenizeSQLClause(item)
        if (toks.isEmpty()) continue
        var upper0 = toks[0].uppercase()
        if (upper0 == "CONSTRAINT") {
            if (toks.size >= 3) {
                toks = toks.subList(2, toks.size)
                upper0 = toks[0].uppercase()
            }
        }
        when (upper0) {
            "PRIMARY" -> {
                if (toks.size >= 2 && toks[1].equals("KEY", ignoreCase = true)) {
                    val lp = item.indexOf('(')
                    if (lp >= 0) {
                        val rp = findMatchingParen(item, lp)
                        if (rp > lp) {
                            for (part in splitSQLTopLevel(item.substring(lp + 1, rp))) {
                                val pt = tokenizeSQLClause(part)
                                if (pt.isNotEmpty()) tablePKCols.add(unquoteSQLIdent(pt[0]))
                            }
                        }
                    }
                }
                continue
            }
            "UNIQUE", "CHECK", "FOREIGN" -> continue
        }

        val colName = unquoteSQLIdent(toks[0])
        val colIdx = columns.size
        columns.add(colName)

        val typeToks = ArrayList<String>()
        var isInlinePK = false
        var isDescPK = false
        var i = 1
        while (i < toks.size) {
            val u = toks[i].uppercase()
            if (isSQLColumnConstraintStart(u)) {
                var j = i
                while (j < toks.size) {
                    if (toks[j].equals("PRIMARY", ignoreCase = true) && j + 1 < toks.size &&
                        toks[j + 1].equals("KEY", ignoreCase = true)
                    ) {
                        isInlinePK = true
                        if (j + 2 < toks.size && toks[j + 2].equals("DESC", ignoreCase = true)) {
                            isDescPK = true
                        }
                    }
                    j++
                }
                break
            }
            typeToks.add(u)
            i++
        }
        val declaredType = typeToks.joinToString(" ")
        colTypes.add(declaredType)
        if (isInlinePK && !isDescPK && declaredType == "INTEGER") rowidAlias = colIdx
    }

    if (rowidAlias < 0 && tablePKCols.size == 1) {
        for (i in columns.indices) {
            if (columns[i].equals(tablePKCols[0], ignoreCase = true) && colTypes[i] == "INTEGER") {
                rowidAlias = i
                break
            }
        }
    }
    if (columns.isEmpty()) throw WrapperSqliteException("no columns parsed from CREATE TABLE")
    return WrapperSqliteSchema(columns, rowidAlias)
}

private fun isSQLColumnConstraintStart(upperTok: String): Boolean = when (upperTok) {
    "CONSTRAINT", "PRIMARY", "NOT", "NULL", "UNIQUE", "CHECK", "DEFAULT", "COLLATE",
    "REFERENCES", "GENERATED", "AS" -> true
    else -> false
}

private fun findMatchingParen(s: String, openIdx: Int): Int {
    var depth = 0
    var quote = '\u0000'
    var i = openIdx
    while (i < s.length) {
        val c = s[i]
        if (quote != '\u0000') {
            if (quote == '[') {
                if (c == ']') quote = '\u0000'
            } else if (c == quote) {
                if (i + 1 < s.length && s[i + 1] == quote) {
                    i++
                    i++
                    continue
                }
                quote = '\u0000'
            }
            i++
            continue
        }
        when (c) {
            '\'', '"', '`', '[' -> quote = c
            '(' -> depth++
            ')' -> {
                depth--
                if (depth == 0) return i
            }
        }
        i++
    }
    return -1
}

private fun splitSQLTopLevel(s: String): List<String> {
    val out = ArrayList<String>()
    var depth = 0
    var quote = '\u0000'
    var start = 0
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (quote != '\u0000') {
            if (quote == '[') {
                if (c == ']') quote = '\u0000'
            } else if (c == quote) {
                if (i + 1 < s.length && s[i + 1] == quote) {
                    i += 2
                    continue
                }
                quote = '\u0000'
            }
            i++
            continue
        }
        when (c) {
            '\'', '"', '`', '[' -> quote = c
            '(' -> depth++
            ')' -> if (depth > 0) depth--
            ',' -> if (depth == 0) {
                out.add(s.substring(start, i))
                start = i + 1
            }
        }
        i++
    }
    out.add(s.substring(start))
    return out
}

private fun tokenizeSQLClause(s: String): List<String> {
    val toks = ArrayList<String>()
    var i = 0
    fun whitespace(c: Char) = c == ' ' || c == '\t' || c == '\r' || c == '\n'
    while (i < s.length) {
        while (i < s.length && whitespace(s[i])) i++
        if (i >= s.length) break
        val c = s[i]
        if (c == '(') {
            val end = findMatchingParen(s, i)
            if (end < 0) {
                toks.add(s.substring(i))
                break
            }
            toks.add(s.substring(i, end + 1))
            i = end + 1
            continue
        }
        if (c == '"' || c == '`' || c == '\'') {
            val start = i
            i++
            while (i < s.length) {
                if (s[i] == c) {
                    if (i + 1 < s.length && s[i + 1] == c) {
                        i += 2
                        continue
                    }
                    i++
                    break
                }
                i++
            }
            toks.add(s.substring(start, i))
            continue
        }
        if (c == '[') {
            val start = i
            i++
            while (i < s.length && s[i] != ']') i++
            if (i < s.length) i++
            toks.add(s.substring(start, i))
            continue
        }
        val start = i
        while (i < s.length && !whitespace(s[i]) && s[i] != '(' && s[i] != ')') i++
        if (i == start) {
            i++
            continue
        }
        toks.add(s.substring(start, i))
    }
    return toks
}

private fun unquoteSQLIdent(tok: String): String {
    if (tok.length >= 2) {
        when (tok[0]) {
            '"', '`', '\'' -> if (tok[tok.length - 1] == tok[0]) {
                val q = tok[0].toString()
                return tok.substring(1, tok.length - 1).replace(q + q, q)
            }
            '[' -> if (tok[tok.length - 1] == ']') return tok.substring(1, tok.length - 1)
        }
    }
    return tok
}

internal fun openSQLiteReadOnly(path: AmFile): WrapperSqliteDatabase {
    val mainData = try {
        path.readBytes()
    } catch (e: AmFileNotFoundException) {
        throw WrapperSqliteException("sqlite: cannot read $path", e)
    } catch (e: AmIOException) {
        throw WrapperSqliteException("sqlite: cannot read $path", e)
    }
    if (mainData.size < 100 || !mainData.copyOfRange(0, 16).contentEquals(SQLITE_HEADER_MAGIC.encodeToByteArray())) {
        throw WrapperSqliteException("sqlite: invalid database header")
    }
    var pageSize = be16(mainData, 16)
    if (pageSize == 1) pageSize = 65536
    if (pageSize < 512 || pageSize > 65536 || pageSize and (pageSize - 1) != 0) {
        throw WrapperSqliteException("sqlite: invalid page size $pageSize")
    }
    if (mainData.size < pageSize) throw WrapperSqliteException("sqlite: truncated first page")

    var pageCount = be32(mainData, 28)
    if (pageCount == 0L) pageCount = (mainData.size / pageSize).toLong()
    val db = WrapperSqliteDatabase(mainData, pageSize, pageCount)

    val walFile = AmFile(path.path + "-wal")
    if (walFile.exists()) {
        val walData = try {
            walFile.readBytes()
        } catch (e: AmIOException) {
            throw WrapperSqliteException("sqlite: cannot read WAL for $path", e)
        }
        db.loadWAL(walData)
    }

    val page1 = db.page(1L)
    if (page1.size < 100 || !page1.copyOfRange(0, 16).contentEquals(SQLITE_HEADER_MAGIC.encodeToByteArray())) {
        throw WrapperSqliteException("sqlite: invalid effective page 1 header")
    }
    val reserved = page1[20].toInt() and 0xFF
    if (reserved >= pageSize - 35) throw WrapperSqliteException("sqlite: invalid reserved page space")
    db.usableSize = pageSize - reserved
    val encoding = be32(page1, 56)
    db.encoding = if (encoding == 0L) 1L else encoding
    return db
}
