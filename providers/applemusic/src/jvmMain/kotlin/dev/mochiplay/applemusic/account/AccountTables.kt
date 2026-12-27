@file:OptIn(kotlin.ExperimentalUnsignedTypes::class)

package dev.mochiplay.applemusic.account

// Ported verbatim from amcore-hiro-go/account/tables_gen.go (Hiro/Kotone 0.2.0 ADI tables).
/** Store/SAP static tables and the derived SAP decoder constant block. */
object AccountTables {
    val adiArithHashInitial: UIntArray = uintArrayOf(
        0xa68565dcu, 0xc7728228u, 0x6f0d9521u, 0xc9a5d106u, 0xbca9309du, 0xdf9ba1abu, 0x52530915u, 0x6e751411u,
    )

    val adiArithHashRoundConsts: UIntArray = uintArrayOf(
        0x21dc111cu, 0xb76c57c1u, 0x30e73308u, 0x862b5795u, 0x77599cb4u, 0xc03ae423u, 0x56d5b89eu, 0x2866da22u,
        0x9d7c4bfeu, 0x31a60565u, 0x22d50858u, 0x5806ac8eu, 0xec8bbc0du, 0xb1914964u, 0x7cecb88au, 0x8c083ab9u,
        0xd005ff2fu, 0x4418c05du, 0xb6016fd4u, 0x155fd05bu, 0x62cdeef6u, 0xc7e6224cu, 0xb32a3bbfu, 0x7c394219u,
        0x31d26da9u, 0x6620ffc3u, 0xecc8a7c5u, 0x4155ccf8u, 0xee9ad4d6u, 0xde0aefa4u, 0x7ad041aau, 0xff885909u,
        0xb729525fu, 0xa138aa75u, 0x125e51adu, 0x89433297u, 0xe0e7e5afu, 0x50feb64au, 0xfe123e88u, 0xd3f25b07u,
        0x8f758b70u, 0xb1360268u, 0x2b18a51bu, 0x7dde32efu, 0x7c5948d2u, 0x1b97e53du, 0x1a107e97u, 0x5b0b40c3u,
        0x10fb7ee4u, 0xbda3389fu, 0x4f2d6cfeu, 0xde3225acu, 0xa350f5bcu, 0x58c946bbu, 0xf4a9c1f4u, 0x0a22df25u,
        0xf99c3fbbu, 0xb3de00e8u, 0x0d7df081u, 0x3b8b88c2u, 0x6b0cd421u, 0x4473345bu, 0x0c8726e4u, 0x4d6f79bcu,
    )

    val sapInitialKeyStream: UIntArray = uintArrayOf(
        0xb3a7f261u, 0x4a0bdf99u, 0xf5063979u, 0x30c0f293u,
    )

    val sapKeyStreamCoeffs: UIntArray = uintArrayOf(
        0x12f511dfu, 0xc2fecfcbu, 0x75f61b05u, 0x76542129u,
    )

    val sapMacOffsets: IntArray = intArrayOf(
        256, 48, 160, 128, 80, 0, 192, 448,
    )

    val sapMacRawSources: IntArray = intArrayOf(
        544, 260, 296, 156, 548, 264, 300, 400, 552, 268, 32, 404, 556, 128, 36, 408,
        272, 132, 40, 412, 276, 136, 44, 560, 280, 140, 144, 564, 284, 288, 148, 568,
        256, 292, 152, 572,
    )

    val sapPairSources: IntArray = intArrayOf(
        160, 512, 96, 0, 448, 304, 480, 368, 336,
    )

    val sapPairOutputs: IntArray = intArrayOf(
        512, 448, 192, 0, 80, 128, 160, 48, 256,
    )

    val adiEncodedKeyOffsets: ByteArray get() = adiHex("b59b72dc2cc492e9d8be008de43d19c1")

    val adiDecodedKeyOffsets: ByteArray get() = adiHex("00000000000000000000000000000000")

