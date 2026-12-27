package dev.mochiplay.applemusic.fairplay

// Mechanical Kotlin port of rounds_gen.go (Temari v0.5.1 x86_64 white-box round chain, MIT).
// 32-bit wrapping arithmetic, little-endian tables; all unsigned >> are Kotlin ushr.

internal fun round1_mid(ctx: CtxTable, st: IntArray, ct: ByteArray, regs: Round1Regs): Round1Mid {
var rdi_2 = regs.rdi
var rsi_2 = regs.rsi
var rcx_2 = regs.rcx
var rax_2 = regs.rax
var rcx_3 = ctxb(ctx, (0x2ee0 + ((rcx_2 and 255))))
var rcx_8 = ((rcx_3 shl 16) xor 0x4D0000)
var rax_6 = ((((rax_2 xor 14)) shl 8) - 0x51010000)
var rax_7 = (rax_6 xor (0xAEFF4300L.toInt()))
var rax_8 = u8(ct[(((regs.rsi and (0xFFFFF000L.toInt())) xor (rsi_2 and 0xFFF)))])
var r10_3 = ctxb(ctx, 14573)
var rax_9 = ctxb(ctx, ((rax_8 + 0x4180)))
var rax_10 = (r10_3 xor rax_9)
st[304] = rax_10
var rsi_7 = (rdi_2 or 9)
var rsi_8 = (rsi_7 xor 0x1EB2C6B4)
st[344] = rsi_8
var rsi_9 = u8(ct[(((regs.rsi and (0xFFFFF000L.toInt())) xor (((rsi_7 xor 0x6B4)) and 0xFFF)))])
var rbx_3 = ctxb(ctx, ((rsi_9 + 0x4180)))
var rbx_4 = (r10_3 xor rbx_3)
st[360] = rbx_4
var rax_15 = (rax_10 shl 16)
var rsi_14 = (rbx_4 shl 8)
var rax_23 = (rdi_2 or 10)
var rax_24 = (rax_23 xor 0x1EB2C6B4)
st[424] = rax_24
var rax_25 = u8(ct[(((regs.rsi and (0xFFFFF000L.toInt())) xor (((rax_23 xor 0x6B4)) and 0xFFF)))])
var rax_26 = ctxb(ctx, ((rax_25 + 0x4180)))
var rax_27 = (r10_3 xor rax_26)
st[368] = rax_27
var rax_32 = (((rsi_14 xor rax_15) xor r10_3) xor rax_26)
var rcx_30 = st[1280]
var rcx_31 = ctxb(ctx, (0x2ee0 + ((rcx_30 and 255))))
var rcx_32 = (rcx_31 xor 77)
var rcx_36 = ((rax_7 or rcx_8) or rcx_32)
var rax_36 = (rax_32 shl 8)
var rcx_40 = (rcx_36 shl 8)
var rdx_30 = (rdi_2 or 11)
var rdx_31 = (rdx_30 xor 0x1EB2C6B4)
st[416] = rdx_31
var rdx_32 = u8(ct[(((regs.rsi and (0xFFFFF000L.toInt())) xor (((rdx_30 xor 0x6B4)) and 0xFFF)))])
var rdx_33 = ctxb(ctx, ((rdx_32 + 0x4180)))
var rdx_34 = (r10_3 xor rdx_33)
st[384] = rdx_34
st[144] = rdx_34
var rdx_42 = st[1320]
var rdx_43 = ctxb(ctx, (0x2ee0 + ((rdx_42 and 255))))
st[72] = rdx_43
var rdx_51 = (((((rax_36 xor rcx_40) xor r10_3) xor rdx_33) xor rdx_43) xor 0x73D12507)
st[80] = rdx_51
var rax_45 = (((rdx_51 ushr 8)) and 255)
st[600] = rax_45
st[536] = rdx_51
var rax_48 = (rdi_2 or 6)
var rax_49 = (rax_48 xor 0x1EB2C6B0)
var rax_51 = (rdi_2 or 3)
var r15_4 = (((rax_51 xor 0x26D4F0D0)) - 1)
var rax_54 = (rdi_2 or 14)
var r9_4 = (((rax_54 xor 0x2127AA1)) - 8)
var rax_57 = (rdi_2 or 5)
var rax_60 = (((rax_57 xor 0x9118200)) - 1)
st[176] = rax_60
var rax_62 = (rdi_2 or 13)
var rdi_6 = (((rax_62 xor 0x2353E412)) - 1)
var rax_65 = (rdi_2 or 15)
var r12_4 = (((rax_65 xor 0x6DB6E3C0)) - 6)
var rcx_65 = st[776]
var rax_68 = ctxb(ctx, (0x2ee0 + ((rcx_65 and 255))))
var rcx_69 = (rdi_2 or 12)
var rcx_70 = (rcx_69 xor 0x1EB2C6B0)
st[448] = rcx_70
var rcx_71 = u8(ct[(((regs.rsi and (0xFFFFF000L.toInt())) xor (((rcx_69 xor 0x6B0)) and 0xFFF)))])
var rcx_72 = ctxb(ctx, ((rcx_71 + 0x4180)))
var rcx_73 = (r10_3 xor rcx_72)
st[1088] = rcx_73
var rsi_26 = st[1672]
var rdx_57 = ctxb(ctx, (0x2ee0 + ((rsi_26 and 255))))
var rdi_7 = (rdi_6 xor 0x3DE122A3)
st[440] = rdi_7
var rsi_29 = u8(ct[(((regs.rsi and (0xFFFFF000L.toInt())) xor (((rdi_6 xor 0x2A3)) and 0xFFF)))])
var rbx_5 = ctxb(ctx, ((rsi_29 + 0x4180)))
var rbx_6 = (r10_3 xor rbx_5)
st[584] = rbx_6
var rcx_78 = (rcx_73 shl 16)
var rsi_34 = (rbx_6 shl 8)
var rsi_39 = st[1312]
var rax_84 = ctxb(ctx, (0x2ee0 + ((rsi_39 and 255))))
var r14_4 = (rdi_2 or 4)
var r14_5 = (r14_4 xor 0x1EB2C6B0)
st[408] = r14_5
var rdx_71 = (rdi_2 xor 0x1EB2C6B4)
st[120] = rdx_71
var rsi_45 = (rdi_2 or 7)
var rsi_46 = (rsi_45 xor 0x1EB2C6B0)
st[608] = rsi_46
var r15_5 = (r15_4 xor 0x38663665)
st[528] = r15_5
var r11_4 = (rdi_2 or 1)
var r11_5 = (r11_4 xor 0x1EB2C6B4)
st[560] = r11_5
var rbx_8 = (rdi_2 or 2)
st[432] = rax_49
var rbx_9 = (rbx_8 xor 0x1EB2C6B4)
st[152] = rbx_9
var r9_5 = (r9_4 xor 0x1CA0BC19)
st[696] = r9_5
var rdx_72 = u8(ct[(((regs.rsi and (0xFFFFF000L.toInt())) xor (((rsi_45 xor 0x6B0)) and 0xFFF)))])
var rdx_73 = ctxb(ctx, ((rdx_72 + 0x4180)))
var rdx_74 = (r10_3 xor rdx_73)
st[96] = rdx_74
var rdx_75 = u8(ct[(((regs.rsi and (0xFFFFF000L.toInt())) xor (((rax_48 xor 0x6B0)) and 0xFFF)))])
var rdx_76 = ctxb(ctx, ((rdx_75 + 0x4180)))
var rdx_77 = (r10_3 xor rdx_76)
st[552] = rdx_77
var r8_4 = st[176]
var r8_5 = (r8_4 xor 0x17A344B1)
st[176] = r8_5
var r12_5 = (r12_4 xor 0x73042576)
st[736] = r12_5
var rdx_78 = u8(ct[(((regs.rsi and (0xFFFFF000L.toInt())) xor (((rdi_2 xor 0x6B4)) and 0xFFF)))])
var rdx_79 = ctxb(ctx, ((rdx_78 + 0x4180)))
var rdx_80 = (r10_3 xor rdx_79)
st[88] = rdx_80
var rdx_81 = u8(ct[(((regs.rsi and (0xFFFFF000L.toInt())) xor (((r15_4 xor 0x665)) and 0xFFF)))])
var rdx_82 = ctxb(ctx, ((rdx_81 + 0x4180)))
var rdx_83 = (r10_3 xor rdx_82)
st[336] = rdx_83
var rdx_84 = u8(ct[(((regs.rsi and (0xFFFFF000L.toInt())) xor (((r14_4 xor 0x6B0)) and 0xFFF)))])
var r15_6 = ctxb(ctx, ((rdx_84 + 0x4180)))
var r15_7 = (r10_3 xor r15_6)
st[568] = (((st[568] and (0xFFFFFF00L.toInt())) xor r10_3) xor r15_6)
var rdx_85 = u8(ct[(((regs.rsi and (0xFFFFF000L.toInt())) xor (((r11_4 xor 0x6B4)) and 0xFFF)))])
var rdx_86 = ctxb(ctx, ((rdx_85 + 0x4180)))
var rdx_87 = (r10_3 xor rdx_86)
st[104] = rdx_87
var rdx_88 = u8(ct[(((regs.rsi and (0xFFFFF000L.toInt())) xor (((r9_4 xor 0xC19)) and 0xFFF)))])
var rbx_11 = ctxb(ctx, ((rdx_88 + 0x4180)))
var rbx_12 = (r10_3 xor rbx_11)
st[576] = rbx_12
var rdx_89 = u8(ct[(((regs.rsi and (0xFFFFF000L.toInt())) xor (((r8_4 xor 0x4B1)) and 0xFFF)))])
var rdx_90 = ctxb(ctx, ((rdx_89 + 0x4180)))
var rdx_91 = (r10_3 xor rdx_90)
st[512] = rdx_91
var rdx_92 = st[152]
var rdx_93 = u8(ct[(((rdx_92 and 0xFFF) xor (regs.rsi and (0xFFFFF000L.toInt()))))])
var rdx_94 = ctxb(ctx, ((rdx_93 + 0x4180)))
var rdx_95 = (r10_3 xor rdx_94)
st[112] = rdx_95
var rdx_96 = u8(ct[(((regs.rsi and (0xFFFFF000L.toInt())) xor (((r12_4 xor 0x576)) and 0xFFF)))])
var r10_4 = (ctxb(ctx, ((rdx_96 + 0x4180))) xor r10_3)
st[672] = ((st[672] and (0xFFFFFF00L.toInt())) xor r10_4)
var rdx_103 = (((rsi_34 xor rcx_78) xor r10_3) xor rbx_11)
var rsi_60 = st[1096]
var rcx_91 = ctxb(ctx, (0x2ee0 + ((rsi_60 and 255))))
st[592] = rcx_91
var rdx_107 = (rdx_103 shl 8)
var rcx_96 = (((((((rdx_57 shl 8) xor (rax_68 shl 16)) xor rax_84)) shl 8) xor rcx_91) xor 0x4D4D4D4D)
var rax_102 = (((((((((rdx_57 shl 8) xor (rax_68 shl 16)) xor rax_84)) shl 8) xor rdx_107) xor r10_4) xor rcx_91) xor 0x7FBB09E7)
return Round1Mid(rax = rax_102, r11 = r11_5, r12 = r12_5, r13 = rdx_77, r15 = r15_7, r8 = rdx_91, r14 = r10_4, rbx = rbx_12, r10 = r10_4, rcx = rcx_96)
}

