package dev.mochiplay.applemusic.account

// Faithful Kotlin/JVM port of account/wrapper_v.go.
//
// The reference contains generated straight-line state machines. Their integer
// expressions are signed 64-bit two's-complement arithmetic in Go; Kotlin Long
// arithmetic has the same wraparound rules. Shift counts are translated through
// shlGo/shrGo because Go shifts by >= 64 yield zero/sign-extension whereas JVM
// shifts mask the count. Byte values are kept as 0..255 Int entries and each
// byte conversion masks with 0xff.

internal data class WrapperVMixResult(
    val state: IntArray,
    val tableA: IntArray,
    val tableB: IntArray,
    val seed: IntArray,
)

internal fun mask8(v: Long): Long = v and 0xFFL

internal fun shlGo(v: Long, s: Long): Long {
    if (s < 0L || s >= 64L) return 0L
    return v shl s.toInt()
}

internal fun shrGo(v: Long, s: Long): Long {
    if (s < 0L || s >= 64L) return if (v < 0L) -1L else 0L
    return v shr s.toInt()
}

internal fun u32(v: Long): Long = v and 0xFFFFFFFFL

internal fun shlU64Go(v: ULong, s: Long): Long {
    if (s < 0L || s >= 64L) return 0L
    return (v shl s.toInt()).toLong()
}

internal fun shrU64Go(v: ULong, s: Long): Long {
    if (s < 0L || s >= 64L) return 0L
    return (v shr s.toInt()).toLong()
}

// tables generated from wrapper_v.go
// Generated from wrapper_v.go; packed as hex to keep JVM <clinit> small.
internal val wrapperTableWork = wrapperHexIntArray(
    "b2d6f891e92207de5f21bcb5564c861451957498ac5d50720184245155dc12a3c257de257af891946189746793140582" +
    "d794e0ffb771d2abdf9a7c8b1051f972"
)
internal val wrapperTableOutput = wrapperHexIntArray(
    "3e7cb3af22b6dac047c1deb6ba61ae97e4038eef8a5734cbe49c8c4906256db072c6cfd4b4f1e027144af02c1f62430c" +
    "200d29503868b72cf05180e5f72b446f"
)
internal val wrapperMixFirstTableBInit = wrapperHexIntArray(
    "063bac202ab70d63543b623dbbb587a7fcf600acfe00db4dcb00001240d0ba0023ba789a53414afe4b2c0133b4f6eed1" +
    "78a2149ab40095fef835002400d0a3ae"
)
internal val wrapperMixSecondTableAInit = wrapperHexIntArray(
    "a2a49c09dff7006bb80d7fced7be3f00abf09068e632a9d9334197abf9c2df7b5567e0c6fcfd98e5d86f551724ce4bc3" +
    "810000000036f60c349a6600f10898d4"
)
internal val wrapperSeedWorkPrefix = wrapperHexIntArray("0600ba97000000000000ef3b002b0800a56700000000a200f400819b53000000")
internal val wrapperSeedOutputPrefix = wrapperHexIntArray("00e0003fc700d6b10000000098debe59c108b924")
internal val wrapperVTables: Array<IntArray> = arrayOf(
    wrapperHexIntArray("b2d6f891e92207de5f21bcb5564c861451957498ac5d50720184245155dc12a3c257de257af891946189746793140582d794e0ffb771d2abdf9a7c8b1051f972"),
    wrapperHexIntArray("063bac202ab70d63543b623dbbb587a7fcf65dacfee3db4dcb80401240d0baf123ba789a53414afe4b2c0133b4f6eed14ca2149ab44995fef83500247ad0a328"),
    wrapperHexIntArray("86798c1fd3b4cbddb6cc6fad4e1730bc9ec53d84905c77cd82832809fa0651114b6ef330f4d4fd32e5fd0febc122342a9a31a725388dcf04bd36b0c4bccf5d6a"),
    wrapperHexIntArray("693210cf65bcee246822cad788bb1025314d732ecb61888e85f054c6f1e6ac38dc3e4dcc81f8eaf6bdda4a733bfc70ee191d4487198ae7210ba05f86bdc5fc05"),
    wrapperHexIntArray("3e7cb3af22b6dac047c1deb6ba61ae97e4038eef8a5734cbe49c8c4906256db072c6cfd4b4f1e027144af02c1f62430c200d29503868b72cf05119e5f72b446f"),
    wrapperHexIntArray("a2a49c09dff7776bf00d7fced7be3f92abf09068e632a9d9334197abf9c2df7b5567e0c6fcfd98e5d86f551724ce4bc3818b9651fc36f60c349a66f2f10898d4"),
    wrapperHexIntArray("3e7cb3af00b6dac009c1de000061ae0000d68eef8a0034cbe49c8c4900256db072c6cf00b4f1e027004af02c1f62000c200d29503868b72cf0001900f7ee446f"),
    wrapperHexIntArray("3e7cb3af00b6dac009c1de000061ae0000d68eef8a0034cbe49c8c4900006db072c6cf00b4f1e02700cdf02c1f62000c200d29503868b72cf0001900f7ee446f"),
    wrapperHexIntArray("3e7cb3af00b6dac009c1de000061ae0000d68eef8a0034cbe49c8c4900006db072c6cf00b4f1e02700cdf02c1f62000c200d29503868b72cf0001900f7ee446f"),
    wrapperHexIntArray("3e7cb3af0000dac009c1de000061ae0000d68eef8a0034cbe49c8c4900006db072c6cf00b4f1e02700cdf02c1f62000c200d29503868b72cf0001900f7ee446f"),
    wrapperHexIntArray("3e7cb3af22b6dac047c1deb6ba61ae97e4038eef8a5734cbe49c8c4906256db072c6cfd4b4f1e027144af02c1f62430c200d29503868b72cf05180e5f72b446f"),
)

internal fun wrapperRotl8(v: Int, s: Int): Int {
    val k = s and 7
    val x = v and 0xFF
    return ((x shl k) or (x ushr (8 - k))) and 0xFF
}

internal fun wrapperRotl8I64(v: Long, s: Long): Long =
    wrapperRotl8((v and 0xFFL).toInt(), (s and 7L).toInt()).toLong()

internal fun wrapperPow2(v: Long): Long = v * v

internal fun wrapperPow3(v: Long): Long = v * v * v

internal fun wrapperFloorDiv(a: Long, b: Long): Long {
    var q = a / b
    if ((a xor b) < 0L && a % b != 0L) q--
    return q
}

internal fun wrapperCond(condition: Boolean, a: Long, b: Long): Long = if (condition) a else b

internal fun wrapperM199(a: Long, b: Long): Long {
    val s = ((b + 2L) and 7L).toInt()
    if (s == 0) return 97L
    val u = (a - 78L).toUInt()
    val t = (((u shr s) xor (u shl (8 - s))) and 7u).toInt().toLong()
    if (t != 0L) return (wrapperRotl8I64(175L, -t) + 97L) and 255L
    return 97L
}

internal fun wrapperWorkLength(data: IntArray): Int {
    var sumAll = 0
    for (b in data) sumAll += b and 0xFF
    val sum3 = (data[0] and 0xFF) + (data[1] and 0xFF) + (data[2] and 0xFF)
    var r = (5 - 23 * sumAll - sum3) % 121
    if (r < 0) r += 121
    return 80 + r
}

internal fun wrapperDiffuseV(stored: IntArray, first: Boolean): IntArray {
    val state = IntArray(stored.size)
    if (first) {
        for (i in stored.indices) state[i] = (stored[i] xor 0x78) and 0xFF
    } else {
        for (i in stored.indices) state[i] = (stored[i] + 0xb2) and 0xFF
    }
    val delays = intArrayOf(13, 57, 155)
    for (step in 0 until 4 * wrapperVStateSize) {
        val slot = step % wrapperVStateSize
        val idx = IntArray(3)
        for (k in 0..2) {
            val delay = delays[k]
            if (first) {
                var d = (slot - delay) % wrapperVStateSize
                if (d < 0) d += wrapperVStateSize
                idx[k] = d
            } else {
                idx[k] = ((step - delay).toUInt() % wrapperVStateSize.toUInt()).toInt()
            }
        }
        state[slot] = (
            (state[slot] xor wrapperRotl8(state[idx[0]], 3)) +
                wrapperRotl8(state[idx[1]], 5) -
                wrapperRotl8(state[idx[2]], 7)
            ) and 0xFF
    }
    if (first) {
        for (i in state.indices) state[i] = (state[i] xor 0x78) and 0xFF
    } else {
        for (i in state.indices) state[i] = (state[i] + 0x4e) and 0xFF
    }
    return state
}