    val adiParamStateData: ByteArray get() = adiHex("9e3f640541418ec49b60c0ceaf779dfe622033652038640a303036346366302000000000000000000000000000000000008a443fbb0994a6e5b681dbdfc0b16830392033342038372035652063332035320a303062be39128f72b01ce3cb8696dcd69240310091ae69ed2ac25c022d990dfaacbea694e44d35c331877c30b79340835fb9cb28281ae5f23dc422422d54d3fdbf20e7c47ec9ffa960d1050505050505050505050505050505050102040810204080010204081020408001020408102040800102040810204080050d7a386e7c0317ceb40c8964abcd20243ba327a9c728709d6d841288c8b098a70126671c0f108239bfbc14afa1459c2435bad3bfa7bbe3bbcd6498a6a075cf4ca582680d7efa1a")

    val adiParamStoreData: ByteArray get() = adiHex("b43501b1d226eb95621897b02ebd69cca304b22662115ce0c8412c4442306c462962e35e2962e35e2962e35e2962e35e851f0b0dbee0a661f52f2427140fcc77135e223a70dbd6c75b017714440ca2ce")

    val adiParamRequestData: ByteArray get() = adiHex("e3cb8696dcd69240310091ae69ed2ac25c022d990dfaacbea694e44d35c331872448637c31d38c499b5b4dc7d3ffa7e3139f71c093e90d9af193571c29648bf181e514eb47e8a5df35713a00434135d782b24e404ac8e82eaa8ffb5286f4a7a9b28145514f5d0b3a3980ee04a35a65753da3564b0a8aa965dfbe5d691dc4a2991f10a42856b4d669d8702013388350e2a46dea0e8d03042d27d08f057e4bf269571b9c5d829290293d712360e834bdfc3a0ba53e660a511cdfd4d024b93a38bc921c7dda19a749a8fb83c76ef8788529b367d998b9e82a37f72be12ba934c43478ae51f283dd4250d01b79292df3aeb6dd4146c4c397d40372ab7fef32a55b7215390c95fb56b554e8f5cca1d09e82e9a8a22e001adbccdbd39c58a05d4bf4b76d4495bd23aa1de7464a956241a716907438280c194f6b8f0baae342da01d97d5b9c0d2343a4f2a1a128e10d95faa90adc8eb099f5e55f7c317d1dbf37c7016a0043bd070143fafb650208a8e56ae98715ba1b1302ba1ba8e56ae9871519808715ba1ba8e56ae91d206ae98715ba1ba8e52240e98715ba1ba8e56a240115ba1ba8e56ae9872d041ba8e56ae98715ba3410e56ae98715ba1ba800b5edd2cd7a7593a51108a9a8540e77711b5f18045fa9a8540e77711b1c20540e77711b5fa9a82110a8540e77711b5fa923400e77711b5fa9a854298077711b5fa9a8540e32021b5fa9a8540e77713c01711b5fa9a8540e770079fd38da80415876041052d4de10ebc13cf507043cf552d4de10ebc10f08f552d4de10ebc13c1402c13cf552d4de10eb1e01ebc13cf552d4de10258010ebc13cf552d4de2640de10ebc13cf552d42c20d4de10ebc13cf552006901ca4277f7812b0501dba587582c88c6cf0b80cfdba587582c88c60e08582c88c6cfdba5871502a587582c88c6cfdb1a40c6cfdba587582c88332088c6cfdba587582c38102c88c6cfdba587583d0487582c88c6cfdba515ba1ba8e56ae987711b5fa9a8540e77ebc13cf552d4de10dba587582c88c6cf127ad36fe41f7e8ab8b198e3e6847349760e1208f779d9c972e428672a6c5fc30f8b9fa4fbc469db6773a9f10813d7aceb95f4c657f2fc44b66c982b8995bea06910ec563ef5ff075898c2d515227b4ce98230287b313d377ec80d7614f0a9c3518a870035bd7b348382ca0fd71c80ab8012e451986215ef02c091b38d9cbe133751ebf62641b44c0f9382b7a0a8cb1c907d28842b9f967c9a1d4f81f548eacf7221b81d4711f41708c8c1e33567cd00a891a527c98c3a870ffec1320038b205a9df0e39f09b4b08b2bc6a86a2c0e1563795020c05f77009cbfeaa78a5bcb3175bad60b9deaaaa8d15d665c629357ea0a16e56fcb8c4523b4430938f67d8444cb52ce20a2bddf27e5e5b8be3a3a00a915632d1f3bfd30fa5")

