package dev.mochiplay.applemusic.fairplay

// Shared table readers and state containers for the x86_64 white-box template
// rounds (port of rounds.go / head of rounds_gen.go).

internal const val ctxSize = 0x8000
internal const val ctxWords = ctxSize / 4
internal const val stateSize = 0x2000
internal const val stSize = 2048

internal class CtxTable {
    val b: ByteArray = ByteArray(ctxSize)
    val w: IntArray = IntArray(ctxWords)
}

internal class Round1Regs(
    var rdi: Int = 0,
    var rsi: Int = 0,
    var rdx: Int = 0,
    var rcx: Int = 0,
    var r8: Int = 0,
    var r9: Int = 0,
    var rax: Int = 0,
    var rbx: Int = 0,
    var r10: Int = 0,
    var r11: Int = 0,
    var r12: Int = 0,
    var r13: Int = 0,
    var r14: Int = 0,
    var r15: Int = 0,
    var rbp: Int = 0,
)

internal class Round1Mid(
    val rax: Int,
    val r11: Int,
    val r12: Int,
    val r13: Int,
    val r15: Int,
    val r8: Int,
    val r14: Int,
    val rbx: Int,
    val r10: Int,
    val rcx: Int,
)

internal class Round1Tail(
    val rdi: Int,
    val rsi: Int,
    val rdx: Int,
    val rcx: Int,
    val r8: Int,
    val r9: Int,
    val rax: Int,
    val rbx: Int,
    val r10: Int,
    val r11: Int,
    val r12: Int,
    val r13: Int,
    val r14: Int,
    val r15: Int,
)

internal class Round2Vars(
    val cp12: IntArray,
    val v171: Int,
    val v187: Int,
    val v189: Int,
)

internal class TupleUint32Uint8(val f0: Int, val f1: Int)

internal class Round3Vals(val pt: Array<TupleUint32Uint8>)

internal fun t4(ctx: CtxTable, off: Int, idx: Int): Int = ctx.w[(off ushr 2) + (idx and 0xFF)]

internal fun ctxb(ctx: CtxTable, off: Int): Int = ctx.b[off].toInt() and 0xFF

internal fun u8i(v: Int): Int = v and 0xFF
