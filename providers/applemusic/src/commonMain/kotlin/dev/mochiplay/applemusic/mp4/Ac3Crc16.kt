package dev.mochiplay.applemusic.mp4

// Table k includes k trailing zero bytes, so eight input bytes can be folded at once.
private val ac3CrcTables = Array(8) { IntArray(256) }.also { table ->
    for (byte in 0..255) {
        var crc = byte shl 8
        repeat(8) {
            crc = (crc shl 1) xor (if (crc and 0x8000 != 0) 0x8005 else 0)
        }
        table[0][byte] = crc and 0xffff
    }
    for (k in 1..7) for (byte in 0..255) {
        val prev = table[k - 1][byte]
        table[k][byte] = ((prev shl 8) and 0xffff) xor table[0][prev ushr 8]
    }
}

/** ETSI TS 102 366 CRC-16, MSB first, initial remainder zero. [end] is exclusive. */
fun ac3Crc16(data: ByteArray, start: Int = 0, end: Int = data.size): Int = ac3Crc16Update(0, data, start, end)

/** Continue a previous [ac3Crc16] calculation without copying the input range. */
fun ac3Crc16Update(crc: Int, data: ByteArray, start: Int = 0, end: Int = data.size): Int {
    require(crc in 0..0xffff) { "Invalid CRC-16 remainder" }
    require(start >= 0 && end in start..data.size) { "Invalid CRC-16 byte range" }
    val t = ac3CrcTables
    var result = crc
    var i = start
    while (end - i >= 8) {
        result = t[7][(result ushr 8) xor (data[i].toInt() and 255)] xor
            t[6][(result xor data[i + 1].toInt()) and 255] xor
            t[5][data[i + 2].toInt() and 255] xor t[4][data[i + 3].toInt() and 255] xor
            t[3][data[i + 4].toInt() and 255] xor t[2][data[i + 5].toInt() and 255] xor
            t[1][data[i + 6].toInt() and 255] xor t[0][data[i + 7].toInt() and 255]
        i += 8
    }
    while (i < end) {
        val index = (result ushr 8) xor (data[i++].toInt() and 255)
        result = ((result shl 8) and 0xffff) xor t[0][index]
    }
    return result
}