    val adiProvSeedWorkingBase: ByteArray get() = adiHex("d2d17cdc807700a85456593d31219ee5199ed1bb1ca1e615dc4c00d9889cfc9d1abad564c439bbfa00a133acf9fdc521a2808d9adcd603e1c66d8c02f2a7e5b6")

    val adiProvMixerWorkingBase: ByteArray get() = adiHex("c9e816954d702c67b80728695e1ceceb6220e3161094ba04cab40039adedbb2ce81aeafde157416800ed8d826b843069de7d31fa4b1325c54d177ad2975c81dc")

    val sapKeyMaterialMask: ByteArray get() = adiHex("cf983b55b7be6f56360952d45a9c35a5")

    val sapAESSBox: ByteArray get() = adiHex("637c777bf26b6fc53001672bfed7ab76ca82c97dfa5947f0add4a2af9ca472c0b7fd9326363ff7cc34a5e5f171d8311504c723c31896059a071280e2eb27b27509832c1a1b6e5aa0523bd6b329e32f8453d100ed20fcb15b6acbbe394a4c58cfd0efaafb434d338545f9027f503c9fa851a3408f929d38f5bcb6da2110fff3d2cd0c13ec5f974417c4a77e3d645d197360814fdc222a908846eeb814de5e0bdbe0323a0a4906245cc2d3ac629195e479e7c8376d8dd54ea96c56f4ea657aae08ba78252e1ca6b4c6e8dd741f4bbd8b8a703eb5664803f60e613557b986c11d9ee1f8981169d98e949b1e87e9ce5528df8ca1890dbfe6426841992d0fb054bb16")

    val sapPayloadPadding: ByteArray get() = adiHex("72c4300a3ee81cae1a8cf8")

    val sapProfilePattern: ByteArray get() = adiHex("abcdef")

    val sapMacPairs: ByteArray get() = adiHex("04000b0e")

    val sapMacRows: ByteArray get() = adiHex("01000203")

    val sapMacRcon: ByteArray get() = adiHex("0001020408102040801b36")

    val sapMacDivisors: ByteArray get() = adiHex("071b2f4d091d314f05192d4b")

    val sapMacWidths: ByteArray get() = adiHex("03030501")

    val sapPairPermutation: ByteArray get() = adiHex("0106030800040b0e020d09050a0f0c07")

    val storeKeyOutputMaps: ByteArray get() = adiHex("f003970a9582e0adaea6c73b82472864bff739ba1f979d68ed4fca3a50840442")

    // adiParamEndData = adiParamRequestData[320:948] + 32 trailing bytes (built in init to mirror the Go func).
    val adiParamEndData: ByteArray = ByteArray(660).also {
        adiParamRequestData.copyInto(it, 0, 320, 948)
        adiHex("87fd495171c65b9a871ee16561d68bb832fd8fd54681b8b0af03436181dafc13").copyInto(it, 628)
    }

    val sapAESInvSBox: ByteArray = ByteArray(256).also { inv ->
        sapAESSBox.forEachIndexed { i, v -> inv[v.toInt() and 0xFF] = i.toByte() }
    }