internal fun wrapperMixFirst(stateIn: IntArray): WrapperVMixResult {
    val state = stateIn.copyOf()
    val table_a = wrapperTableWork.copyOf()
    val table_b = wrapperMixFirstTableBInit.copyOf()
    val seed = IntArray(26)
// extracted lines 215..402
    var mix0: Long = (state[(41L).toInt()].toLong())
    var mix1: Long = (state[(44L).toInt()].toLong())
    var mix2: Long = (state[(58L).toInt()].toLong())
    var mix3: Long = (state[(81L).toInt()].toLong())
    var mix4: Long = (state[(92L).toInt()].toLong())
    var mix5: Long = (state[(103L).toInt()].toLong())
    var mix6: Long = (state[(105L).toInt()].toLong())
    var mix7: Long = (state[(106L).toInt()].toLong())
    var mix8: Long = (state[(109L).toInt()].toLong())
    var mix9: Long = (state[(119L).toInt()].toLong())
    var mix10: Long = (state[(147L).toInt()].toLong())
    var mix11: Long = (state[(149L).toInt()].toLong())
    var mix12: Long = (state[(160L).toInt()].toLong())
    var mix13: Long = (state[(171L).toInt()].toLong())
    var mix14: Long = (state[(176L).toInt()].toLong())
    var mix15: Long = (state[(180L).toInt()].toLong())
    var mix16: Long = (state[(223L).toInt()].toLong())
    var mix17: Long = (state[(247L).toInt()].toLong())
    var mix18: Long = (wrapperVTables[(0L).toInt()][((((state[(114L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix23: Long = ((shrGo((mix4 and 254L), 1L) xor ((((253L * (mix18 xor 120L)) + 127L) and 255L) xor 23L)) xor 77L)
    val T1 = wrapperVTables[(1L).toInt()].copyOf()
    T1[(58L).toInt()] = (mask8(mix23)).toInt()
    var mix24: Long = (T1[(((mix17 and 63L) xor 56L)).toInt()].toLong())
    var mix29: Long = (wrapperVTables[(2L).toInt()][((((state[(235L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix32: Long = (wrapperVTables[(2L).toInt()][((((state[(17L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix42: Long = (((((wrapperFloorDiv((mix29 xor 120L), 5L) + 232L) and 255L) + (mix32 and 2L)) + 33L) and 255L)
    var mix43: Long = (T1[(mix42).toInt()].toLong())
    var mix44: Long = (T1[((((state[(78L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix45: Long = (wrapperVTables[(2L).toInt()][(((shrGo((mix7 and 164L), 2L) or shrGo((mix7 and 32L), 1L)) xor 43L)).toInt()].toLong())
    var mix59: Long = (((((mix43 and (((mix44 xor 120L) * (mix45 xor 120L)) and 255L)) and 142L) xor (mix43 and 140L)) xor ((((mix44 xor 120L) * (mix45 xor 120L)) and 255L) and 244L)) xor 26L)
    var mix60: Long = (((25L * wrapperPow3((mix24 xor 120L))) and 255L) xor 18L)
    val T0 = wrapperVTables[(0L).toInt()].copyOf()
    T0[(4L).toInt()] = (mask8(173L)).toInt()
    T0[(30L).toInt()] = (mask8(mix60)).toInt()
    var mix61: Long = (T0[(((mix10 and 63L) xor 56L)).toInt()].toLong())
    var mix62: Long = (wrapperVTables[(2L).toInt()][((((state[(138L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix66: Long = (((mix61 and 66L) xor ((103L * (mix62 xor 120L)) and 177L)) xor 64L)
    var mix67: Long = (T1[(((mix4 and 63L) xor 56L)).toInt()].toLong())
    var mix71: Long = ((shrGo(206L, (mix67 and 7L)) xor shlGo(206L, ((-mix67) and 7L))) and 255L)
    var mix72: Long = (wrapperVTables[(2L).toInt()][((((state[(208L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix78: Long = (wrapperCond(((mix72 and 7L) != 0L), wrapperRotl8I64(mix71, (mix72 and 7L)), 0L) xor 122L)
    T0[(21L).toInt()] = (mask8(((mix66 and 255L) xor 120L))).toInt()
    var mix79: Long = (T0[((((state[(43L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix80: Long = (wrapperVTables[(2L).toInt()][(((mix14 and 63L) xor 56L)).toInt()].toLong())
    T1[(60L).toInt()] = (mask8(mix78)).toInt()
    var mix81: Long = (T1[((((state[(59L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix90: Long = (((248L - (((((((mix79 xor 120L) and (mix80 xor 120L)) and 1L) or (((mix79 xor 120L) and (mix81 xor 120L)) and 10L)) or (((mix79 xor 120L) or (mix81 xor 120L)) and 4L)) or (((mix79 xor 120L) or (mix80 xor 120L)) and 16L)) or ((mix81 xor 120L) and 128L))) and 255L) xor 120L)
    var mix93: Long = (T0[(((mix17 and 63L) xor 56L)).toInt()].toLong())
    var mix103: Long = (155L xor (wrapperVTables[(2L).toInt()][((((T0[((((state[(219L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong()) and 23L) xor 16L)).toInt()].toLong()))
    var mix104: Long = (T0[(((shrGo((mix7 and 164L), 2L) or shrGo((mix7 and 32L), 1L)) xor 43L)).toInt()].toLong())
    var mix105: Long = ((((((((mix104 xor 120L) + 137L) and 255L) xor 1L) + (((12L + ((mix14 xor 120L) and 244L)) and 255L) xor 124L)) + 132L) and 255L) xor 6L)
    var mix107: Long = (wrapperVTables[(2L).toInt()][((((state[(158L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix119: Long = ((((((40L xor (((((shrGo((mix7 and 4L), 2L) or shrGo((mix7 and 32L), 2L)) or shrGo((mix7 and 32L), 1L)) or shrGo((mix7 and 128L), 2L)) or shlGo((mix7 and 2L), 6L)) and 56L)) xor (mix107 and 171L)) xor ((mix107 and ((((shrGo((mix7 and 4L), 2L) or shrGo((mix7 and 32L), 2L)) or shrGo((mix7 and 32L), 1L)) or shrGo((mix7 and 128L), 2L)) or shlGo((mix7 and 2L), 6L))) and 185L)) xor (shrGo(mix66, 1L) and 83L)) xor ((shrGo(mix66, 1L) and ((((shrGo((mix7 and 4L), 2L) or shrGo((mix7 and 32L), 2L)) or shrGo((mix7 and 32L), 1L)) or shrGo((mix7 and 128L), 2L)) or shlGo((mix7 and 2L), 6L))) and 57L)) xor ((shrGo(mix66, 1L) and mix107) and 127L))
    T1[(18L).toInt()] = (mask8(((mix119 and 255L) xor 120L))).toInt()
    T1[(21L).toInt()] = (mask8(mix103)).toInt()
    T1[(25L).toInt()] = (mask8(mix105)).toInt()
    T1[(26L).toInt()] = (mask8(mix90)).toInt()
    T1[(48L).toInt()] = (mask8(120L)).toInt()
    var mix121: Long = (T1[((((state[(168L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix128: Long = (T1[(((shrGo((mix7 and 164L), 2L) or shrGo((mix7 and 32L), 1L)) xor 43L)).toInt()].toLong())
    var mix129: Long = (T1[(35L).toInt()].toLong())
    var mix138: Long = (108L xor (wrapperVTables[(2L).toInt()][((((state[(32L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong()))
    var mix140: Long = (((((((119L + ((mix1 xor 120L) and 11L)) and 255L) xor 127L) + ((((255L * mix6) + 7L) and 255L) xor 7L)) + 176L) and 255L) xor 10L)
    var mix141: Long = ((((mix1 - mix6) + 1L) and 3L) xor 3L)
    var mix142: Long = (((((((119L + ((mix1 xor 120L) and 11L)) and 255L) xor 127L) + ((((255L * mix6) + 7L) and 255L) xor 7L)) + 176L) and 255L) xor 10L)
    var mix143: Long = (wrapperVTables[(2L).toInt()][((((state[(63L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix145: Long = ((mix143 and 59L) xor 18L)
    var mix146: Long = (((196L - mix145) and 255L) xor 120L)
    T1[(63L).toInt()] = (mask8(174L)).toInt()
    var mix147: Long = (T1[((((state[(130L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix148: Long = (wrapperVTables[(2L).toInt()][(((mix59 and 63L) xor 38L)).toInt()].toLong())
    T0[(10L).toInt()] = (mask8(mix146)).toInt()
    T0[(36L).toInt()] = (mask8((255L - mix148))).toInt()
    T0[(45L).toInt()] = (mask8(mix138)).toInt()
    var mix149: Long = (T0[(((mix10 and 63L) xor 56L)).toInt()].toLong())
    var mix151: Long = (wrapperVTables[(2L).toInt()][((((state[(73L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix157: Long = (((((wrapperFloorDiv((mix149 xor 120L), 5L) and 12L) or ((mix151 xor 120L) and 51L)) + 49L) and 255L) xor 120L)
    var mix158: Long = (T0[((((state[(241L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix161: Long = ((mix45 and 55L) xor 2L)
    var mix162: Long = (((((mix12 xor 120L) - (mix8 xor 120L)) + 127L) and 255L) xor 211L)
    T0[(0L).toInt()] = (mask8(mix161)).toInt()
    T0[(20L).toInt()] = (mask8(mix162)).toInt()
    T0[(62L).toInt()] = (mask8(mix148)).toInt()
    var mix163: Long = (T0[((((state[(94L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix172: Long = ((wrapperPow3(wrapperRotl8I64((mix163 xor 120L), 6L)) and 255L) xor 120L)
    var mix173: Long = (mix103 xor 120L)
    T1[(53L).toInt()] = (mask8(mix157)).toInt()
    var mix174: Long = (T1[(18L).toInt()].toLong())
    var mix186: Long = (((mix173 + ((((((mix11 xor 120L) + 70L) and 255L) and (mix174 xor 120L)) and 29L) or (((((mix11 xor 120L) + 70L) and 255L) or (mix174 xor 120L)) and 226L))) and 255L) xor 120L)
    var mix187: Long = (T0[((((state[(192L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    val T1_1 = wrapperVTables[(1L).toInt()].copyOf()
    T1_1[(18L).toInt()] = (mask8(((mix119 and 255L) xor 120L))).toInt()
    T1_1[(21L).toInt()] = (mask8(mix186)).toInt()
    T1_1[(25L).toInt()] = (mask8(mix105)).toInt()
    T1_1[(26L).toInt()] = (mask8(mix90)).toInt()
    T1_1[(48L).toInt()] = (mask8(120L)).toInt()
    T1_1[(53L).toInt()] = (mask8(mix157)).toInt()
    T1_1[(58L).toInt()] = (mask8(mix23)).toInt()
    T1_1[(60L).toInt()] = (mask8(mix78)).toInt()
    T1_1[(63L).toInt()] = (mask8(174L)).toInt()
    var mix188: Long = (T1_1[((((state[(46L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    val T0_1 = wrapperVTables[(0L).toInt()].copyOf()
    T0_1[(4L).toInt()] = (mask8(173L)).toInt()
    T0_1[(21L).toInt()] = (mask8(((mix66 and 255L) xor 120L))).toInt()
    T0_1[(30L).toInt()] = (mask8(mix60)).toInt()
    var mix189: Long = (T0_1[((((state[(184L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    T0[(27L).toInt()] = (mask8((shlGo((mix187 and 72L), 1L) xor 131L))).toInt()
    var mix190: Long = (T0[(((mix189 and 63L) xor 53L)).toInt()].toLong())
    var mix193: Long = ((mix2 and 57L) xor 117L)
    var mix194: Long = (T1_1[((((state[(221L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix195: Long = (T0[((((state[(224L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix198: Long = ((((mix194 and mix195) xor (mix194 and 154L)) xor (mix195 and 154L)) xor 120L)
    var mix200: Long = (wrapperVTables[(2L).toInt()][((((state[(104L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix204: Long = ((mix0 + mix200) and 10L)
    var mix205: Long = (wrapperVTables[(2L).toInt()][((((state[(113L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix208: Long = (mix205 xor 106L)
    var mix214: Long = (wrapperVTables[(2L).toInt()][((((state[(12L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix234: Long = (((219L - (((159L xor ((mix42 xor 120L) and 48L)) xor ((((mix214 xor 120L) + 12L) and 255L) and 72L)) xor (((((mix214 xor 120L) + 12L) and 255L) and (mix42 xor 120L)) and 63L))) and 255L) xor 120L)
    var mix235: Long = (wrapperVTables[(2L).toInt()][((((state[(162L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix238: Long = (T0[((((state[(33L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    T0[(31L).toInt()] = (mask8(mix234)).toInt()
    var mix239: Long = (T0[(((mix13 and 63L) xor 56L)).toInt()].toLong())
    var mix240: Long = ((((mix239 and 179L) xor 48L) * ((shrGo((mix163 and 4L), 2L) or 8L) or ((mix172 xor 48L) and 48L))) and 255L)
    var mix260: Long = (((4L * wrapperPow2((mix234 xor 120L))) and 255L) xor 120L)
    T0[(26L).toInt()] = (mask8(mix260)).toInt()
    var mix261: Long = (T0[((((state[(23L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong())
    var mix263: Long = (T0[(((mix189 and 63L) xor 53L)).toInt()].toLong())
    state[(69L).toInt()] = (mask8(204L)).toInt()
    state[(105L).toInt()] = (mask8((((((((((mix1 and 11L) xor shlGo((mix1 and 8L), 1L)) xor shlGo((mix1 and 8L), 2L)) xor shlGo((mix1 and 8L), 3L)) xor shlGo((mix1 and 8L), 4L)) + (((255L * (mix6 xor 120L)) + 120L) and 255L)) + 79L) and 255L) xor 7L))).toInt()
    state[(108L).toInt()] = (mask8(((((state[(108L).toInt()].toLong()) xor shlGo(((T0_1[((((state[(120L).toInt()].toLong()) and 63L) xor 56L)).toInt()].toLong()) and 57L), 1L)) xor 124L) and 255L))).toInt()
    state[(109L).toInt()] = (mask8((((((mix12 xor 120L) - (mix8 xor 120L)) + 127L) and 255L) xor 7L))).toInt()
    state[(115L).toInt()] = (mask8(39L)).toInt()
    state[(119L).toInt()] = (mask8(((((mix9 xor 120L) + wrapperPow3(((mix16 xor 120L) or (mix93 xor 120L)))) and 255L) xor 120L))).toInt()
    state[(149L).toInt()] = (mask8(((((255L * (mix11 xor 120L)) + 57L) and 255L) xor 7L))).toInt()
    state[(177L).toInt()] = (mask8(mix147)).toInt()
    state[(180L).toInt()] = (mask8(((((mix15 xor 120L) - (((((((((shrGo((mix128 xor 120L), 1L) and shrGo((mix7 xor 120L), 2L)) or ((mix129 xor 120L) and (255L xor shrGo((mix7 xor 120L), 2L)))) and 1L) or ((mix129 xor 120L) and 2L)) or (shrGo((mix128 xor 120L), 1L) and 68L)) or ((((mix129 xor 120L) and shrGo((mix7 xor 120L), 2L)) or (shrGo((mix128 xor 120L), 1L) and (255L xor shrGo((mix7 xor 120L), 2L)))) and 8L)) or ((shrGo((mix128 xor 120L), 1L) and shrGo(((mix7 xor 120L) and 32L), 1L)) and 16L)) or ((shrGo((mix128 xor 120L), 1L) and shrGo(((mix7 xor 120L) and 128L), 2L)) and 32L)) or (((mix129 xor 120L) and (255L xor shlGo(((mix7 xor 120L) and 2L), 6L))) and 128L))) and 255L) xor 120L))).toInt()
    state[(200L).toInt()] = (mask8(((((state[(200L).toInt()].toLong()) xor (wrapperPow2((mix261 xor 120L)) and 16L)) xor (((mix263 xor 120L) * 121L) and 237L)) and 255L))).toInt()
    state[(222L).toInt()] = (mask8((wrapperVTables[(2L).toInt()][((((state[(187L).toInt()].toLong()) and 43L) xor 40L)).toInt()].toLong()))).toInt()
    state[(234L).toInt()] = (mask8(((((state[(234L).toInt()].toLong()) xor mix188) xor 120L) and 255L))).toInt()
    state[(238L).toInt()] = (mask8(((wrapperPow3(wrapperRotl8I64((mix163 xor 120L), 6L)) and 255L) xor 120L))).toInt()
    state[(248L).toInt()] = (mask8(49L)).toInt()
    seed[(0L).toInt()] = (mask8(((((wrapperPow3((mix121 xor 135L)) and 255L) xor 84L) + 123L) and 255L))).toInt()
    seed[(1L).toInt()] = (mask8((((((mix43 and (((mix44 xor 120L) * (mix45 xor 120L)) and 255L)) and 142L) xor (mix43 and 140L)) xor ((((mix44 xor 120L) * (mix45 xor 120L)) and 255L) and 244L)) xor 26L))).toInt()
    table_a[(0L).toInt()] = (mask8(((mix45 and 55L) xor 2L))).toInt()
    table_a[(4L).toInt()] = (mask8(173L)).toInt()
    table_a[(5L).toInt()] = (mask8(((((255L * (mix3 xor 120L)) + 37L) and 255L) xor 7L))).toInt()
    table_a[(10L).toInt()] = (mask8(mix146)).toInt()
    table_a[(20L).toInt()] = (mask8((((((mix12 xor 120L) - (mix8 xor 120L)) + 127L) and 255L) xor 211L))).toInt()
    table_a[(21L).toInt()] = (mask8((((mix61 and 66L) xor ((103L * (mix62 xor 120L)) and 177L)) xor 56L))).toInt()
    table_a[(26L).toInt()] = (mask8(mix260)).toInt()
    table_a[(27L).toInt()] = (mask8((shlGo((mix187 and 72L), 1L) xor 131L))).toInt()
    table_a[(30L).toInt()] = (mask8((((25L * wrapperPow3((mix24 xor 120L))) and 255L) xor 18L))).toInt()
    table_a[(31L).toInt()] = (mask8(mix234)).toInt()
    table_a[(36L).toInt()] = (mask8((mix148 xor 255L))).toInt()
    table_a[(45L).toInt()] = (mask8(mix138)).toInt()
    table_a[(62L).toInt()] = (mask8(mix148)).toInt()
    seed[(2L).toInt()] = (mask8((((mix2 and 1L) or (mix198 and 2L)) or ((((mix198 and 196L) or ((mix193 xor 12L) and 60L)) xor 252L) and 252L)))).toInt()
    seed[(3L).toInt()] = (mask8(((mix13 and 174L) xor 40L))).toInt()
    seed[(4L).toInt()] = (mask8((shrGo((mix13 and 254L), 1L) xor 107L))).toInt()
    seed[(5L).toInt()] = (mask8((wrapperVTables[(2L).toInt()][(((mix158 and 9L) xor 10L)).toInt()].toLong()))).toInt()
    seed[(6L).toInt()] = (mask8(242L)).toInt()
    seed[(7L).toInt()] = (mask8(28L)).toInt()
    seed[(8L).toInt()] = (mask8(113L)).toInt()
    seed[(9L).toInt()] = (mask8(((44L + shlGo(mix142, 1L)) and 110L))).toInt()
    seed[(10L).toInt()] = (mask8((((1L - (mix141 or (mix140 and 4L))) and 7L) or (((mix142 + 22L) and 248L) xor 176L)))).toInt()
    seed[(11L).toInt()] = (mask8((((shrGo((mix7 and 164L), 2L) xor shrGo((mix7 and 32L), 1L)) xor shlGo((mix7 and 2L), 6L)) xor 205L))).toInt()
    table_b[(18L).toInt()] = (mask8(((mix119 and 255L) xor 120L))).toInt()
    table_b[(21L).toInt()] = (mask8(mix186)).toInt()
    table_b[(25L).toInt()] = (mask8(((((((((mix104 xor 120L) + 137L) and 255L) xor 1L) + (((12L + ((mix14 xor 120L) and 244L)) and 255L) xor 124L)) + 132L) and 255L) xor 6L))).toInt()
    table_b[(26L).toInt()] = (mask8(mix90)).toInt()
    table_b[(31L).toInt()] = (mask8((((wrapperRotl8I64(mix208, (4L - (mix5 and 3L))) + 246L) and 255L) xor 7L))).toInt()
    table_b[(53L).toInt()] = (mask8(mix157)).toInt()
    table_b[(58L).toInt()] = (mask8(((shrGo((mix4 and 254L), 1L) xor ((((253L * (mix18 xor 120L)) + 127L) and 255L) xor 23L)) xor 77L))).toInt()
    table_b[(60L).toInt()] = (mask8(mix78)).toInt()
    seed[(12L).toInt()] = (mask8(138L)).toInt()
    seed[(13L).toInt()] = (mask8(168L)).toInt()
    seed[(14L).toInt()] = (mask8(3L)).toInt()
    seed[(15L).toInt()] = (mask8(shlGo((mix240 and 126L), 1L))).toInt()
    seed[(16L).toInt()] = (mask8(((shrGo((mix163 and 4L), 2L) and mix239) or ((mix240 and 254L) xor 126L)))).toInt()
    seed[(17L).toInt()] = (mask8(((((mix32 and 2L) + ((wrapperFloorDiv((mix29 xor 120L), 5L) + 232L) and 255L)) + 33L) and 255L))).toInt()
    seed[(18L).toInt()] = (mask8((((mix214 xor 120L) + 140L) and 255L))).toInt()
    seed[(19L).toInt()] = (mask8((shlGo((mix238 and 72L), 1L) xor 144L))).toInt()
    seed[(20L).toInt()] = (mask8((((((91L * (mix235 xor 120L)) and 51L) xor 32L) xor (mix238 and 72L)) xor 32L))).toInt()
    seed[(21L).toInt()] = (mask8(mix190)).toInt()
    seed[(22L).toInt()] = (mask8((((((mix189 and mix204) and 16L) xor (mix189 and 245L)) xor (mix204 and 10L)) xor 78L))).toInt()
    seed[(23L).toInt()] = (mask8((mix189 xor 117L))).toInt()
    seed[(24L).toInt()] = (mask8(shlGo((((mix198 and 68L) or ((mix193 xor 12L) and 60L)) and 124L), 1L))).toInt()
    seed[(25L).toInt()] = (mask8(shlGo((((49L xor (mix204 and 10L)) xor (mix189 and 49L)) xor ((mix189 and mix204) and 16L)), 1L))).toInt()
    return WrapperVMixResult(state, table_a, table_b, seed)
}

internal fun wrapperMixSecond(stateIn: IntArray): WrapperVMixResult {
    val state = stateIn.copyOf()
    val table_a = wrapperMixSecondTableAInit.copyOf()
    val table_b = wrapperTableOutput.copyOf()
    val seed = IntArray(26)
// extracted lines 411..649
    var mix0: Long = (state[(6L).toInt()].toLong())
    var mix1: Long = (state[(29L).toInt()].toLong())
    var mix2: Long = (state[(32L).toInt()].toLong())
    var mix3: Long = (state[(61L).toInt()].toLong())
    var mix4: Long = (state[(63L).toInt()].toLong())
    var mix5: Long = (state[(71L).toInt()].toLong())
    var mix6: Long = (state[(88L).toInt()].toLong())
    var mix7: Long = (state[(102L).toInt()].toLong())
    var mix8: Long = (state[(111L).toInt()].toLong())
    var mix9: Long = (state[(125L).toInt()].toLong())
    var mix10: Long = (state[(142L).toInt()].toLong())
    var mix11: Long = (state[(173L).toInt()].toLong())
    var mix12: Long = (state[(226L).toInt()].toLong())
    var mix13: Long = (state[(248L).toInt()].toLong())
    var mix15: Long = (wrapperVTables[(3L).toInt()][(((((wrapperVTables[(3L).toInt()][((((state[(250L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong()) and 63L) + 50L) and 63L)).toInt()].toLong())
    var mix18: Long = ((((((state[(249L).toInt()].toLong()) + 178L) and 255L) and 240L) or 1L) xor 117L)
    var mix21: Long = (state[(103L).toInt()].toLong())
    var mix23: Long = (((wrapperVTables[(3L).toInt()][((((state[(168L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong()) + 178L) and 255L)
    var mix25: Long = (wrapperVTables[(3L).toInt()][((((state[(38L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong())
    var mix30: Long = ((((((0L - shrGo((mix23 and 254L), 1L)) and 255L) + mix25) + 50L) and 255L) xor 49L)
    var mix31: Long = ((((((mix21 + 178L) and 255L) xor mix30) xor 78L) + 78L) and 255L)
    var mix32: Long = (state[(46L).toInt()].toLong())
    var mix34: Long = wrapperFloorDiv((((wrapperVTables[(4L).toInt()][(((mix32 + 50L) and 63L)).toInt()].toLong()) + 178L) and 255L), 5L)
    var mix40: Long = (state[(154L).toInt()].toLong())
    var mix42: Long = (((wrapperVTables[(3L).toInt()][(((13L - (state[(251L).toInt()].toLong())) and 63L)).toInt()].toLong()) + 178L) and 255L)
    var mix43: Long = (wrapperVTables[(5L).toInt()][((((state[(114L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong())
    var mix44: Long = (wrapperVTables[(3L).toInt()][((((state[(108L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong())
    var mix46: Long = (wrapperVTables[(5L).toInt()][((((mix43 and 63L) + 50L) and 63L)).toInt()].toLong())
    var mix61: Long = (181L + (((mix44 + 178L) and (mix46 + 178L)) and 16L))
    var mix62: Long = (wrapperVTables[(5L).toInt()][((((state[(153L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong())
    var mix64: Long = (state[(151L).toInt()].toLong())
    var mix65: Long = (wrapperVTables[(3L).toInt()][(((mix64 + 50L) and 63L)).toInt()].toLong())
    var mix75: Long = ((((((mix62 + 178L) and 255L) and ((mix65 + 178L) and 255L)) and 31L) xor (((mix62 + 178L) and 255L) and 3L)) xor (((mix65 + 178L) and 255L) and 3L))
    var mix76: Long = ((((mix62 and mix65) and 1L) xor (mix62 and 1L)) xor (mix65 and 1L))
    var mix77: Long = (((77L - (state[(124L).toInt()].toLong())) and 255L) or (((((mix76 and 1L) xor 7L) or ((mix75 and 16L) xor 32L)) and 63L) xor 192L))
    var mix78: Long = (wrapperVTables[(3L).toInt()][(((mix3 + 50L) and 63L)).toInt()].toLong())
    var mix90: Long = (state[(164L).toInt()].toLong())
    val T4 = wrapperVTables[(4L).toInt()].copyOf()
    T4[(8L).toInt()] = (mask8(9L)).toInt()
    T4[(28L).toInt()] = (mask8(mix61)).toInt()
    T4[(61L).toInt()] = (mask8(238L)).toInt()
    var mix91: Long = (T4[(((mix90 + 50L) and 63L)).toInt()].toLong())
    var mix93: Long = (state[(214L).toInt()].toLong())
    var mix97: Long = (((mix8 + 50L) and 93L) xor 172L)
    var mix98: Long = (((((((mix62 + 178L) and 255L) and ((mix65 + 178L) and 255L)) and 17L) xor (((mix62 + 178L) and 255L) and 1L)) xor (((mix65 + 178L) and 255L) and 1L)) xor 24L)
    var mix100: Long = (((wrapperVTables[(3L).toInt()][(mix98).toInt()].toLong()) + 406L) and 255L)
    var mix101: Long = (wrapperVTables[(3L).toInt()][((((state[(75L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong())
    val T5 = wrapperVTables[(5L).toInt()].copyOf()
    T5[(49L).toInt()] = (mask8(((mix77 + 140L) and 255L))).toInt()
    var mix102: Long = (T5[((((state[(70L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong())
    var mix107: Long = (T5[((((state[(7L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong())
    var mix113: Long = ((((shrGo(((((mix102 + 178L) and 255L) and 173L) or 66L), ((mix107 + 2L) and 3L)) xor shlGo(((((mix102 + 178L) and 255L) and 173L) or 66L), ((8L - ((mix107 + 2L) and 3L)) and 7L))) and 255L) + 20L) and 255L)
    var mix114: Long = (wrapperVTables[(3L).toInt()][(((mix8 + 50L) and 63L)).toInt()].toLong())
    var mix121: Long = (((43L + (((mix114 + 178L) and 255L) and 107L)) and 255L) xor 127L)
    var mix122: Long = (T5[((((state[(202L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong())
    var mix125: Long = ((((((mix122 + 178L) and 255L) and 73L) xor shlGo((((mix122 + 178L) and 255L) and 73L), 1L)) xor shlGo((((mix122 + 178L) and 255L) and 1L), 2L)) xor 180L)
    T4[(4L).toInt()] = (mask8(mix101)).toInt()
    T4[(11L).toInt()] = (mask8(mix125)).toInt()
    T4[(16L).toInt()] = (mask8(mix100)).toInt()
    T4[(21L).toInt()] = (mask8(mix7)).toInt()
    T4[(35L).toInt()] = (mask8(mix121)).toInt()
    T4[(40L).toInt()] = (mask8(mix113)).toInt()
    var mix126: Long = (T4[((((state[(83L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong())
    var mix130: Long = (((((mix126 + 178L) and 255L) and 85L) xor shlGo((((mix126 + 178L) and 255L) and 80L), 1L)) xor 167L)
    T5[(51L).toInt()] = (mask8(mix130)).toInt()
    var mix131: Long = (T5[((((state[(188L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong())
    var mix132: Long = (state[(131L).toInt()].toLong())
    var mix136: Long = ((34L + shrGo((((mix132 + 178L) and 255L) and 196L), 1L)) and 255L)
    T4[(12L).toInt()] = (mask8(((mix131 + 108L) and 255L))).toInt()
    var mix137: Long = (T4[((((state[(243L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong())
    var mix146: Long = ((wrapperCond(((wrapperFloorDiv(((mix137 + 178L) and 255L), 3L) and 7L) != 0L), wrapperRotl8I64(136L, (wrapperFloorDiv(((mix137 + 178L) and 255L), 3L) and 7L)), 0L) + 78L) and 255L)
    var mix148: Long = (T4[((((state[(23L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong())
    val T4_1 = wrapperVTables[(4L).toInt()].copyOf()
    T4_1[(4L).toInt()] = (mask8(mix101)).toInt()
    T4_1[(8L).toInt()] = (mask8(9L)).toInt()
    T4_1[(11L).toInt()] = (mask8(mix125)).toInt()
    T4_1[(16L).toInt()] = (mask8(mix100)).toInt()
    T4_1[(28L).toInt()] = (mask8(mix61)).toInt()
    T4_1[(35L).toInt()] = (mask8(mix121)).toInt()
    T4_1[(40L).toInt()] = (mask8(mix113)).toInt()
    T4_1[(61L).toInt()] = (mask8(238L)).toInt()
    var mix149: Long = (T4_1[(((mix90 + 50L) and 63L)).toInt()].toLong())
    val T5_1 = wrapperVTables[(5L).toInt()].copyOf()
    T5_1[(49L).toInt()] = (mask8(((mix77 + 140L) and 255L))).toInt()
    var mix150: Long = (T5_1[((((state[(101L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong())
    var mix160: Long = (wrapperVTables[(3L).toInt()][(((((((((mix149 + 178L) and 255L) or shrGo(((mix150 + 178L) and 255L), 1L)) and 59L) xor 27L) or (((((mix149 + 178L) and 255L) and shrGo(((mix150 + 178L) and 255L), 1L)) and 4L) xor 4L)) - 10L) and 63L)).toInt()].toLong())
    var mix161: Long = ((((146L * mix160) + 2L) and 255L) xor 30L)
    var mix163: Long = (((mix161 and 158L) + 70L) and 255L)
    var mix164: Long = ((mix31 + 50L) and 63L)
    var mix166: Long = ((wrapperVTables[(3L).toInt()][(mix164).toInt()].toLong()) or shlGo((shrU64Go(9337954370526626438uL, mix164) and 1L), 8L))
    var mix167: Long = (state[(115L).toInt()].toLong())
    T5[(6L).toInt()] = (mask8(mix146)).toInt()
    var mix177: Long = (T5[(((mix64 + 50L) and 63L)).toInt()].toLong())
    var mix178: Long = ((((((-((mix177 + 178L) and 255L)) + 127L) and 255L) xor 59L) + 78L) and 255L)
    var mix180: Long = ((((127L * wrapperPow2(mix11)) + (28L * mix11)) + 211L) and 255L)
    var mix181: Long = (state[(119L).toInt()].toLong())
    var mix183: Long = (((wrapperVTables[(3L).toInt()][((((state[(0L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong()) + 178L) and 255L)
    var mix189: Long = (((mix9 + 50L) and 167L) xor 227L)
    var mix190: Long = ((((((-((mix189 + 178L) and 255L)) + 177L) and 255L) xor 33L) + 78L) and 255L)
    T5[(15L).toInt()] = (mask8(mix178)).toInt()
    var mix191: Long = (T5[((((state[(67L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong())
    var mix194: Long = ((86L + shlGo((((mix191 + 178L) and 255L) and 69L), 1L)) and 255L)
    var mix196: Long = (((wrapperVTables[(3L).toInt()][((mix194 and 62L)).toInt()].toLong()) + 178L) and 255L)
    var mix198: Long = (((((mix113 + 178L) and 255L) xor mix196) + 78L) and 255L)
    var mix199: Long = wrapperM199(mix166, mix167)
    val T6 = wrapperVTables[(6L).toInt()].copyOf()
    T6[(4L).toInt()] = (mask8(mix101)).toInt()
    T6[(11L).toInt()] = (mask8(mix125)).toInt()
    T6[(12L).toInt()] = (mask8(((mix131 + 108L) and 255L))).toInt()
    T6[(15L).toInt()] = (mask8(mix180)).toInt()
    T6[(16L).toInt()] = (mask8(mix100)).toInt()
    T6[(21L).toInt()] = (mask8(mix7)).toInt()
    T6[(28L).toInt()] = (mask8(mix61)).toInt()
    T6[(35L).toInt()] = (mask8(mix121)).toInt()
    T6[(40L).toInt()] = (mask8(mix198)).toInt()
    T6[(46L).toInt()] = (mask8(mix190)).toInt()
    T6[(57L).toInt()] = (mask8(mix199)).toInt()
    T6[(59L).toInt()] = (mask8(mix163)).toInt()
    var mix200: Long = (T6[((((38L + ((0L - mix136) and 255L)) and 255L) and 38L)).toInt()].toLong())
    var mix207: Long = (wrapperVTables[(3L).toInt()][((((state[(51L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong())
    var mix215: Long = (((151L - wrapperPow2(((mix11 + 178L) and 255L))) + (wrapperFloorDiv(((mix44 + 178L) and 255L), 3L) and ((((mix3 + 178L) and 255L) and 25L) or (((mix207 + 178L) and 255L) and 102L)))) and 255L)
    val T7 = wrapperVTables[(7L).toInt()].copyOf()
    T7[(4L).toInt()] = (mask8(mix101)).toInt()
    T7[(11L).toInt()] = (mask8(mix125)).toInt()
    T7[(12L).toInt()] = (mask8(((mix131 + 108L) and 255L))).toInt()
    T7[(15L).toInt()] = (mask8(mix215)).toInt()
    T7[(16L).toInt()] = (mask8(mix100)).toInt()
    T7[(21L).toInt()] = (mask8(mix7)).toInt()
    T7[(28L).toInt()] = (mask8(mix61)).toInt()
    T7[(29L).toInt()] = (mask8(((shlGo((mix200 and 127L), 1L) + 137L) and 255L))).toInt()
    T7[(35L).toInt()] = (mask8(mix121)).toInt()
    T7[(40L).toInt()] = (mask8(mix198)).toInt()
    T7[(46L).toInt()] = (mask8(mix190)).toInt()
    T7[(57L).toInt()] = (mask8(mix199)).toInt()
    T7[(59L).toInt()] = (mask8(mix163)).toInt()
    var mix216: Long = (T7[((((state[(45L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong())
    val T8 = wrapperVTables[(8L).toInt()].copyOf()
    T8[(4L).toInt()] = (mask8(mix101)).toInt()
    T8[(11L).toInt()] = (mask8(mix125)).toInt()
    T8[(12L).toInt()] = (mask8(((mix131 + 108L) and 255L))).toInt()
    T8[(15L).toInt()] = (mask8(mix215)).toInt()
    T8[(16L).toInt()] = (mask8(mix100)).toInt()
    T8[(21L).toInt()] = (mask8(mix7)).toInt()
    T8[(28L).toInt()] = (mask8(mix61)).toInt()
    T8[(29L).toInt()] = (mask8(((shlGo((mix200 and 127L), 1L) + 137L) and 255L))).toInt()
    T8[(35L).toInt()] = (mask8(mix121)).toInt()
    T8[(40L).toInt()] = (mask8(mix198)).toInt()
    T8[(46L).toInt()] = (mask8(mix190)).toInt()
    T8[(57L).toInt()] = (mask8(mix199)).toInt()
    T8[(59L).toInt()] = (mask8(mix163)).toInt()
    var mix217: Long = (T8[(((mix32 + 50L) and 63L)).toInt()].toLong())
    var mix221: Long = (((((mix216 + 153L) and 255L) * shrGo(((mix217 + 178L) and 255L), 1L)) + 78L) and 255L)
    val T9 = wrapperVTables[(9L).toInt()].copyOf()
    T9[(4L).toInt()] = (mask8(mix101)).toInt()
    T9[(5L).toInt()] = (mask8(mix221)).toInt()
    T9[(11L).toInt()] = (mask8(mix125)).toInt()
    T9[(12L).toInt()] = (mask8(((mix131 + 108L) and 255L))).toInt()
    T9[(15L).toInt()] = (mask8(mix215)).toInt()
    T9[(16L).toInt()] = (mask8(mix100)).toInt()
    T9[(21L).toInt()] = (mask8(mix7)).toInt()
    T9[(28L).toInt()] = (mask8(mix61)).toInt()
    T9[(29L).toInt()] = (mask8(((shlGo((mix200 and 127L), 1L) + 137L) and 255L))).toInt()
    T9[(35L).toInt()] = (mask8(mix121)).toInt()
    T9[(40L).toInt()] = (mask8(mix198)).toInt()
    T9[(46L).toInt()] = (mask8(mix190)).toInt()
    T9[(57L).toInt()] = (mask8(mix199)).toInt()
    T9[(59L).toInt()] = (mask8(mix163)).toInt()
    var mix226: Long = (T9[((((state[(193L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong())
    var mix236: Long = (((((103L - mix226) and 255L) or ((mix198 + 2L) and 6L)) and 126L) xor 60L)
    var mix237: Long = (T5[((((state[(97L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong())
    var mix241: Long = ((((wrapperVTables[(3L).toInt()][((((state[(100L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong()) and 7L) + 2L) and 7L)
    var mix250: Long = (((16L - ((mix13 and ((shrGo(((mix1 + 178L) and 255L), mix241) xor shlGo(((mix1 + 178L) and 255L), ((8L - mix241) and 7L))) and 255L)) and 1L)) - (((shrGo(((mix1 + 178L) and 255L), mix241) xor shlGo(((mix1 + 178L) and 255L), ((8L - mix241) and 7L))) and 255L) and 104L)) and 255L)
    T5[(50L).toInt()] = (mask8(mix250)).toInt()
    T5[(59L).toInt()] = (mask8(mix2)).toInt()
    var mix251: Long = (T5[((((state[(35L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong())
    var mix253: Long = (T5[((((state[(237L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong())
    var mix258: Long = (((((((mix251 + 178L) and 255L) and ((mix253 + 178L) and 255L)) and 153L) xor (((mix251 + 178L) and 255L) and 24L)) xor (((mix253 + 178L) and 255L) and 30L)) xor 96L)
    var mix268: Long = (((wrapperVTables[(3L).toInt()][((((state[(229L).toInt()].toLong()) + 50L) and 63L)).toInt()].toLong()) + 178L) and 255L)
    T5[(8L).toInt()] = (mask8(184L)).toInt()
    var mix293: Long = (T5[((((mix13 + 178L) and 17L) or 10L)).toInt()].toLong())
    var mix295: Long = shrGo((((state[(27L).toInt()].toLong()) + 18L) and 255L), 4L)
    state[(3L).toInt()] = (mask8((((((state[(3L).toInt()].toLong()) + 205L) + ((3L - ((mix78 + 178L) and 255L)) and 3L)) + (((213L * ((mix78 + 178L) and 255L)) and 16L) xor 16L)) and 255L))).toInt()
    state[(17L).toInt()] = (mask8(((((state[(17L).toInt()].toLong()) + 178L) + (state[(148L).toInt()].toLong())) and 255L))).toInt()
    state[(34L).toInt()] = (mask8(mix43)).toInt()
    state[(61L).toInt()] = (mask8((((((mix3 + 178L) and 255L) xor mix258) + 78L) and 255L))).toInt()
    state[(73L).toInt()] = (mask8(((78L - (4L * wrapperFloorDiv(((mix237 + 178L) and 255L), 3L))) and 255L))).toInt()
    state[(103L).toInt()] = (mask8(mix31)).toInt()
    state[(107L).toInt()] = (mask8((((((state[(107L).toInt()].toLong()) + 192L) - (((mix5 + 178L) and 255L) and 13L)) - (((mix91 + 178L) and 255L) and 34L)) and 255L))).toInt()
    state[(119L).toInt()] = (mask8((((((mix181 + 178L) and 255L) xor mix183) + 78L) and 255L))).toInt()
    state[(142L).toInt()] = (mask8(((((255L - ((mix10 + 178L) and 255L)) xor 8L) + 78L) and 255L))).toInt()
    state[(147L).toInt()] = (mask8(102L)).toInt()
    state[(154L).toInt()] = (mask8((((((mix40 + 178L) and 255L) xor mix42) + 78L) and 255L))).toInt()
    state[(171L).toInt()] = (mask8(240L)).toInt()
    state[(176L).toInt()] = (mask8(((((state[(176L).toInt()].toLong()) + 172L) - (((mix148 + 178L) and 255L) and 40L)) and 255L))).toInt()
    state[(214L).toInt()] = (mask8(((((((mix93 + 178L) and 255L) xor mix97) xor 14L) + 78L) and 255L))).toInt()
    state[(233L).toInt()] = (mask8(((((state[(233L).toInt()].toLong()) + (((mix15 + 178L) and 255L) and 191L)) + ((255L xor mix18) and 64L)) and 255L))).toInt()
    state[(242L).toInt()] = (mask8(123L)).toInt()
    seed[(0L).toInt()] = (mask8((((shrGo(169L, ((mix34 + 176L) and 7L)) xor shlGo(169L, ((8L - ((mix34 + 176L) and 7L)) and 7L))) and 255L) xor 122L))).toInt()
    table_a[(6L).toInt()] = (mask8(mix146)).toInt()
    table_a[(15L).toInt()] = (mask8(mix178)).toInt()
    table_a[(49L).toInt()] = (mask8(((mix77 + 140L) and 255L))).toInt()
    table_a[(50L).toInt()] = (mask8(mix250)).toInt()
    table_a[(51L).toInt()] = (mask8((((((mix126 + 178L) and 255L) and 85L) xor shlGo((((mix126 + 178L) and 255L) and 80L), 1L)) xor 167L))).toInt()
    table_a[(52L).toInt()] = (mask8((((122L - (((mix293 - mix6) and 255L) and 125L)) + ((mix4 and 2L) or (((mix4 + 178L) and 128L) xor 128L))) and 255L))).toInt()
    table_a[(59L).toInt()] = (mask8(mix2)).toInt()
    table_b[(4L).toInt()] = (mask8(mix101)).toInt()
    table_b[(5L).toInt()] = (mask8(mix221)).toInt()
    table_b[(6L).toInt()] = (mask8((intArrayOf(39, 215, 73, 249, 231, 57, 23, 9)[(((mix34 + 178L) and 7L)).toInt()].toLong()))).toInt()
    table_b[(8L).toInt()] = (mask8(9L)).toInt()
    table_b[(11L).toInt()] = (mask8(((((((mix122 + 178L) and 255L) and 73L) xor shlGo((((mix122 + 178L) and 255L) and 73L), 1L)) xor shlGo((((mix122 + 178L) and 255L) and 1L), 2L)) xor 180L))).toInt()
    table_b[(12L).toInt()] = (mask8(((mix131 + 108L) and 255L))).toInt()
    table_b[(15L).toInt()] = (mask8(mix215)).toInt()
    table_b[(16L).toInt()] = (mask8(mix100)).toInt()
    table_b[(17L).toInt()] = (mask8(214L)).toInt()
    table_b[(21L).toInt()] = (mask8(mix7)).toInt()
    table_b[(28L).toInt()] = (mask8(mix61)).toInt()
    table_b[(29L).toInt()] = (mask8(((137L + shlGo((mix200 and 127L), 1L)) and 255L))).toInt()
    table_b[(35L).toInt()] = (mask8((((43L + (((mix114 + 178L) and 255L) and 107L)) and 255L) xor 127L))).toInt()
    table_b[(36L).toInt()] = (mask8(((((mix236 and 120L) xor 238L) + 78L) and 255L))).toInt()
    table_b[(39L).toInt()] = (mask8(((((((-((mix268 + 178L) and 255L)) + 177L) and 255L) xor 38L) + 78L) and 255L))).toInt()
    table_b[(40L).toInt()] = (mask8(mix198)).toInt()
    table_b[(41L).toInt()] = (mask8(205L)).toInt()
    table_b[(43L).toInt()] = (mask8((shlGo((mix295 and 1L), 4L) xor 14L))).toInt()
    table_b[(46L).toInt()] = (mask8(mix190)).toInt()
    table_b[(57L).toInt()] = (mask8(mix199)).toInt()
    table_b[(58L).toInt()] = (mask8(25L)).toInt()
    table_b[(59L).toInt()] = (mask8(mix163)).toInt()
    table_b[(61L).toInt()] = (mask8(238L)).toInt()
    seed[(15L).toInt()] = (mask8((shlGo(wrapperPow3((((((seed[(0L).toInt()].toLong()) xor 32L) + 206L) - mix0) and 255L)), 1L) and 247L))).toInt()
    seed[(16L).toInt()] = (mask8((((255L - wrapperPow3((((((seed[(0L).toInt()].toLong()) xor 32L) + 206L) - mix0) and 255L))) and 255L) xor 4L))).toInt()
    seed[(17L).toInt()] = (mask8(((251L + (((mix13 + 178L) and 255L) and 81L)) and 255L))).toInt()
    seed[(18L).toInt()] = (mask8(mix236)).toInt()
    seed[(19L).toInt()] = (mask8(((86L + shlGo((((mix191 + 178L) and 255L) and 69L), 1L)) and 255L))).toInt()
    seed[(20L).toInt()] = (mask8(((((2L * mix12) + 4L) and 34L) xor 96L))).toInt()
    seed[(21L).toInt()] = (mask8((((mix12 + 2L) and 27L) xor 197L))).toInt()
    seed[(22L).toInt()] = (mask8((((((((mix62 + 178L) and 255L) and ((mix65 + 178L) and 255L)) and 17L) xor (((mix62 + 178L) and 255L) and 1L)) xor (((mix65 + 178L) and 255L) and 1L)) xor 24L))).toInt()
    seed[(23L).toInt()] = (mask8(50L)).toInt()
    seed[(24L).toInt()] = (mask8(230L)).toInt()
    seed[(25L).toInt()] = (mask8(((34L + shrGo((((mix132 + 178L) and 255L) and 196L), 1L)) and 255L))).toInt()
    return WrapperVMixResult(state, table_a, table_b, seed)
}

internal fun wrapperSeedWork(seed: IntArray, out: IntArray) {
    wrapperSeedWorkPrefix.copyInto(out, 0, 0, 32)
// extracted lines 655..672
    out[(1L).toInt()] = (mask8((((seed[(18L).toInt()].toLong()) + 131L) and 255L))).toInt()
    out[(4L).toInt()] = (mask8((((seed[(23L).toInt()].toLong()) + 131L) and 255L))).toInt()
    out[(5L).toInt()] = (mask8(((((seed[(14L).toInt()].toLong()) xor 17L) + 131L) and 255L))).toInt()
    out[(6L).toInt()] = (mask8(((((-1L) * ((seed[(21L).toInt()].toLong()) xor 7L)) + 2L) and 255L))).toInt()
    out[(7L).toInt()] = (mask8((((seed[(17L).toInt()].toLong()) + 131L) and 255L))).toInt()
    out[(8L).toInt()] = (mask8((((((seed[(15L).toInt()].toLong()) + 130L) + (seed[(16L).toInt()].toLong())) + 131L) and 255L))).toInt()
    out[(9L).toInt()] = (mask8(((((-1L) * (seed[(6L).toInt()].toLong())) + 227L) and 255L))).toInt()
    out[(12L).toInt()] = (mask8((((seed[(5L).toInt()].toLong()) + 131L) and 255L))).toInt()
    out[(15L).toInt()] = (mask8(((((seed[(8L).toInt()].toLong()) + 131L) + (((seed[(7L).toInt()].toLong()) and 126L) xor 129L)) and 255L))).toInt()
    out[(18L).toInt()] = (mask8(((((((seed[(0L).toInt()].toLong()) + 5L) and 255L) xor 84L) + 188L) and 255L))).toInt()
    out[(19L).toInt()] = (mask8((((((((seed[(9L).toInt()].toLong()) + 69L) + (seed[(10L).toInt()].toLong())) + 131L) + ((0L - (seed[(2L).toInt()].toLong())) and 255L)) + ((0L - (seed[(24L).toInt()].toLong())) and 255L)) and 255L))).toInt()
    out[(20L).toInt()] = (mask8((((((seed[(19L).toInt()].toLong()) + 56L) + (seed[(20L).toInt()].toLong())) + 131L) and 255L))).toInt()
    out[(21L).toInt()] = (mask8((((seed[(12L).toInt()].toLong()) + 131L) and 255L))).toInt()
    out[(23L).toInt()] = (mask8(((((-1L) * ((seed[(13L).toInt()].toLong()) xor 52L)) + 130L) and 255L))).toInt()
    out[(25L).toInt()] = (mask8(((((-1L) * ((seed[(11L).toInt()].toLong()) xor 25L)) + 2L) and 255L))).toInt()
    out[(29L).toInt()] = (mask8((((((seed[(3L).toInt()].toLong()) + 190L) + (seed[(4L).toInt()].toLong())) + 131L) and 255L))).toInt()
    out[(30L).toInt()] = (mask8((((324L + ((0L - (seed[(22L).toInt()].toLong())) and 255L)) + ((0L - (seed[(25L).toInt()].toLong())) and 255L)) and 255L))).toInt()
    out[(31L).toInt()] = (mask8(((((-1L) * ((seed[(1L).toInt()].toLong()) xor 25L)) + 2L) and 255L))).toInt()
}

internal fun wrapperSeedOutput(seed: IntArray, out: IntArray) {
    wrapperSeedOutputPrefix.copyInto(out, 0, 0, 20)
// extracted lines 677..683
    out[(0L).toInt()] = (mask8((((((((((seed[(15L).toInt()].toLong()) + 249L) + (seed[(16L).toInt()].toLong())) + (seed[(23L).toInt()].toLong())) + (seed[(24L).toInt()].toLong())) + 197L) and 255L) + 134L) and 255L))).toInt()
    out[(2L).toInt()] = (mask8(((((seed[(0L).toInt()].toLong()) xor 32L) + 179L) and 255L))).toInt()
    out[(5L).toInt()] = (mask8((((seed[(17L).toInt()].toLong()) + 132L) and 255L))).toInt()
    out[(8L).toInt()] = (mask8(((((((107L - (seed[(25L).toInt()].toLong())) and 255L) + 239L) + ((0L - (seed[(20L).toInt()].toLong())) and 255L)) + ((0L - (seed[(21L).toInt()].toLong())) and 255L)) and 255L))).toInt()
    out[(9L).toInt()] = (mask8((((seed[(19L).toInt()].toLong()) + 239L) and 255L))).toInt()
    out[(10L).toInt()] = (mask8(((((-1L) * ((seed[(18L).toInt()].toLong()) xor 20L)) + 254L) and 255L))).toInt()
    out[(11L).toInt()] = (mask8((((seed[(22L).toInt()].toLong()) + 45L) and 255L))).toInt()
}

internal fun wrapperTailWork(buf: IntArray, blockD0: IntArray, block80: IntArray, expanded: IntArray): IntArray {
    val n = buf.size
    val out = IntArray(n) { (buf[it] + 0xb2) and 0xFF }
    for (src in arrayOf(block80, blockD0, expanded)) {
        for (i in src.indices) {
            out[i % n] = (out[i % n] xor (src[i] xor 0x78)) and 0xFF
        }
    }
    for (i in 0 until 256) {
        val a = out[(i % n + n - 7 % n) % n]
        val b = out[(i % n + n - 37 % n) % n]
        val c = out[(i % n + n - 177 % n) % n]
        out[i % n] = (out[i % n] xor wrapperRotl8(a, 1) xor wrapperRotl8(b, 6) xor wrapperRotl8(c, 5)) and 0xFF
    }
    for (i in out.indices) out[i] = (out[i] + 0x4e) and 0xFF
    return out
}

internal fun wrapperTailOutput(buf: IntArray, blockD0: IntArray, block80: IntArray, expanded: IntArray): IntArray {
    val n = buf.size
    val out = buf.copyOf()
    for (src in arrayOf(blockD0, block80, expanded)) {
        for (i in src.indices) {
            out[i % n] = (out[i % n] xor ((src[i] + 0xb2) and 0xFF)) and 0xFF
        }
    }
    for (i in 0 until 256) {
        val a = out[((i - 7).toUInt() % n.toUInt()).toInt()]
        val b = out[((i - 37).toUInt() % n.toUInt()).toInt()]
        val c = out[((i - 177).toUInt() % n.toUInt()).toInt()]
        out[i % n] = (out[i % n] xor wrapperRotl8(a, 1) xor wrapperRotl8(b, 6) xor wrapperRotl8(c, 5)) and 0xFF
    }
    return out
}

internal fun wrapperVFromAID(aid: String): ByteArray {
    require(aid.length == 16 && aid.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
        "aid must contain exactly 16 hexadecimal characters"
    }
    val data = IntArray(16) { aid[it].code }
    val length = wrapperWorkLength(data)
    val expanded = IntArray(wrapperVStateSize) { (data[it % 16] xor 0x78) and 0xFF }
    var mixed = wrapperMixFirst(wrapperDiffuseV(expanded, true))
    var state = mixed.state
    var tableA = mixed.tableA
    var tableB = mixed.tableB
    var seed = mixed.seed
    var work = IntArray(length) { 0x83 }
    wrapperSeedWork(seed, work)
    work = wrapperTailWork(work, tableA, tableB, state)
    for (i in 0 until wrapperVStateSize) expanded[i] = work[i % length]
    mixed = wrapperMixSecond(wrapperDiffuseV(expanded, false))
    state = mixed.state
    tableA = mixed.tableA
    tableB = mixed.tableB
    seed = mixed.seed
    val output = IntArray(20) { 0xc5 }
    wrapperSeedOutput(seed, output)
    return wrapperToBytes(wrapperTailOutput(output, tableA, tableB, state))
}

/** Public facade for the wrapper_v virtual machine. */
object WrapperV {
    fun fromAid(aid: String): ByteArray = wrapperVFromAID(aid)
}

internal const val wrapperVStateSize = 328