internal fun round1_tail(ctx: CtxTable, st: IntArray, eax: Int, r13: Int, r15: Int, r8: Int, r14: Int): Round1Tail {
var rcx_3 = (((eax ushr 8)) and 255)
st[616] = rcx_3
var rcx_4 = st[760]
var rax_4 = ctxb(ctx, (0x2ee0 + ((rcx_4 and 255))))
var rdx_3 = st[1712]
var rcx_8 = ctxb(ctx, (0x2ee0 + ((rdx_3 and 255))))
var rdx_6 = (r15 and 255)
var rax_13 = (r8 and 255)
var rdx_10 = (rdx_6 shl 16)
var rax_17 = (rax_13 shl 8)
var rdx_17 = (r13 and 255)
var rdx_21 = ((rdx_17 xor rax_17) xor rdx_10)
var rsi_3 = st[1128]
var rax_26 = ctxb(ctx, (0x2ee0 + ((rsi_3 and 255))))
var rsi_4 = st[1288]
var r8_2 = ctxb(ctx, (0x2ee0 + ((rsi_4 and 255))))
var rdx_25 = (rdx_21 shl 8)
var rbx_8 = (st[96] and 255)
var rax_44 = ((((rdx_25 xor (((((rcx_8 shl 8) xor (rax_4 shl 16)) xor rax_26)) shl 8)) xor r8_2) xor rbx_8) xor 0x6B88AC52)
var rcx_29 = ((rdx_17 xor rax_26) xor 172)
var rax_45 = (st[88] and 255)
var rdx_34 = st[888]
var rsi_14 = ctxb(ctx, (0x2ee0 + ((rdx_34 and 255))))
var rdx_35 = st[1736]
var rdi_40 = ctxb(ctx, (0x2ee0 + ((rdx_35 and 255))))
var rdx_38 = (st[104] and 255)
var rdi_46 = st[1304]
var rsi_28 = ctxb(ctx, (0x2ee0 + ((rdi_46 and 255))))
var rax_49 = (rax_45 shl 16)
var rdx_42 = (rdx_38 shl 8)
var rcx_59 = (st[112] and 255)
var rdx_49 = ((rdx_42 xor rax_49) xor rcx_59)
var rcx_60 = st[1680]
var r10_2 = ctxb(ctx, (0x2ee0 + ((rcx_60 and 255))))
var rdx_53 = (rdx_49 shl 8)
var r8_3 = (st[336] and 255)
var r12_3 = (eax ushr 16)
var r12_4 = (r12_3 and 255)
var rbx_10 = ((r8_2 xor rbx_8) xor 77)
var r12_5 = (r12_4 xor 246)
var rbx_11 = t4(ctx, 14672, rbx_10)
var rbx_12 = (rbx_11 xor t4(ctx, 12272, r12_5))
var rax_73 = (((((((((rdi_40 shl 8) xor (rsi_14 shl 16)) xor rsi_28)) shl 8) xor rdx_53) xor r10_2) xor r8_3) xor 0x29F2108D)
var rsi_53 = ((rcx_59 xor rsi_28) xor 16)
var rax_75 = (((((((((rdi_40 shl 8) xor (rsi_14 shl 16)) xor rsi_28)) shl 8)) ushr 24) xor (rdx_53 ushr 24)) xor 77)
var rdi_55 = st[64]
return Round1Tail(rdi = rdi_55, rsi = rsi_53, rdx = rax_73, rcx = rcx_60, r8 = r8_3, r9 = rax_44, rax = rax_75, rbx = rbx_12, r10 = r10_2, r11 = eax, r12 = r12_5, r13 = rax_44, r14 = r14, r15 = rcx_29)
}