    // Materialized exactly like buildSAPDecoderConstants in tables_gen.go.
    val sapDecoderConstants: ByteArray = run {
        val headerRepeat = adiHex("0ccf73dd2564d2e42b2eac989e831bff")
        val wordBias = adiHex("db150d4d")
        val linearColumn = adiHex("86fae76d0b9ed2af")
        val roundConstants = arrayOf(
            adiHex("32d22418"),
            adiHex("3b68509a"),
            adiHex("05a458a3"),
            adiHex("c6d5e4fc"),
            adiHex("5729cecb"),
            adiHex("a31838ce"),
            adiHex("a746b9ec"),
            adiHex("1694563b"),
        )
        val pairMaskBase = adiHex("5819dc7c7f4cc68fa637cb82603698a3")
        val pairMaskRowXors = adiHex("002b6b3ef7103b4d593d4a34aa64af5cafc78b111699fe1201eafa68e5c01b7a310ea32969d91375267da7538df3f267aadc52df8d4b0fe4e578e6f926c55ad07bee4169b8eb00c313dda8747b56bcea9a9236306c3778bd31a49e8704bc6c230583ff1f27fac9ec5810192512e23b481af1a707734520a5651b77ce39b702c86421a4ab592aca40727ff3c00586bf46")
        val arr = ByteArray(2900)
        var cur = 0
        fun put(src: ByteArray) { src.copyInto(arr, cur); cur += src.size }
        put(sapKeyMaterialMask); put(headerRepeat); put(headerRepeat); put(wordBias)
        for (c in roundConstants) { repeat(8) { put(linearColumn) }; put(c) }
        for (rowXor in pairMaskRowXors) for (b in pairMaskBase) arr[cur++] = ((b.toInt() and 0xFF) xor (rowXor.toInt() and 0xFF)).toByte()
        check(cur == 2900)
        arr
    }

