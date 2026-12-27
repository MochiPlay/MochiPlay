package dev.mochiplay.applemusic.account

// Bit-exact port of account/provisioning_adjust_gen.go (Hiro provisioning_adjust.py).
// All byte operations wrap modulo 256; intermediate expressions replicate Go's uint32/int math.

fun provCube(v: Int): Int {
    val x = v and 0xFF
    return (x * x * x) and 0xFF
}

fun provMaj(a: Int, b: Int, c: Int): Int = (a and b) or (c and (a or b))

fun provMux(s: Int, t: Int, f: Int): Int = (s and t) or ((s xor 0xFF) and f)

fun provRotl8(v: Int, count: Int): Int {
    val x = v and 0xFF
    val c = count and 7
    return ((x shl c) or (x ushr (8 - c))) and 0xFF
}

fun provShiftXor(v: Int, r: Int): Int {
    val x = v and 0xFF
    val s = r and 7
    return ((x shl s) and 0xFF) xor (x ushr ((8 - s) and 7))
}

fun provShiftXorInv(v: Int, r: Int): Int {
    val x = v and 0xFF
    val s = r and 7
    return ((x shl ((8 - s) and 7)) and 0xFF) xor (x ushr s)
}

fun AdjustHardwareSeed(state: ByteArray, output: ByteArray, parameters: ByteArray) = adjustHardwareSeed(state, output, parameters)
fun AdjustHardwareMixer(state: ByteArray, output: ByteArray, parameters: ByteArray) = adjustHardwareMixer(state, output, parameters)