internal fun round2_sub6400(ctx: CtxTable, st: IntArray, a1: Int, a2: Int, a3: Int, a4: Int, a5: Int, a6: Int, v6: Int, v7: Int, v9: Int, v10: Int, v11: Int, v12: Int, v13: Int, v14: Int): Round2Vars {
var cp12 = IntArray(3)
var v14_2 = (t4(ctx, 19136, v6) xor v7)
var v15 = (((st[1568] xor t4(ctx, 12272, ((((v11 ushr 16)) and 255) xor 197))) xor t4(ctx, 18080, (a2 xor 93))) xor t4(ctx, 19136, ((st[536] ushr 24) xor 115)))
var v16 = ((((st[1704] xor t4(ctx, 12272, ((((st[80] ushr 16)) and 255) xor 209))) xor t4(ctx, 14672, ((((a5 xor v9)) and 255) xor 77))) xor t4(ctx, 18080, (v13 xor 225))) xor t4(ctx, 19136, ((v10 ushr 24) xor 50)))
st[656] = (((v16 ushr 8)) and 255)
st[80] = v16
var v17 = ((st[1552] xor t4(ctx, 12272, ((((a3 ushr 16)) and 255) xor 191))) xor t4(ctx, 19136, ((a6 ushr 24) xor 38)))
var v18 = (t4(ctx, 14672, ((((st[592] xor v12)) and 255) xor 77)) xor v15)
st[536] = (v18 and 255)
st[592] = (((v18 ushr 8)) and 255)
var v19 = (ctxb(ctx, (0x2ee0 + ((st[768] and 255)))) xor 77)
var v20 = (v19 shl 16)
var v21a = (ctxb(ctx, (0x2ee0 + ((st[1648] and 255)))) xor 77)
var v21 = (v21a shl 8)
var v22 = (ctxb(ctx, (0x2ee0 + ((st[1160] and 255)))) xor 77)
var v24 = ((v21 xor v20) xor v22)
var v25 = (v24 shl 8)
var v26 = (ctxb(ctx, (0x2ee0 + ((st[1152] and 255)))) xor 77)
var v28 = ((((v25 xor t4(ctx, 18080, (st[600] xor 37))) xor v14_2) xor v26) xor 0x3F9C9A)
var v29 = (((((t4(ctx, 18080, (st[600] xor 37)) and 255) xor (((((v25 xor v26) xor 26)) - 128))) xor v14_2)) and 255)
var v30 = (((((((t4(ctx, 18080, (st[600] xor 37)) and 0xFFFF) xor (((((v25 xor v26) xor 0x1C9A)) - 0x8000))) xor v14_2)) ushr 8)) and 255)
var v31 = ((t4(ctx, 14672, ((((st[144] xor st[72])) and 255) xor 77)) xor t4(ctx, 18080, (st[616] xor 68))) xor v17)
st[72] = (v31 and 255)
var v32 = ((((st[1760] xor t4(ctx, 12272, ((((v31 ushr 16)) and 255) xor 223))) xor t4(ctx, 14672, ((v16 and 255) xor 14))) xor t4(ctx, 18080, (v30 xor 227))) xor t4(ctx, 19136, ((v18 ushr 24) xor 84)))
var v33 = (((st[1560] xor t4(ctx, 12272, ((((v18 ushr 16)) and 255) xor 85))) xor t4(ctx, 18080, ((((v31 ushr 8)) and 255) xor 89))) xor t4(ctx, 19136, ((v16 ushr 24) xor 58)))
st[144] = (v32 and 255)
var v35 = (((v32 ushr 8)) and 255)
st[648] = v32
var v36 = (t4(ctx, 14672, (v29 xor 40)) xor v33)
st[616] = (v36 and 255)
var v37 = (((st[1720] xor t4(ctx, 12272, ((((v28 ushr 16)) and 255) xor 41))) xor t4(ctx, 18080, (st[656] xor 143))) xor t4(ctx, 19136, ((v31 ushr 24) xor 23)))
var v38 = (ctxb(ctx, (0x2ee0 + ((st[704] and 255)))) xor 77)
var v39 = (ctxb(ctx, (0x2ee0 + ((st[1688] and 255)))) xor 77)
var v40 = (v38 shl 16)
var v41 = (v39 shl 8)
var v43a = (ctxb(ctx, (0x2ee0 + ((st[1120] and 255)))) xor 77)
var v43 = ((v41 xor v40) xor v43a)
var v45 = (ctxb(ctx, (0x2ee0 + ((st[1248] and 255)))) xor 77)
var v47 = (t4(ctx, 14672, (st[536] xor 101)) xor v37)
var v48 = (((((((v43 shl 8) xor t4(ctx, 12272, ((((st[80] ushr 16)) and 255) xor 188))) xor t4(ctx, 14672, (st[72] xor 245))) xor t4(ctx, 18080, (st[592] xor 203))) xor t4(ctx, 19136, ((v28 ushr 24) xor 107))) xor v45) xor 0x4B35704F)
var v49 = (v48 and 255)
var v50 = (((v48 ushr 8)) and 255)
var v51 = (((v48 ushr 16)) and 255)
st[72] = ((st[1632] xor t4(ctx, 18080, ((((v36 ushr 8)) and 255) xor 132))) xor t4(ctx, 19136, ((v47 ushr 24) xor 91)))
var v52 = (ctxb(ctx, (0x2ee0 + ((st[880] and 255)))) xor 77)
var v53 = (ctxb(ctx, (0x2ee0 + ((st[1752] and 255)))) xor 77)
var v54 = (v52 shl 16)
var v55 = (v53 shl 8)
var v57a = (ctxb(ctx, (0x2ee0 + ((st[1136] and 255)))) xor 77)
var v57 = ((v55 xor v54) xor v57a)
var v58 = (v57 shl 8)
var v59a = (ctxb(ctx, (0x2ee0 + ((st[1256] and 255)))) xor 77)
var v62 = (((((v58 xor t4(ctx, 12272, ((((v36 ushr 16)) and 255) xor 4))) xor t4(ctx, 14672, ((v47 and 255) xor 125))) xor t4(ctx, 19136, ((v48 ushr 24) xor 32))) xor v59a) xor 0xE982105)
var v63 = (((v47 ushr 8)) and 255)
var v64 = ((st[1416] xor t4(ctx, 12272, ((((v47 ushr 16)) and 255) xor 209))) xor t4(ctx, 19136, ((v32 ushr 24) xor 84)))
var v65 = (t4(ctx, 18080, (v35 xor 13)) xor v62)
var v66 = (v65 and 255)
st[600] = (((v65 ushr 8)) and 255)
var v67 = ((((st[1384] xor t4(ctx, 12272, ((((st[648] ushr 16)) and 255) xor 239))) xor t4(ctx, 14672, (v49 xor 253))) xor t4(ctx, 18080, (v63 xor 216))) xor t4(ctx, 19136, ((v36 ushr 24) xor 60)))
var v68 = (ctxb(ctx, (0x2ee0 + ((st[1728] and 255)))) xor 77)
var v69a = (ctxb(ctx, (0x2ee0 + ((st[688] and 255)))) xor 77)
var v69 = (v69a shl 16)
var v70 = (v68 shl 8)
var v73 = (ctxb(ctx, (0x2ee0 + ((st[1104] and 255)))) xor 77)
var v74 = ((v70 xor v69) xor v73)
var v75 = (v74 shl 8)
var v76a = (ctxb(ctx, (0x2ee0 + ((st[1144] and 255)))) xor 77)
var v77 = ((t4(ctx, 14672, (st[616] xor 50)) xor t4(ctx, 18080, (v50 xor 15))) xor v64)
var v78 = ((st[72] xor t4(ctx, 12272, (v51 xor 35))) xor t4(ctx, 14672, (st[144] xor 178)))
var v79 = ((((((v75 xor t4(ctx, 12272, ((((v67 ushr 16)) and 255) xor 42))) xor t4(ctx, 14672, ((v78 and 255) xor 80))) xor t4(ctx, 18080, ((((v77 ushr 8)) and 255) xor 147))) xor t4(ctx, 19136, ((v65 ushr 24) xor 101))) xor v76a) xor 0x767BE3DA)
var v80 = (v77 and 255)
var v82 = (((st[1512] xor t4(ctx, 12272, ((((v77 ushr 16)) and 255) xor 136))) xor t4(ctx, 18080, ((((v78 ushr 8)) and 255) xor 139))) xor t4(ctx, 19136, ((v67 ushr 24) xor 73)))
var v83 = ((st[1536] xor t4(ctx, 12272, ((((v65 ushr 16)) and 255) xor 142))) xor t4(ctx, 19136, ((v78 ushr 24) xor 110)))
st[680] = v79
st[536] = (v79 and 255)
st[72] = (((v79 ushr 8)) and 255)
st[80] = v79
var v84 = (t4(ctx, 18080, ((((v67 ushr 8)) and 255) xor 237)) xor v83)
var v85 = (t4(ctx, 14672, (v66 xor 183)) xor v82)
var v86 = (((v78 ushr 16)) and 255)
var v87 = (((st[1480] xor t4(ctx, 14672, ((v67 and 255) xor 111))) xor t4(ctx, 18080, (st[600] xor 94))) xor t4(ctx, 19136, ((v77 ushr 24) xor 83)))
var v88 = (((v85 ushr 16)) and 255)
st[720] = (v85 and 255)
st[624] = (((v85 ushr 8)) and 255)
st[144] = v85
var v89 = (t4(ctx, 14672, (v80 xor 13)) xor v84)
var v90 = (t4(ctx, 12272, (v86 xor 250)) xor v87)
st[616] = (v90 and 255)
st[648] = (((v90 ushr 8)) and 255)
st[640] = (v89 and 255)
st[656] = (((v89 ushr 8)) and 255)
var v92 = (ctxb(ctx, (0x2ee0 + ((st[1664] and 255)))) xor 77)
var v93a = (ctxb(ctx, (0x2ee0 + ((st[848] and 255)))) xor 77)
var v93 = (v93a shl 16)
var v94 = (v92 shl 8)
var v85lo = (ctxb(ctx, (0x2ee0 + ((st[976] and 255)))) xor 77)
var v97 = (ctxb(ctx, (0x2ee0 + ((st[832] and 255)))) xor 77)
var v98 = ((v94 xor v93) xor v97)
var v99 = (v98 shl 8)
var v100a = (ctxb(ctx, (0x2ee0 + ((st[744] and 255)))) xor 77)
var v101 = t4(ctx, 12272, ((((v89 ushr 16)) and 255) xor 117))
var v102 = (v101 and 1)
var v104 = (((v102 xor (0xFFFFFFFEL.toInt()))) + 0x2C2A63E0)
var X = ctxb(ctx, (0x2ee0 + ((st[968] and 255))))
st[600] = ((((X ushr 7)) shl 7) or ((X xor 77)))
st[592] = ((((v85lo xor 107)) shl 16) - 0x6B0000)
var v85_2 = (st[80] ushr 24)
var v105 = (st[680] ushr 16)
st[144] = ((st[144] ushr 24) xor 84)
st[80] = (v85_2 xor 29)
st[72] = (st[72] xor 156)
st[680] = ((((v90 ushr 16)) and 255) xor 19)
var v106 = ((v89 ushr 24) xor 30)
var v107 = ((st[1592] xor t4(ctx, 19136, ((v90 ushr 24) xor 44))) xor 0x4CAEE99A)
var v109 = (((1 - v102)) and v107)
var v110 = (0x2C2A63E0 - v102)
if ((v109 != ((((v109 and 0x700AC381)) shl 1)))) {
v110 = v104
}
var v111 = (((st[1544] xor t4(ctx, 12272, ((v105 and 255) xor 109))) xor t4(ctx, 18080, (st[624] xor 93))) xor t4(ctx, 19136, v106))
var v112 = (((((v99 xor t4(ctx, 12272, (v88 xor 141))) xor t4(ctx, 14672, (st[640] xor 178))) xor t4(ctx, 19136, st[80])) xor v100a) xor 0x5E27D07A)
var v113 = (((((v101 and (0xFFFFFFFEL.toInt())) xor ((((v107 + v110) - (((((v107 shl 1) + (v110 shl 1)) - 0x5854C7BE)) and (0xD1231AA6L.toInt()))) + 0x3C672974))) xor t4(ctx, 14672, (st[720] xor 172))) xor t4(ctx, 18080, st[72])) xor 0xEC2C248)
st[80] = (((v113 ushr 8)) and 255)
var v115 = (t4(ctx, 18080, (st[648] xor 176)) xor v112)
var v116 = (t4(ctx, 14672, (st[616] xor 25)) xor v111)
var v117 = ((st[1368] xor t4(ctx, 12272, st[680])) xor t4(ctx, 19136, st[144]))
var v118 = (v116 and 255)
st[72] = v116
st[648] = (((v116 ushr 8)) and 255)
var v119 = ((t4(ctx, 14672, (st[536] xor 104)) xor t4(ctx, 18080, (st[656] xor 123))) xor v117)
st[656] = (((v115 ushr 8)) and 255)
var v121 = ((((st[1432] xor t4(ctx, 12272, ((((v115 ushr 16)) and 255) xor 49))) xor t4(ctx, 14672, ((v113 and 255) xor 206))) xor t4(ctx, 18080, ((((v119 ushr 8)) and 255) xor 162))) xor t4(ctx, 19136, ((v116 ushr 24) xor 91)))
var v122 = ((st[1392] xor t4(ctx, 12272, ((((v113 ushr 16)) and 255) xor 14))) xor t4(ctx, 19136, ((v119 ushr 24) xor 15)))
st[144] = v121
var v123 = (v121 and 255)
var v124 = (((v121 ushr 8)) and 255)
st[616] = v121
var v125 = ((t4(ctx, 14672, ((v115 and 255) xor 200)) xor t4(ctx, 18080, (st[648] xor 147))) xor v122)
st[536] = (v125 and 255)
var v126 = (((v125 ushr 16)) and 255)
st[680] = (((v125 ushr 8)) and 255)
var v121_2 = (ctxb(ctx, (0x2ee0 + ((st[1640] and 255)))) xor 77)
var v128 = (((st[592] + 0x1F6B0000)) xor 0x1F6B0000)
var v121_3 = (v121_2 shl 8)
var v129 = (ctxb(ctx, (0x2ee0 + ((st[784] and 255)))) xor 77)
var v130 = ((v121_3 or v129) or ((((((v128 xor 0xCC30000)) + 0xA219)) xor 0xCC3A219)))
var v131 = (v130 shl 8)
var v132a = (ctxb(ctx, (0x2ee0 + ((st[1048] and 255)))) xor 77)
var v133 = ((((((v131 xor t4(ctx, 12272, ((((v119 ushr 16)) and 255) xor 68))) xor t4(ctx, 14672, (v118 xor 53))) xor t4(ctx, 18080, (st[80] xor 195))) xor t4(ctx, 19136, ((v115 ushr 24) xor 53))) xor v132a) xor 0x73A6AD9D)
st[640] = (((v133 ushr 8)) and 255)
var v134 = ((((st[1624] xor t4(ctx, 12272, ((((st[72] ushr 16)) and 255) xor 23))) xor t4(ctx, 14672, ((v119 and 255) xor 157))) xor t4(ctx, 18080, (st[656] xor 175))) xor t4(ctx, 19136, ((v113 ushr 24) xor 107)))
var v135 = ((t4(ctx, 14672, ((v133 and 255) xor 47)) xor t4(ctx, 18080, (v124 xor 22))) xor t4(ctx, 19136, ((v125 ushr 24) xor 58)))
st[656] = v135
var v121_5 = t4(ctx, 12272, ((((v134 ushr 16)) and 255) xor 223))
st[592] = v121_5
var v136 = ((st[1528] xor v121_5) xor v135)
st[72] = v136
st[648] = (v136 and 255)
st[728] = (((v136 ushr 8)) and 255)
st[720] = v136
var v121_6 = (ctxb(ctx, (0x2ee0 + ((st[856] and 255)))) xor 77)
var v137 = (ctxb(ctx, (0x2ee0 + ((st[1656] and 255)))) xor 77)
var v121_7 = (v121_6 shl 16)
var v138 = (v137 shl 8)
var v140 = (ctxb(ctx, (0x2ee0 + ((st[864] and 255)))) xor 77)
var v141 = ((v138 xor v121_7) xor v140)
var v142 = (v141 shl 8)
var v143 = (ctxb(ctx, (0x2ee0 + ((st[808] and 255)))) xor 77)
var v145 = (((t4(ctx, 12272, (v126 xor 118)) xor t4(ctx, 14672, (v123 xor 108))) xor t4(ctx, 18080, ((((v134 ushr 8)) and 255) xor 109))) xor t4(ctx, 19136, ((v133 ushr 24) xor 24)))
st[752] = v145
var v121_10 = (((v142 xor v143) xor v145) xor 0x6F83A9D4)
st[816] = v121_10
st[624] = ((((((((v142 xor v143) xor 84)) - 128)) xor v145)) and 255)
st[792] = ((((((((((v142 xor v143) xor 0x29D4)) - 0x8000)) xor v145)) ushr 8)) and 255)
st[80] = v121_10
var v146 = t4(ctx, 18080, (st[680] xor 155))
var v147 = t4(ctx, 18080, (st[640] xor 210))
var v121_11 = (((st[600] and 255)) shl 16)
var v148a = (ctxb(ctx, (0x2ee0 + ((st[1768] and 255)))) xor 77)
var v148 = (v148a shl 8)
var v150 = (ctxb(ctx, (0x2ee0 + ((st[800] and 255)))) xor 77)
var v151 = ((v148 xor v121_11) xor v150)
var v152 = (((ctxb(ctx, (0x2ee0 + ((st[920] and 255)))) xor 19)) - 94)
var v153 = (ctxb(ctx, (0x2ee0 + ((st[1056] and 255)))) xor 77)
var v155 = (t4(ctx, 12272, ((((st[144] ushr 16)) and 255) xor 191)) xor t4(ctx, 19136, ((v134 ushr 24) xor 24)))
var v156 = ((t4(ctx, 12272, ((((v133 ushr 16)) and 255) xor 176)) xor t4(ctx, 14672, ((v134 and 255) xor 128))) xor t4(ctx, 19136, ((st[616] ushr 24) xor 7)))
var v158 = ((st[1360] xor v146) xor v156)
st[144] = v158
var v159 = ((st[1456] xor v146) xor v156)
var v121_13 = ((st[1440] xor v147) xor v155)
var v160 = (v147 and 0x4000000)
var v161 = (st[1408] xor v155)
var v162 = (v160 and ((v161 xor 0x40000000)))
st[600] = (v152 shl 16)
var v163 = (st[536] xor 254)
st[872] = ((((v153 xor 136)) shl 16) - 0x880000)
var v164 = (v151 shl 8)
var v165 = t4(ctx, 14672, v163)
st[616] = v165
var v166 = (st[720] ushr 16)
st[72] = ((st[72] ushr 24) xor 17)
var v167 = (v121_13 xor v165)
st[824] = ((v158 ushr 24) xor 30)
st[80] = (st[80] ushr 16)
st[944] = (st[144] ushr 16)
var v169 = (v162 == ((v162 shl 1)))
var v170 = (v160 + 0x749E7A7)
if ((!v169)) {
v170 = (0x749E7A7 - v160)
}
st[640] = v159
st[536] = (v159 and 255)
st[912] = (((v159 ushr 8)) and 255)
var v171 = ((((v147 and (0xFBFFFFFFL.toInt())) xor ((((v170 + ((v161 xor 0x439AFBDB))) - (((((v170 shl 1) + (((v161 xor 0x439AFBDB)) shl 1)) - 0xE93CF4E)) and (0x9298E69CL.toInt()))) + 0x42028BA7))) xor st[616]) xor 0x5B24BB10)
st[720] = (((((st[616] and 255) xor (((((v147 and (0xFBFFFFFFL.toInt())) xor 0x51C08C90)) - 128))) xor ((((v170 + ((v161 xor 219))) - (((((v170 shl 1) + (((v161 xor 219)) shl 1)) - 78)) and 156)) - 89)))) and 255)
st[664] = v167
st[616] = (((v167 ushr 8)) and 255)
var v172 = st[144]
var v173 = (((t4(ctx, 12272, ((v166 and 255) xor 245)) xor t4(ctx, 14672, ((v172 and 255) xor 58))) xor t4(ctx, 18080, ((((v171 ushr 8)) and 255) xor 138))) xor t4(ctx, 19136, ((st[816] ushr 24) xor 4)))
st[816] = (((v172 ushr 8)) and 255)
var v174 = (ctxb(ctx, (0x2ee0 + ((st[904] and 255)))) xor 77)
var v176 = (((v164 xor st[752]) xor v174) xor 0x520EDFF7)
st[752] = v176
st[960] = (v176 and 255)
st[680] = v176
st[952] = (((v176 ushr 8)) and 255)
st[144] = ((st[1576] xor t4(ctx, 18080, (st[728] xor 23))) xor t4(ctx, 19136, st[824]))
cp12 = intArrayOf(st[72], st[592], st[656])
var v177 = (ctxb(ctx, (0x2ee0 + ((st[1784] and 255)))) xor 77)
var v178 = (((st[872] + 0x3880000)) xor 0x3880000)
var v179 = (v177 shl 8)
var v181 = (ctxb(ctx, (0x2ee0 + ((st[1168] and 255)))) xor 77)
var v182 = ((v179 or v181) or ((((((v178 xor 0x2F6F0000)) + 0x1615)) xor 0x2F6F1615)))
var v183 = (v182 shl 8)
var v185 = (ctxb(ctx, (0x2ee0 + ((st[1064] and 255)))) xor 77)
var v187 = (((v183 xor v173) xor v185) xor 0x176239CE)
var v188 = (((st[1328] xor t4(ctx, 12272, ((st[944] and 255) xor 221))) xor t4(ctx, 18080, (st[792] xor 214))) xor t4(ctx, 19136, ((v171 ushr 24) xor 48)))
st[592] = v187
st[72] = (((((v182 and 0xFFFFFF) xor (v173 ushr 8)) xor 57)) and 255)
st[656] = v187
var v189 = (t4(ctx, 14672, (st[648] xor 220)) xor v188)
st[648] = (v189 and 255)
st[728] = (((v189 ushr 8)) and 255)
return Round2Vars(cp12 = cp12, v171 = v171, v187 = v187, v189 = v189)
}