    val storeMatrixCodecs: Array<StoreMatrixCodec> = arrayOf(
        StoreMatrixCodec(
            offset = 22,
            basisOffset = adiHex("7d19726c8dd349c4"),
            columns = arrayOf(
                StoreMatrixColumn(17, 222, adiHex("3be0565d5be2b17c")),
                StoreMatrixColumn(19, 94, adiHex("976b68fde9ac1bbf")),
                StoreMatrixColumn(28, 131, adiHex("04ddabebbb4a8b17")),
                StoreMatrixColumn(54, 42, adiHex("eb6ac441c644d75a")),
                StoreMatrixColumn(58, 126, adiHex("7d4d9828d888fa4b")),
                StoreMatrixColumn(60, 146, adiHex("1077aeafee292e5c")),
                StoreMatrixColumn(61, 28, adiHex("671ccaab6b5c368f")),
                StoreMatrixColumn(63, 252, adiHex("5eada1f7a7b26cfe")),
            ),
        ),
        StoreMatrixCodec(
            offset = 59,
            basisOffset = adiHex("4dd80248472dc497"),
            columns = arrayOf(
                StoreMatrixColumn(12, 153, adiHex("20ee5d5fdd525cb8")),
                StoreMatrixColumn(13, 227, adiHex("9d702baead71d83e")),
                StoreMatrixColumn(32, 53, adiHex("08bb57d77794172e")),
                StoreMatrixColumn(37, 140, adiHex("b30e65d5b52e1bc7")),
                StoreMatrixColumn(39, 98, adiHex("5eada1f7a7b26cfe")),
                StoreMatrixColumn(41, 89, adiHex("ec8359756d8bc6f1")),
                StoreMatrixColumn(52, 190, adiHex("0177eafaee92e2c5")),
                StoreMatrixColumn(62, 221, adiHex("eb6ac441c644d75a")),
            ),
        ),
        StoreMatrixCodec(
            offset = 43,
            basisOffset = adiHex("448489532e7ef056"),
            columns = arrayOf(
                StoreMatrixColumn(8, 85, adiHex("08bb57d77794172e")),
                StoreMatrixColumn(10, 255, adiHex("bea64c146c447da5")),
                StoreMatrixColumn(15, 192, adiHex("2fd6d0fbd359367f")),
                StoreMatrixColumn(18, 73, adiHex("fa9a3150b111f596")),
                StoreMatrixColumn(22, 211, adiHex("f53562a06322eb2d")),
                StoreMatrixColumn(33, 116, adiHex("ce389557d6b86c1f")),
                StoreMatrixColumn(34, 131, adiHex("d7d489828d88afb4")),
                StoreMatrixColumn(47, 3, adiHex("5eada1f7a7b26cfe")),
            ),
        ),
        StoreMatrixCodec(
            offset = 74,
            basisOffset = adiHex("9e68a61015baadc3"),
            columns = arrayOf(
                StoreMatrixColumn(5, 190, adiHex("3be0565d5be2b17c")),
                StoreMatrixColumn(24, 195, adiHex("1077aeafee292e5c")),
                StoreMatrixColumn(27, 219, adiHex("79b686df9ecab1fb")),
                StoreMatrixColumn(30, 169, adiHex("f53562a06322eb2d")),
                StoreMatrixColumn(31, 254, adiHex("cbb534fef4568ddf")),
                StoreMatrixColumn(36, 185, adiHex("04ddabebbb4a8b17")),
                StoreMatrixColumn(46, 201, adiHex("d7d489828d88afb4")),
                StoreMatrixColumn(55, 30, adiHex("5eada1f7a7b26cfe")),
            ),
        ),
        StoreMatrixCodec(
            offset = 0,
            basisOffset = adiHex("380824d12cb4162a"),
            columns = arrayOf(
                StoreMatrixColumn(1, 64, adiHex("b2ea42a0fab13c2a")),
                StoreMatrixColumn(4, 1, adiHex("0102040810204080")),
                StoreMatrixColumn(6, 32, adiHex("2ebb1bf91ad505f3")),
                StoreMatrixColumn(26, 2, adiHex("e4b4c133cdd5d2ee")),
                StoreMatrixColumn(40, 16, adiHex("0c02dedf10e78592")),
                StoreMatrixColumn(42, 8, adiHex("319f13e6dd1f08fc")),
                StoreMatrixColumn(43, 4, adiHex("a5f0b811e879dd6a")),
                StoreMatrixColumn(53, 128, adiHex("066090dea861dd89")),
            ),
        ),
        StoreMatrixCodec(
            offset = 0,
            basisOffset = adiHex("f6422f461856ee70"),
            columns = arrayOf(
                StoreMatrixColumn(0, 64, adiHex("77910621291e229b")),
                StoreMatrixColumn(9, 1, adiHex("dc4e7b64676a1987")),
                StoreMatrixColumn(16, 8, adiHex("142954a198dd23db")),
                StoreMatrixColumn(21, 32, adiHex("973cb226a44bc0cd")),
                StoreMatrixColumn(25, 16, adiHex("3d17b3853edb10ae")),
                StoreMatrixColumn(29, 4, adiHex("7dfe43bca7ea816e")),
                StoreMatrixColumn(35, 128, adiHex("d6a4af5d750a100e")),
                StoreMatrixColumn(59, 2, adiHex("6f25166d15128856")),
            ),
        ),
        StoreMatrixCodec(
            offset = 0,
            basisOffset = adiHex("717dd3b14a63e9d5"),
            columns = arrayOf(
                StoreMatrixColumn(2, 2, adiHex("2a60ce5215f4762d")),
                StoreMatrixColumn(14, 128, adiHex("49353d310763f324")),
                StoreMatrixColumn(20, 8, adiHex("70125a498cf29dbe")),
                StoreMatrixColumn(23, 32, adiHex("665d89fc98dacc34")),
                StoreMatrixColumn(45, 16, adiHex("6268756b7abed792")),
                StoreMatrixColumn(48, 64, adiHex("c71b4c7612ff6e94")),
                StoreMatrixColumn(49, 4, adiHex("486f32ae051fcc87")),
                StoreMatrixColumn(56, 1, adiHex("5e8c508b6aea20b0")),
            ),
        ),
        StoreMatrixCodec(
            offset = 0,
            basisOffset = adiHex("ed68fa637e1425a2"),
            columns = arrayOf(
                StoreMatrixColumn(3, 16, adiHex("a96bac64ea77d3bb")),
                StoreMatrixColumn(7, 4, adiHex("702b75e5c6d5ba0e")),
                StoreMatrixColumn(11, 32, adiHex("50b15580920ce2e5")),
                StoreMatrixColumn(38, 8, adiHex("8bcddb18ba3b17cb")),
                StoreMatrixColumn(44, 2, adiHex("0bfa16b0a8b4f62f")),
                StoreMatrixColumn(50, 1, adiHex("8482f4124aff2666")),
                StoreMatrixColumn(51, 128, adiHex("7c6d790ee3904a64")),
                StoreMatrixColumn(57, 64, adiHex("5cf87798027d7447")),
            ),
        ),
    )
}