fun adjustHardwareSeed(state: ByteArray, output: ByteArray, parameters: ByteArray) {
    require(state.size >= 384) { "auth: expected 384-byte hardware seed state" }
    require(output.isNotEmpty()) { "auth: empty hardware seed output" }
    require(parameters.size >= 128) { "auth: expected 128-byte hardware parameters" }
    val initial = state.copyOf()
    val working = AccountTables.adiProvSeedWorkingBase.copyOf()
    val local = ByteArray(64)
    val fixed = ByteArray(64)
    for (index in 0 until 64) {
        local[index] = (parameters[64 + index].adiU8() xor 0x78).toByte()
        fixed[index] = ((parameters[index].adiU8() + 0xE9) and 0xFF).toByte()
    }
    val table26 = fixed[initial[90].adiU8() and 0x3F].adiU8()
    working[26] = (((initial[75].adiU8() * table26) shr 1) and 0xFF).toByte()
    state[197] = ((initial[69].adiU8() + initial[197].adiU8()) and 0xFF).toByte()
    working[40] = (initial[231].adiU8() xor 0xF3).toByte()
    state[239] = ((initial[239].adiU8() + 0xE1) and 0xFF).toByte()
    val stateBits = (initial[153].adiU8() and 0x1A) or (initial[194].adiU8() and 0xE4)
    local[23] = (stateBits ushr 1).toByte()
    local[6] = 0x28
    val table5 = working[initial[153].adiU8() and 0x3F].adiU8()
    working[5] = ((0x55 - (table5 and 0x18)) and 0xFF).toByte()
    local[5] = ((((fixed[initial[17].adiU8() and 0x3F].adiU8() / 5) * 2)) and 0xFF).toByte()
    val shiftedConstant = provShiftXor(0x77, initial[230].adiU8())
    working[11] = (shiftedConstant and 0x10).toByte()
    val table22Shift = working[initial[112].adiU8() and 0x3F].adiU8()
    state[64] = ((working[initial[103].adiU8() and 0x3F].adiU8() + initial[64].adiU8()) and 0xFF).toByte()
    state[11] = (initial[121].adiU8() ushr 1).toByte()
    working[32] = 0xE5.toByte()
    working[52] = 0xFE.toByte()
    val table45 = working[initial[59].adiU8() and 0x3F].adiU8()
    val shiftedLookup = ((((local[initial[51].adiU8() and 0x3F].adiU8() and 0x90) or 0x2A) ushr ((table22Shift and 2) or 1)) xor
        ((table22Shift shl 5) and 0x40))
    local[22] = ((shiftedLookup + 0x62) and 0xFF).toByte()
    working[45] = ((0x9B - ((table45 ushr 1) and 0x1C)) and 0xFF).toByte()
    working[53] = 0x5E.toByte()
    local[12] = 0x84.toByte()
    val output8 = local[initial[75].adiU8() and 0x3F].adiU8()
    val table2Left = fixed[initial[198].adiU8() and 0x3F].adiU8()
    val table2Right = fixed[initial[163].adiU8() and 0x3F].adiU8()
    working[2] = (((((table2Left or table2Right) and 0xC8) or ((table2Left and table2Right) and 0x04) or
        (initial[65].adiU8() and 0x33)) + 0x7C) and 0xFF).toByte()
    state[81] = (((state[239].adiU8() * 2) + 0xA4) and 0xFF).toByte()
    val differenceRight = working[initial[83].adiU8() and 0x3F].adiU8()
    working[41] = ((((state[64].adiU8() xor 0xFF) * (initial[151].adiU8() xor 0x2D)) and 0xFF) xor 0xA1).toByte()
    val state192Shift = working[initial[158].adiU8() and 0x3F].adiU8()
    state[192] = (initial[192].adiU8() xor provShiftXor(0x50, state192Shift)).toByte()
    val combinedLeft = working[initial[191].adiU8() and 0x3F].adiU8()
    val combinedRight = fixed[initial[175].adiU8() and 0x3F].adiU8()
    state[76] = 0x42
    working[49] = 0xC3.toByte()
    state[131] = ((initial[131].adiU8() + (-((fixed[initial[160].adiU8() and 0x3F].adiU8() / 3) and 0x76))) and 0xFF).toByte()
    val state10 = local[initial[210].adiU8() and 0x3F].adiU8()
    state[10] = ((initial[10].adiU8() + ((state10 and 0xCA) + 6)) and 0xFF).toByte()
    val w22 = ((working[initial[72].adiU8() and 0x3F].adiU8() and initial[139].adiU8()) and 0xA7) xor
        (initial[139].adiU8() and 0x85)
    working[22] = ((0xE6 - w22) and 0xFF).toByte()
    val lookupDifference = ((-local[initial[130].adiU8() and 0x3F].adiU8() + differenceRight) and 0xFF) or 8
    val lookupBias = (0xF3 - lookupDifference) and 0xFF
    val l14 = 0xDA - (((fixed[lookupBias and 0x3F].adiU8() xor 0x94) and (working[11].adiU8() xor 0xFF)) xor 0x94)
    local[14] = ((local[initial[48].adiU8() and 0x3F].adiU8() + l14) and 0xFF).toByte()
    val combinedLookups = (((combinedLeft xor 0x7D) and (combinedRight xor 0x7D)) xor 0x7D)
    val foldedBits = provRotl8(combinedLookups, 1)
    working[51] = ((foldedBits xor 0xC1) and 0xFF).toByte()
    val output9Shift = local[initial[146].adiU8() and 0x3F].adiU8()
    val squareLookup = working[initial[247].adiU8() and 0x3F].adiU8()
    working[32] = (working[32].adiU8() xor (((initial[203].adiU8() and 0xE1) + 0xDA) and 0xFF)).toByte()
    val output21 = local[initial[211].adiU8() and 0x3F].adiU8()
    val state77Left = fixed[initial[180].adiU8() and 0x3F].adiU8()
    val state77Right = fixed[initial[194].adiU8() and 0x3F].adiU8()
    val state77Bits = (initial[23].adiU8() or state77Left) and 0xB9
    state[77] = provMaj(
        (initial[23].adiU8() and state77Left) or state77Bits,
        (state77Right * 3) and 0xFF,
        0x75,
    ).toByte()
    working[57] = ((lookupDifference + 0xBA) and 0xFF).toByte()
    local[53] = initial[238]
    local[41] = provCube(fixed[lookupBias and 0x3F].adiU8() and 0x63).toByte()
    working[29] = ((0x9C - initial[207].adiU8()) and 0xFF).toByte()
    local[49] = (((initial[115].adiU8() and 0x75) xor 0x9C) xor
        (fixed[initial[113].adiU8() and 0x3F].adiU8() and 0x8A)).toByte()
    val table36Mask = local[initial[242].adiU8() and 0x3F].adiU8()
    working[36] = ((fixed[working[initial[185].adiU8() and 0x3F].adiU8() and 0x3F].adiU8() xor 0xC5) xor
        (table36Mask and 0x7A)).toByte()
    local[46] = ((provShiftXorInv(0xF6, initial[128].adiU8()) and 0x1C) xor 0x4B).toByte()
    local[48] = 0xD4.toByte()
    val table10 = working[initial[166].adiU8() and 0x3F].adiU8()
    working[10] = ((table10 and 0xF6) xor 0xD8).toByte()
    val squareInput = (((local[6].adiU8() xor 0xFF) and (squareLookup xor 0x69)) xor 0x69)
    val squaredLookup = (squareInput * squareInput) and 0xFF
    val table34Mask = working[initial[147].adiU8() and 0x3F].adiU8()
    working[34] = ((working[(squaredLookup and 0x3F) xor 0x0B].adiU8() +
        (((((initial[53].adiU8() xor 0x33) and (table34Mask xor 0x33)) xor 0x33) + 0xD5) and 0xFF)) and 0xFF).toByte()
    val state163Right = local[initial[56].adiU8() and 0x3F].adiU8()
    val squareAdjustment = squaredLookup xor 0xCB
    state[163] = ((initial[163].adiU8() - (((working[initial[143].adiU8() and 0x3F].adiU8() * 3) and 0x26) or
        (provMux(squareAdjustment, local[initial[116].adiU8() and 0x3F].adiU8(), state163Right) and 0xD9))) and 0xFF).toByte()
    local[8] = 0x2F
    val table7 = fixed[state[76].adiU8() and 0x3F].adiU8()
    working[7] = ((0xA8 - provMaj(working[51].adiU8(), table7, 0x18)) and 0xFF).toByte()
    working[2] = (((lookupBias or 0xC3) / 5) and 0xFF).toByte()
    working[23] = 0x1A
    val output0 = fixed[initial[130].adiU8() and 0x3F].adiU8()
    val table11Left = local[initial[32].adiU8() and 0x3F].adiU8()
    val table11Right = fixed[state[10].adiU8() and 0x3F].adiU8()
    working[11] = (initial[237].adiU8() and provMaj(table11Left, table11Right, 0xDE)).toByte()
    state[32] = ((initial[32].adiU8() + (-(((initial[111].adiU8() / 5) and (foldedBits xor 0x3E)) or
        (working[51].adiU8() and 0x19)))) and 0xFF).toByte()
    val outputDelta = (initial[180].adiU8() and 0xC3) or 0x10
    val adjustments = intArrayOf(
        (0xE7 - (((output0 and 0x88) or 0x17) * ((output0 and 0x88) or 0x17))) and 0xFF,
        0x78, 0xDD, 0x6F, 0x79, 0xB2,
        (0xB3 - lookupDifference) and 0xFF,
        0x88,
        ((shiftedConstant and 0x92) + (0x1D - provMaj((output8 + 0xCF) and 0xFF, outputDelta, 0x2D))) and 0xFF,
        provShiftXor(fixed[initial[127].adiU8() and 0x3F].adiU8(), output9Shift + 6),
        0xA7, squareAdjustment, 0x3F, 0x41, 0xB9, 6, 0xE0, 0xBB, working[51].adiU8(), 0xB1, 0x63,
        (fixed[initial[187].adiU8() and 0x3F].adiU8() + ((output21 and 0x61) + 0xC8)) and 0xFF,
        0xC3, 0x3B, 0x7D,
        (shiftedLookup + 0x62) and 0xFF,
        0xC3, 0xD3, 0xA5, 0x93, 0x94, 0xDE,
    )
    for (index in adjustments.indices) {
        val slot = index % output.size
        output[slot] = ((output[slot].adiU8() + adjustments[index]) and 0xFF).toByte()
    }
    for (index in 0 until 64) {
        val slot = index % output.size
        output[slot] = (output[slot].adiU8() xor working[index].adiU8() xor local[index].adiU8()).toByte()
    }
}