internal fun round3_sub8000(ctx: CtxTable, st: IntArray, a2: Int, a3: Int, a4: Int, a5: Int, a6: Int, v6: Int, v8: Int, v9: Int, v10: Int, v11: Int, v12: Int): Round3Vals {
var v13 = (t4(ctx, 14672, (a2 xor 102)) xor v9)
var v14 = (t4(ctx, 14672, (st[960] xor 69)) xor v6)
st[624] = v14
st[960] = (v14 and 255)
st[912] = (((v14 ushr 8)) and 255)
var v16 = (t4(ctx, 18080, (st[816] xor 193)) xor v13)
var v17 = ((((st[1448] xor t4(ctx, 12272, ((((a6 ushr 16)) and 255) xor 57))) xor t4(ctx, 14672, (a4 xor 147))) xor t4(ctx, 18080, (st[952] xor 160))) xor t4(ctx, 19136, ((st[664] ushr 24) xor 94)))
var v18 = ((st[144] xor t4(ctx, 12272, ((st[80] and 255) xor 149))) xor t4(ctx, 14672, (st[720] xor 223)))
st[144] = v18
var v19 = (((st[216] xor t4(ctx, 12272, ((((v18 ushr 16)) and 255) xor 117))) xor t4(ctx, 18080, (st[72] xor 70))) xor t4(ctx, 19136, ((a3 ushr 24) xor 84)))
var v20 = ((((st[200] xor t4(ctx, 12272, ((((v12 ushr 16)) and 255) xor 196))) xor t4(ctx, 14672, (v10 xor 124))) xor t4(ctx, 18080, ((((st[144] ushr 8)) and 255) xor 173))) xor t4(ctx, 19136, ((v16 ushr 24) xor 21)))
var v21 = ((t4(ctx, 12272, ((((st[752] ushr 16)) and 255) xor 24)) xor t4(ctx, 19136, ((st[640] ushr 24) xor 47))) xor v11)
st[80] = v21
st[640] = (v21 and 255)
var v22 = (((v21 ushr 8)) and 255)
st[664] = v16
var v24 = (v16 and 255)
st[720] = (((v16 ushr 8)) and 255)
var v25 = (ctxb(ctx, (((st[1000] and 255) + 0x2EE0))) xor 77)
var v26 = (ctxb(ctx, (((st[1776] and 255) + 0x2EE0))) xor 77)
var v27 = (v25 shl 16)
var v28 = (v26 shl 8)
var v30e = (ctxb(ctx, (((st[1264] and 255) + 0x2EE0))) xor 77)
var v30 = ((v28 xor v27) xor v30e)
var v31 = (v30 shl 8)
var v32 = (ctxb(ctx, (((st[1272] and 255) + 0x2EE0))) xor 77)
var v34 = ((((((v31 xor t4(ctx, 12272, (v8 xor 132))) xor t4(ctx, 14672, (st[536] xor 79))) xor t4(ctx, 18080, (st[616] xor 164))) xor t4(ctx, 19136, ((st[680] ushr 24) xor 57))) xor v32) xor 0x60E5E5A6)
var inner = ((((((((((v31 xor v32) xor 38)) - 128)) and 255) xor (t4(ctx, 12272, (v8 xor 132)) and 255)) xor (t4(ctx, 14672, (st[536] xor 79)) and 255)) xor (t4(ctx, 18080, (st[616] xor 164)) and 255)) xor (t4(ctx, 19136, ((st[680] ushr 24) xor 57)) and 255))
st[72] = ((((st[200] xor t4(ctx, 12272, ((((v17 ushr 16)) and 255) xor 215))) xor t4(ctx, 14672, (inner xor 20))) xor t4(ctx, 18080, (v22 xor 181))) xor t4(ctx, 19136, ((v14 ushr 24) xor 93)))
var v35 = st[1424]
var v36 = (st[144] and 255)
var v37 = st[144]
st[144] = (((t4(ctx, 12272, ((((v34 ushr 16)) and 255) xor 243)) xor t4(ctx, 18080, (st[912] xor 39))) xor t4(ctx, 19136, ((v21 ushr 24) xor 13))) xor v35)
var v38 = (t4(ctx, 14672, (st[960] xor 200)) xor t4(ctx, 18080, ((((v34 ushr 8)) and 255) xor 154)))
var v39 = ((t4(ctx, 12272, ((((st[656] ushr 16)) and 255) xor 116)) xor t4(ctx, 19136, ((v37 ushr 24) xor 93))) xor v35)
var v40 = (v17 and 255)
var v41 = (((v17 ushr 8)) and 255)
var v43 = (((st[600] - 0x26A20000)) xor (0xD95E0000L.toInt()))
var v44_ = (ctxb(ctx, (((st[1800] and 255) + 0x2EE0))) xor 77)
var v44 = (v44_ shl 8)
var v46 = (ctxb(ctx, (((st[1024] and 255) + 0x2EE0))) xor 77)
var v47 = ((v44 or v46) or ((((((v43 xor 0x134D0000)) + 0x894C)) xor 0x134D894C)))
var v48 = (v47 shl 8)
var v50 = (ctxb(ctx, (((st[896] and 255) + 0x2EE0))) xor 77)
var v53 = (((((v48 xor t4(ctx, 14672, (v36 xor 246))) xor t4(ctx, 18080, (st[728] xor 124))) xor t4(ctx, 19136, ((st[592] ushr 24) xor 124))) xor v50) xor 0x66DF5819)
var v54 = (((((v48 xor t4(ctx, 12272, ((((st[624] ushr 16)) and 255) xor 239))) xor t4(ctx, 18080, (v41 xor 251))) xor t4(ctx, 19136, ((v34 ushr 24) xor 11))) xor v50) xor 0x66DF5819)
var v55 = ((st[216] xor t4(ctx, 19136, ((v17 ushr 24) xor 15))) xor 0x46AEA1)
var v56 = (t4(ctx, 12272, ((((st[80] ushr 16)) and 255) xor 112)) xor 0x2F5CCE55)
var v58 = (st[144] xor t4(ctx, 14672, (v40 xor 56)))
var v60 = (t4(ctx, 14672, (v24 xor 191)) xor v19)
var v61 = ((t4(ctx, 14672, (st[648] xor 158)) xor t4(ctx, 18080, (st[720] xor 151))) xor v39)
var v63 = (t4(ctx, 12272, ((((st[664] ushr 16)) and 255) xor 163)) xor v53)
var v64 = (t4(ctx, 14672, (st[640] xor 40)) xor v54)
var v65 = ((((st[72] xor v20) xor 0x31D443C4)) + ((st[72] xor 0x4AB8AF80)))
var A68 = ((((v63 xor v64) xor 0x482D8CA3)) + ((v64 xor 0xDC927AB)))
var v70 = ((((0 - (((((0x5E8B473E * v65) + (0x5E8B473E * ((v20 xor (0xB547507FL.toInt()))))) - 0x2174B8C2)) and 0x54603596)) - ((0x50BA5C61 * v65))) - ((0x50BA5C61 * ((v20 xor (0xB547507FL.toInt())))))) - 0x268A4196)
var C71 = ((((((((((v55 + v56) - ((((v55 and v56)) shl 1))) - ((((((v55 shl 1) + (v56 shl 1)) - ((((v55 and v56)) shl 2))) - (0x80000000L.toInt()))) and 0x2492A88C)) + 0x12495446)) xor v38) xor v60) xor (0xC81D1646L.toInt()))) + ((((((((v55 + v56) - ((((v55 and v56)) shl 1))) - ((((((v55 shl 1) + (v56 shl 1)) - ((((v55 and v56)) shl 2))) - (0x80000000L.toInt()))) and 0x2492A88C)) + 0x12495446)) xor v38) xor 0x304816C7)))
var v73 = ((((0x46E2AE9A * (((((((((v58 xor v61) xor 0x686D45AE)) + ((v58 xor 0x38F593ED))) + ((v61 xor (0xC70A6C12L.toInt())))) + 1)) and (0xDEFDFEBAL.toInt())))) - (((((0x46E2AE9A * (((((((((v58 xor v61) xor 0x686D45AE)) + ((v58 xor 0x38F593ED))) + ((v61 xor (0xC70A6C12L.toInt())))) + 1)) xor 0x5EFDFEBA))) - ((0x723AA2CC * (((((((((v58 xor v61) xor 0x686D45AE)) + ((v58 xor 0x38F593ED))) + ((v61 xor (0xC70A6C12L.toInt())))) + 1)) and (0xDEFDFEBAL.toInt())))))) + 0x7BDE581C)) and (0xDE38E6A0L.toInt()))) - ((0x5C8EA8B3 * (((((((((v58 xor v61) xor 0x686D45AE)) + ((v58 xor 0x38F593ED))) + ((v61 xor (0xC70A6C12L.toInt())))) + 1)) xor 0x5EFDFEBA))))) - 0x52F460A2)
var v74 = ((((((0x5DB1C2B7 - ((0x724B610A * ((A68 and (0xF5B3FF42L.toInt())))))) - ((((((0x1B693DEC * ((A68 and (0xF5B3FF42L.toInt())))) - ((0x724B610A * ((A68 xor 0x75B3FF42))))) - ((0x724B610A * ((v63 xor (0xF236D854L.toInt())))))) + 0x6CA998A)) and 0x3498EBE4)) - ((0x3925B085 * ((A68 xor 0x75B3FF42))))) - ((0x3925B085 * ((v63 xor (0xF236D854L.toInt()))))))) xor v73)
var Q76 = (((((0x2224B987 * C71) + (0x2224B987 * ((v60 xor (0xF2E4DD8AL.toInt()))))) + ((v74 xor 0x755006A2))) - ((v70 xor (0xD5CFE534L.toInt())))) + 0x2224B986)
var v76 = ((((Q76 and (0xFF97FBB7L.toInt()))) shl 1) + ((Q76 xor 0x7F97FBB7)))
var R77 = (v73 xor 0x6F1C7350)
var v77 = (((((((((0x2224B987 * C71) + (0x2224B987 * ((v60 xor (0xF2E4DD8AL.toInt()))))) + R77) - ((((((0x4449730E * C71) + (0x4449730E * ((v60 xor (0xF2E4DD8AL.toInt()))))) + (R77 shl 1)) + 0x4449730E)) and (0xF7C8BC42L.toInt()))) - 0x61F6E858)) xor v70) xor v74) xor 0x24844248)
var S78 = (v77 + (((v70 xor v74) xor 0x5F601C69)))
var v79 = ((((v76 - ((((((v76 shl 1) - ((((S78 and (0xDEAF75E7L.toInt()))) shl 2))) - ((((S78 xor 0x5EAF75E7)) shl 1))) - 0x41D10BA0)) and (0xF5AA9D60L.toInt()))) - ((((S78 and (0xDEAF75E7L.toInt()))) shl 1))) - ((S78 xor 0x5EAF75E7))) + 0x59ECC8E0)
var v80 = (v79 xor v64)
st[144] = ((((((((v76 - ((((((v76 shl 1) - ((((S78 and (0xDEAF75E7L.toInt()))) shl 2))) - ((((S78 xor 0x5EAF75E7)) shl 1))) + 96)) and 96)) - ((((S78 and (0xDEAF75E7L.toInt()))) shl 1))) - ((S78 xor 0x5EAF75E7))) - 32)) xor v64)) and 255)
st[536] = ((((((((((v76 - ((((((v76 shl 1) - ((((S78 and (0xDEAF75E7L.toInt()))) shl 2))) - ((((S78 xor 0x5EAF75E7)) shl 1))) - 0xBA0)) and 0x9D60)) - ((((S78 and (0xDEAF75E7L.toInt()))) shl 1))) - ((S78 xor 0x5EAF75E7))) - 0x3720)) xor v64)) ushr 8)) and 255)
st[80] = v80
var V81 = (v77 + ((v79 xor (0x852AB14FL.toInt()))))
var v81 = ((V81 - ((((V81 shl 1) + 2)) and (0x856BCD44L.toInt()))) + 0x42B5E6A3)
var W82 = (v77 + ((v79 xor 79)))
var v82 = ((((((W82 - ((((W82 shl 1) + 2)) and 68)) - 93)) xor v58)) and 255)
st[592] = (((((v81 xor v58)) ushr 8)) and 255)
var v83 = (v81 xor v58)
var v84 = ((((((((v81 xor 0x42B5E6A2)) + ((v70 xor (0xD5CFE534L.toInt())))) - ((((((((((v81 xor 0x42B5E6A2)) shl 1) + (((v70 xor (0xD5CFE534L.toInt()))) shl 1)) - ((0x4449730E * C71))) - ((v76 shl 1))) - ((0x4449730E * ((v60 xor (0xF2E4DD8AL.toInt())))))) - 0x45197B9E)) and (0xB83FD2B4L.toInt()))) - ((0x2224B987 * C71))) - v76) - ((0x2224B987 * ((v60 xor (0xF2E4DD8AL.toInt())))))) - 0x466CD475)
var v85 = (((((((((S78 and (0xDEAF75E7L.toInt()))) shl 1) + ((S78 xor 0x5EAF75E7))) + ((v84 xor (0xA3E016A5L.toInt())))) - ((((((((S78 and (0xDEAF75E7L.toInt()))) shl 2) + (((S78 xor 0x5EAF75E7)) shl 1)) + (((v84 xor (0xA3E016A5L.toInt()))) shl 1)) + 0x42A11434)) and (0xC3F87424L.toInt()))) + 0x34CC42C)) xor st[72])
st[72] = (v85 and 255)
st[600] = (((v85 ushr 8)) and 255)
var v86 = (((((((v55 + v56) - ((((v55 and v56)) shl 1))) - ((((((v55 shl 1) + (v56 shl 1)) - ((((v55 and v56)) shl 2))) - (0x80000000L.toInt()))) and 0x2492A88C)) + 0x12495446)) xor v38) xor v84)
var v87 = (v86 and 255)
var v88 = (t4(ctx, 13328, ((v80 ushr 24) xor 52)) xor t4(ctx, 20208, ((((v86 ushr 8)) and 255) xor 116)))
var v89 = (ctxb(ctx, (((st[1016] and 255) + 0x2EE0))) xor 77)
var v90 = (v89 shl 16)
var v92_ = (ctxb(ctx, (((st[1888] and 255) + 0x2EE0))) xor 77)
var v92 = (v92_ shl 8)
var v93 = (ctxb(ctx, (((st[1496] and 255) + 0x2EE0))) xor 77)
var v95 = ((v92 xor v90) xor v93)
var v96 = (v95 shl 8)
var v97 = (ctxb(ctx, (((st[1352] and 255) + 0x2EE0))) xor 77)
var t_v99_1 = t4(ctx, 15728, ((((v85 ushr 16)) and 255) xor 253))
var t_v99_2 = t4(ctx, 17040, (v82 xor 241))
var v99 = (((((v96 xor t_v99_1) xor t_v99_2) xor v88) xor v97) xor 0x66D9AF56)
var v82_2 = ((((((v99 ushr 16)) and 255) xor st[400])) and 255)
var v100 = (ctxb(ctx, (((st[1072] and 255) + 0x2EE0))) xor 77)
var v101 = (ctxb(ctx, (((st[1792] and 255) + 0x2EE0))) xor 77)
var v102 = (v100 shl 16)
var v103 = (v101 shl 8)
var v105a = (ctxb(ctx, (((st[1400] and 255) + 0x2EE0))) xor 77)
var v105 = ((v103 xor v102) xor v105a)
var v106 = (v105 shl 8)
var v108 = (ctxb(ctx, (((st[1296] and 255) + 0x2EE0))) xor 77)
var v110 = ((((((v106 xor t4(ctx, 13328, ((v83 ushr 24) xor 228))) xor t4(ctx, 15728, ((((st[80] ushr 16)) and 255) xor 160))) xor t4(ctx, 17040, (v87 xor 122))) xor t4(ctx, 20208, (st[600] xor 26))) xor v108) xor 0x14D1BB74)
var v111 = (((t4(ctx, 13328, ((v85 ushr 24) xor 131)) xor t4(ctx, 15728, ((((v86 ushr 16)) and 255) xor 58))) xor t4(ctx, 17040, (st[144] xor 224))) xor t4(ctx, 20208, (st[592] xor 235)))
var v112 = (((t4(ctx, 13328, ((v86 ushr 24) xor 117)) xor t4(ctx, 15728, ((((v83 ushr 16)) and 255) xor 167))) xor t4(ctx, 17040, (st[72] xor 31))) xor t4(ctx, 20208, (st[536] xor 56)))
var pt0 = (ctxb(ctx, (0x5300 + ((((st[376] and 255) xor (v99 ushr 24)) xor 14)))) xor 118)
var v113 = ctxb(ctx, (((st[1240] and 255) + 0x2EE0)))
st[144] = ctxb(ctx, (((st[1472] and 255) + 0x2EE0)))
var v114 = ctxb(ctx, (((st[1600] and 255) + 0x2EE0)))
var v115 = ctxb(ctx, (((st[1904] and 255) + 0x2EE0)))
var v116 = ctxb(ctx, (((st[1920] and 255) + 0x2EE0)))
st[72] = ctxb(ctx, (((st[1376] and 255) + 0x2EE0)))
var v117 = ctxb(ctx, (((st[1856] and 255) + 0x2EE0)))
var v118 = ctxb(ctx, (((st[840] and 255) + 0x2EE0)))
var v126 = ((((((((v115 shl 8) xor (v118 shl 16)) xor v116)) shl 8) xor v112) xor v117) xor 0x1DA80A92)
var v132 = (((v114 shl 8) xor (v113 shl 16)) xor 0x4D4D00)
var st48x = (st[72] xor 77)
var v133 = (((((((st48x xor 175)) + 0x2E7F0B00)) xor 0x2E7F0BAF)) or v132)
var v134 = (v133 shl 8)
var st90x = (st[144] xor 77)
var v135 = (v134 or ((((((st90x xor 74)) + 0x58DE3E00)) xor 0x58DE3E4A)))
var v136 = ((v111 xor v135) xor 0x59F80B3)
var pt = arrayOf(
    TupleUint32Uint8(st[120], u8i(pt0)),
    TupleUint32Uint8(st[560], u8i((ctxb(ctx, (0x5300 + ((v82_2 xor 147)))) xor 118))),
    TupleUint32Uint8(st[152], u8i((ctxb(ctx, (0x5300 + ((((st[280] and 255) xor (((((((t_v99_1 ushr 8) xor (t_v99_2 ushr 8)) xor (v88 ushr 8)) xor v93) xor 175)) and 255)) xor 35)))) xor 118))),
    TupleUint32Uint8(st[528], u8i((ctxb(ctx, (0x5300 + ((((st[992] and 255) xor ((((((t_v99_1 xor t_v99_2) xor v88) xor v97) xor 86)) and 255)) xor 44)))) xor 118))),
    TupleUint32Uint8(st[408], u8i((ctxb(ctx, (0x5300 + ((((st[352] and 255) xor (v110 ushr 24)) xor 124)))) xor 118))),
    TupleUint32Uint8(st[176], u8i((ctxb(ctx, (0x5300 + ((((((v110 ushr 16)) and 255) xor (st[392] and 255)) xor 155)))) xor 118))),
    TupleUint32Uint8(st[432], u8i((ctxb(ctx, (0x5300 + ((((((v110 ushr 8)) and 255) xor (st[224] and 255)) xor 55)))) xor 118))),
    TupleUint32Uint8(st[608], u8i((ctxb(ctx, (0x5300 + ((((st[288] and 255) xor (v110 and 255)) xor 14)))) xor 118))),
    TupleUint32Uint8(st[544], u8i((ctxb(ctx, (0x5300 + ((((st[256] and 255) xor (v126 ushr 24)) xor 56)))) xor 118))),
    TupleUint32Uint8(st[344], u8i((ctxb(ctx, (0x5300 + ((((((v126 ushr 16)) and 255) xor (st[208] and 255)) xor 175)))) xor 118))),
    TupleUint32Uint8(st[424], u8i((ctxb(ctx, (0x5300 + ((((st[248] and 255) xor (((((v112 ushr 8) xor v116) xor 10)) and 255)) xor 203)))) xor 118))),
    TupleUint32Uint8(st[416], u8i((ctxb(ctx, (0x5300 + ((((st[264] and 255) xor ((((v112 xor v117) xor 146)) and 255)) xor 165)))) xor 118))),
    TupleUint32Uint8(st[448], u8i((ctxb(ctx, (0x5300 + ((((st[240] and 255) xor (v136 ushr 24)) xor 109)))) xor 118))),
    TupleUint32Uint8(st[440], u8i((ctxb(ctx, (0x5300 + ((((((v136 ushr 16)) and 255) xor (st[232] and 255)) xor 213)))) xor 118))),
    TupleUint32Uint8(st[696], u8i((ctxb(ctx, (0x5300 + ((((((v136 ushr 8)) and 255) xor (st[1040] and 255)) xor 12)))) xor 118))),
    TupleUint32Uint8(st[736], u8i((ctxb(ctx, (0x5300 + ((((st[192] and 255) xor ((((v111 xor v135) xor 179)) and 255)) xor 201)))) xor 118))),
)
run {
var dst = (288)
var src = (96)
st[(dst)] = ((st[(dst)] and (0xFFFFFF00L.toInt())) xor (st[(src)] and 255))
}
run {
var dst_2 = (208)
var src_2 = (360)
st[(dst_2)] = ((st[(dst_2)] and (0xFFFFFF00L.toInt())) xor (st[(src_2)] and 255))
}
run {
var dst_3 = (256)
var src_3 = (304)
st[(dst_3)] = ((st[(dst_3)] and (0xFFFFFF00L.toInt())) xor (st[(src_3)] and 255))
}
run {
var dst_4 = (352)
var src_4 = (568)
st[(dst_4)] = ((st[(dst_4)] and (0xFFFFFF00L.toInt())) xor (st[(src_4)] and 255))
}
run {
var dst_5 = (400)
var src_5 = (104)
st[(dst_5)] = ((st[(dst_5)] and (0xFFFFFF00L.toInt())) xor (st[(src_5)] and 255))
}
run {
var dst_6 = (280)
var src_6 = (112)
st[(dst_6)] = ((st[(dst_6)] and (0xFFFFFF00L.toInt())) xor (st[(src_6)] and 255))
}
run {
var dst_7 = (248)
var src_7 = (368)
st[(dst_7)] = ((st[(dst_7)] and (0xFFFFFF00L.toInt())) xor (st[(src_7)] and 255))
}
run {
var dst_8 = (376)
var src_8 = (88)
st[(dst_8)] = ((st[(dst_8)] and (0xFFFFFF00L.toInt())) xor (st[(src_8)] and 255))
}
run {
var dst_9 = (224)
var src_9 = (552)
st[(dst_9)] = ((st[(dst_9)] and (0xFFFFFF00L.toInt())) xor (st[(src_9)] and 255))
}
run {
var dst_10 = (192)
var src_10 = (672)
st[(dst_10)] = ((st[(dst_10)] and (0xFFFFFF00L.toInt())) xor (st[(src_10)] and 255))
}
run {
var dst_11 = (232)
var src_11 = (584)
st[(dst_11)] = ((st[(dst_11)] and (0xFFFFFF00L.toInt())) xor (st[(src_11)] and 255))
}
run {
var dst_12 = (240)
var src_12 = (1088)
st[(dst_12)] = ((st[(dst_12)] and (0xFFFFFF00L.toInt())) xor (st[(src_12)] and 255))
}
run {
var dst_13 = (392)
var src_13 = (512)
st[(dst_13)] = ((st[(dst_13)] and (0xFFFFFF00L.toInt())) xor (st[(src_13)] and 255))
}
run {
var dst_14 = (1040)
var src_14 = (576)
st[(dst_14)] = ((st[(dst_14)] and (0xFFFFFF00L.toInt())) xor (st[(src_14)] and 255))
}
run {
var dst_15 = (992)
var src_15 = (336)
st[(dst_15)] = ((st[(dst_15)] and (0xFFFFFF00L.toInt())) xor (st[(src_15)] and 255))
}
return Round3Vals(pt = pt)
}