/** Column codec used by the Store secondary key ladder (tables_gen.go). */
class StoreMatrixColumn(val sourceByte: Int, val rowMask: Int, val columnMap: ByteArray)
class StoreMatrixCodec(val offset: Int, val basisOffset: ByteArray, val columns: Array<StoreMatrixColumn>)

/** Cursor-based reader for the packed generated algorithm parameters (parameters.go). */
internal class ParamReader(val data: ByteArray) {
    var cursor: Int = 0

    fun readByte(): Int {
        if (cursor >= data.size) throw IllegalArgumentException("auth: truncated algorithm parameters")
        return data[cursor++].toInt() and 0xFF
    }

    fun read(n: Int): ByteArray {
        if (n < 0 || n > data.size - cursor) throw IllegalArgumentException("auth: truncated algorithm parameters")
        val out = data.copyOfRange(cursor, cursor + n)
        cursor += n
        return out
    }

    fun readWord(): UInt {
        val b = read(4)
        return (((b[0].toInt() and 0xFF) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or
            ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)).toUInt()
    }
}

/** AES-CBC-like secondary cipher parameters (parameters.go secondaryCipherParams). */
class SecondaryCipherParams(
    val key: ByteArray,
    val iv: ByteArray,
    val whitening: ByteArray,
    val outputMaps: Array<ByteArray>,
) {
    fun apply(index: Int, value: Int): Int {
        val basis = outputMaps[index % 4]
        var res = 0
        for (bit in 0 until 8) if (((value ushr bit) and 1) != 0) res = res xor (basis[bit].toInt() and 0xFF)
        return res
    }
}

class SeedCipherParams(val key: ByteArray, val iv: ByteArray)

class MixedKeyParams(
    val sources: Array<IntArray>,
    val offsets: ByteArray,
    val mappedSources: ByteArray,
)

class AdiStateParams(
    val seedCipher: SeedCipherParams,
    val secondaryCipher: SecondaryCipherParams,
    val mixedKey: MixedKeyParams,
)

class AdiStoreParams(
    val seedCipher: SeedCipherParams,
    val secondaryCipher: SecondaryCipherParams,
)

internal fun readSecondaryCipher(r: ParamReader): SecondaryCipherParams {
    val k = r.read(16)
    val iv = r.read(16)
    val w = r.read(16)
    val maps = Array(4) { r.read(8) }
    return SecondaryCipherParams(k, iv, w, maps)
}

/** Lazily parsed copies of the generated parameter blocks (parameters.go getStateParams/getStoreParams). */
object AdiParams {
    private val cachedState: AdiStateParams by lazy {
        val r = ParamReader(AccountTables.adiParamStateData)
        // body_key (48) + schema (16 + 4 + 24 = 44) = 92 bytes
        r.read(48 + 44)
        val sk = r.read(16)
        val siv = r.read(16)
        val seedCipher = SeedCipherParams(sk, siv)
        val stateSec = readSecondaryCipher(r)
        val sources = Array(16) { IntArray(3) { r.readByte() } }
        val offs = r.read(16)
        val mapped = r.read(8)
        AdiStateParams(seedCipher, stateSec, MixedKeyParams(sources, offs, mapped))
    }

    private val cachedStore: AdiStoreParams by lazy {
        // Force the shared seed cipher parse first, as initADIParams does.
        val state = cachedState
        val rs = ParamReader(AccountTables.adiParamStoreData)
        val sec = readSecondaryCipher(rs)
        AdiStoreParams(state.seedCipher, sec)
    }

    fun getStateParams(): AdiStateParams = cachedState

    fun getStoreParams(): AdiStoreParams = cachedStore
}

fun getStateParams(): AdiStateParams = AdiParams.getStateParams()
fun getStoreParams(): AdiStoreParams = AdiParams.getStoreParams()