fun adjustHardwareMixer(state: ByteArray, output: ByteArray, parameters: ByteArray) {
    require(state.size >= 384) { "auth: expected 384-byte hardware mixer state" }
    require(output.isNotEmpty()) { "auth: empty hardware mixer output" }
    require(parameters.size >= 128) { "auth: expected 128-byte hardware parameters" }
    val initial = state.copyOf()
    val working = AccountTables.adiProvMixerWorkingBase.copyOf()
    val local = ByteArray(64)
    val fixed = ByteArray(64)
    for (index in 0 until 64) {
        local[index] = (parameters[64 + index].adiU8() xor 0x7D).toByte()
        fixed[index] = ((parameters[index].adiU8() + 0xBA) and 0xFF).toByte()
    }
    working[26] = (initial[54].adiU8() xor 0x73).toByte()
    working[40] = 0xFA.toByte()
    local[25] = 0x4B
    local[47] = ((((0x13 - (local[initial[144].adiU8() and 0x3F].adiU8() and 0xEE)) and 0xFF) xor 0xCA) and 0xFF).toByte()
    local[58] = ((0xE8 - initial[97].adiU8()) and 0xFF).toByte()
    state[227] = initial[63]
    local[26] = ((0xB1 - ((initial[148].adiU8() + 0x6B) and 0xED)) and 0xFF).toByte()
    state[34] = ((working[initial[28].adiU8() and 0x3F].adiU8() + (initial[34].adiU8() + 0x4B)) and 0xFF).toByte()
    local[8] = ((fixed[initial[41].adiU8() and 0x3F].adiU8() and 0x12) xor 0x12).toByte()
    val rotationSource = fixed[initial[191].adiU8() and 0x3F].adiU8()
    val table2Left = working[initial[103].adiU8() and 0x3F].adiU8()
    val table2Right = working[initial[24].adiU8() and 0x3F].adiU8()
    working[2] = provMaj((initial[80].adiU8() * table2Left) and 0xFF, (table2Right * 0x9A) and 0xFF, 0x76).toByte()
    state[199] = ((initial[199].adiU8() + (-(initial[178].adiU8() and 0xA5) + (-((initial[114].adiU8() * 3) and 0x5A)))) and 0xFF).toByte()
    working[38] = ((fixed[initial[29].adiU8() and 0x3F].adiU8() + 0x41) and 0xFF).toByte()
    state[95] = ((initial[95].adiU8() - local[initial[5].adiU8() and 0x3F].adiU8()) and 0xFF).toByte()
    working[15] = (((working[initial[52].adiU8() and 0x3F].adiU8() * 2) +
        (0xEB - provCube(initial[54].adiU8()))) and 0xFF).toByte()
    working[10] = ((initial[148].adiU8() + 0xCD) and 0xFF).toByte()
    working[50] = 0x42
    val table11Lookup = working[initial[184].adiU8() and 0x3F].adiU8()
    val table11Shift = working[initial[65].adiU8() and 0x3F].adiU8()
    local[14] = ((((local[58].adiU8() or 0x92) * (local[58].adiU8() or 0x92)) + 0x26) and 0xFF).toByte()
    local[28] = ((((-initial[51].adiU8() + (initial[158].adiU8() and local[initial[37].adiU8() and 0x3F].adiU8())) and 0xFF) xor 0xAD) and 0xFF).toByte()
    local[11] = (((((table11Lookup and 0x81) shl ((table11Shift and 4) xor 5)) and 0xFF) xor
        ((table11Lookup and 0x81) ushr ((table11Shift and 4) or 3))) and 0xFF).toByte()
    val output2Shift = working[initial[109].adiU8() and 0x3F].adiU8()
    val majorityLeft = fixed[initial[245].adiU8() and 0x3F].adiU8()
    val majorityRight = fixed[initial[45].adiU8() and 0x3F].adiU8()
    local[62] = ((initial[69].adiU8() and 0x10) xor (((initial[112].adiU8() shl 1) and 0x6C) xor 0x6B)).toByte()
    val rotatedBits = (((initial[162].adiU8() and provRotl8(rotationSource, 7)) or
        ((initial[162].adiU8() or ((rotationSource ushr 1) xor 0x64)) and 0x18)) xor 0x63) and 0xFF
    working[42] = 0x96.toByte()
    state[24] = (((fixed[rotatedBits and 0x3F].adiU8() and 0x32) xor 0x6D) xor
        (local[initial[24].adiU8() and 0x3F].adiU8() and 0x47)).toByte()
    val state95Bits = (((initial[95].adiU8() and 0x16) xor 0x31) + 0x63) and 0xFF
    working[3] = ((state95Bits and 0x8A) or 0x64).toByte()
    val combinedLeft = local[initial[74].adiU8() and 0x3F].adiU8()
    val cubedBits = provCube(((initial[200].adiU8() xor 0x7F) and (state95Bits xor 0xFF)) xor 0xFF)
    val combinedRight = local[(0x16 - cubedBits) and 0x3F].adiU8()
    local[40] = ((provCube((initial[245].adiU8() and 0x18) or 0x63) + 0xAE) and 0xFF).toByte()
    state[174] = ((-fixed[working[initial[92].adiU8() and 0x3F].adiU8() and 0x3F].adiU8()) +
        ((-fixed[initial[6].adiU8() and 0x3F].adiU8()) + initial[174].adiU8())).toByte()
    val state103Lookup = working[initial[59].adiU8() and 0x3F].adiU8()
    val majorityBits = provMaj(majorityLeft, majorityRight, state95Bits)
    val tableBits = ((((local[26].adiU8() xor 0x99) and (majorityBits xor 0x99)) xor 0x27) and 0xFF)
    val selectedBits = ((((state103Lookup xor 0x2C) and (tableBits xor 0x2C)) xor 0x2C) and 0xFF)
    val shiftSource = initial[21].adiU8() or fixed[state[34].adiU8() and 0x3F].adiU8()
    state[103] = (initial[103].adiU8() xor provShiftXor(selectedBits, shiftSource)).toByte()
    working[60] = 0x9B.toByte()
    val state23Bits = ((initial[45].adiU8() and 0xF4) xor ((fixed[initial[173].adiU8() and 0x3F].adiU8() / 3) and 9)) and 0xFF
    state[23] = ((state23Bits xor 2) and 0xFF).toByte()
    val shiftedLookup = provShiftXorInv(fixed[8].adiU8(), initial[120].adiU8())
    val scaledBits = ((((rotatedBits * 3) and 0x3D) + rotatedBits) and 0xFF)
    state[235] = (initial[235].adiU8() xor provMaj(scaledBits, shiftedLookup, 0xDE)).toByte()
    working[15] = ((working[15].adiU8() + 0x32) and 0xFF).toByte()
    working[53] = ((((working[38].adiU8() and 0x1C) xor 0x1C) or
        (((0 - cubedBits + 0x96) and working[38].adiU8()))) xor 0x13).toByte()
    state[126] = (initial[126].adiU8() xor (((local[initial[74].adiU8() and 0x3F].adiU8() * 3) + 0xB1) and 0xFF)).toByte()
    state[224] = 0xEE.toByte()
    state[253] = initial[146]
    val table36Left = local[state[235].adiU8() and 0x3F].adiU8()
    state[10] = ((initial[10].adiU8() + 0x7D) and 0xFF).toByte()
    working[36] = (((initial[99].adiU8() * 2) and 0xFF) xor
        (((table36Left and 0x0F) xor 0xE1) xor (working[initial[111].adiU8() and 0x3F].adiU8() and 0xF0))).toByte()
    val output30Left = working[initial[9].adiU8() and 0x3F].adiU8()
    val output30Right = local[initial[168].adiU8() and 0x3F].adiU8()
    val combinedLookups = (((combinedLeft xor 0x2D) and (combinedRight xor 0x2D)) xor 0x2C) and 0xFF
    val lookupIndex = ((combinedLookups ushr 1) xor 6) and 0xFF
    working[13] = 0x0A
    val table2Mask = local[initial[53].adiU8() and 0x3F].adiU8()
    val table2Bits = ((fixed[initial[105].adiU8() and 0x3F].adiU8() or 0x48) and 0xFF)
    working[2] = ((((table2Bits xor 0xE8) and (table2Mask xor 0x17)) xor 0xE8) and 0xFF).toByte()
    val product = (local[initial[22].adiU8() and 0x3F].adiU8() * fixed[initial[165].adiU8() and 0x3F].adiU8()) and 0xFF
    working[55] = ((product * product) and 0xFF).toByte()
    val output7Lookup = fixed[working[initial[62].adiU8() and 0x3F].adiU8() and 0x3F].adiU8()
    state[252] = (initial[252].adiU8() xor 0x5C).toByte()
    working[51] = ((initial[210].adiU8() or ((local[58].adiU8() + local[(output7Lookup / 5) xor 0x34].adiU8()) and 0xFF)) + 0xFA).toByte()
    state[33] = ((initial[33].adiU8() + (-(((working[initial[249].adiU8() and 0x3F].adiU8() * 0xA1) ushr 1)))) and 0xFF).toByte()
    local[27] = (((initial[217].adiU8() * initial[217].adiU8()) + 0xDC) and 0xFF).toByte()
    state[172] = ((initial[172].adiU8() xor 0xD5) xor (initial[40].adiU8() and 0x51)).toByte()
    val a106 = initial[106].adiU8()
    val a22 = initial[22].adiU8()
    val v56 = (((((a106 and lookupIndex) xor 0x83) xor ((a22 and lookupIndex) and 0x24)) xor
        (a106 and 0x18)) xor (a22 and 0x24)) xor (lookupIndex and 0x8B)
    working[56] = (v56 and 0xFF).toByte()
    val table32Lookup = fixed[initial[181].adiU8() and 0x3F].adiU8()
    val left32 = (local[initial[130].adiU8() and 0x3F].adiU8() and 0x32) or
        (fixed[initial[213].adiU8() and 0x3F].adiU8() and 0xCD)
    val mask32 = (((local[8].adiU8() xor 0xBA) and (table32Lookup xor 0xBA)) xor 0xBA)
    working[32] = (((left32 and mask32) + 0xE8) and 0xFF).toByte()
    local[1] = (local[initial[35].adiU8() and 0x3F].adiU8() xor 0x3C).toByte()
    val adjustments = intArrayOf(
        lookupIndex xor 0xE7,
        0x46,
        provShiftXor((fixed[initial[254].adiU8() and 0x3F].adiU8() * 3) and 0xFF, output2Shift),
        0xFA, 0x0F, 0x2C, 0x0C,
        (output7Lookup / 5) xor 0x74,
        0x26,
        (fixed[initial[136].adiU8() and 0x3F].adiU8() + 0x25) and 0xFF,
        0xBC, 0x6B, 0x48, state95Bits, 0x48, 0xA1, 0xD0, scaledBits,
        (((working[initial[165].adiU8() and 0x3F].adiU8() shl 1) and 0xA0) xor
            (local[initial[85].adiU8() and 0x3F].adiU8() and 0x5E)) and 0xFF,
        0x3A, tableBits, 0x7B, 0x6B,
        (0x96 - cubedBits) and 0xFF,
        0xEE, 0x42, 0x77, initial[105].adiU8(), 0xFA, 2,
        (((output30Left and output30Right) and 0x80) or ((output30Left or output30Right) and 0x56)) and 0xFF,
        0x67,
    )
    for (index in adjustments.indices) {
        val slot = index % output.size
        output[slot] = ((output[slot].adiU8() + adjustments[index]) and 0xFF).toByte()
    }
    for (index in 0 until 64) {
        val slot = index % output.size
        output[slot] = (output[slot].adiU8() xor working[index].adiU8() xor local[index].adiU8()).toByte()
    }
}
