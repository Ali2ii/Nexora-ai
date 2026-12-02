package com.example.nexora.server

/**
 * Pure-Kotlin ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level L, Versions 1..4)
 * generating real scannable QR bit matrices for LAN URLs (up to 78 UTF-8 bytes) without
 * external heavy dependencies.
 */
object QrMatrixGenerator {

    private val DATA_CODEWORDS_L = intArrayOf(0, 19, 34, 55, 80)
    private val ECC_CODEWORDS_L = intArrayOf(0, 7, 10, 15, 20)
    private val ALIGNMENT_POS = arrayOf(
        intArrayOf(),
        intArrayOf(),
        intArrayOf(6, 18),
        intArrayOf(6, 22),
        intArrayOf(6, 26)
    )

    fun encode(text: String): Array<BooleanArray>? {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val version = when {
            bytes.size <= 17 -> 1
            bytes.size <= 32 -> 2
            bytes.size <= 53 -> 3
            bytes.size <= 78 -> 4
            else -> return null
        }

        val size = version * 4 + 17
        val dataCount = DATA_CODEWORDS_L[version]
        val eccCount = ECC_CODEWORDS_L[version]

        // 1. Encode bit stream (Mode 0100 = Byte, 8-bit length, payload, terminator, pad)
        val bits = ArrayList<Int>(dataCount * 8)
        appendBits(bits, 0b0100, 4)
        appendBits(bits, bytes.size, 8)
        for (b in bytes) appendBits(bits, b.toInt() and 0xFF, 8)
        repeat(minOf(4, dataCount * 8 - bits.size)) { bits.add(0) }
        while (bits.size % 8 != 0) bits.add(0)

        val codewords = IntArray(dataCount)
        var cwIdx = 0
        var i = 0
        while (i < bits.size && cwIdx < dataCount) {
            var v = 0
            for (b in 0 until 8) v = (v shl 1) or bits[i + b]
            codewords[cwIdx++] = v
            i += 8
        }
        var padToggle = true
        while (cwIdx < dataCount) {
            codewords[cwIdx++] = if (padToggle) 0xEC else 0x11
            padToggle = !padToggle
        }

        val ecc = computeReedSolomon(codewords, eccCount)
        val fullStream = IntArray(dataCount + eccCount)
        System.arraycopy(codewords, 0, fullStream, 0, dataCount)
        System.arraycopy(ecc, 0, fullStream, dataCount, eccCount)

        // 2. Place function patterns
        val matrix = Array(size) { BooleanArray(size) }
        val reserved = Array(size) { BooleanArray(size) }

        placeFinder(matrix, reserved, 0, 0)
        placeFinder(matrix, reserved, size - 7, 0)
        placeFinder(matrix, reserved, 0, size - 7)

        for (p in 8 until size - 8) {
            setFunction(matrix, reserved, p, 6, p % 2 == 0)
            setFunction(matrix, reserved, 6, p, p % 2 == 0)
        }
        setFunction(matrix, reserved, 8, size - 8, true) // dark module

        val align = ALIGNMENT_POS[version]
        if (align.isNotEmpty()) {
            placeAlignment(matrix, reserved, align.last(), align.last())
        }

        // Reserve format info bits (mask 0, ECC L -> 15-bit format sequence)
        for (k in 0..8) {
            if (k != 6) {
                reserved[8][k] = true
                reserved[k][8] = true
            }
        }
        for (k in 0..7) {
            reserved[8][size - 1 - k] = true
            reserved[size - 1 - k][8] = true
        }

        // 3. Place data + ECC bits in standard upward/downward zigzag with Mask 0 ((r + c) % 2 == 0)
        var bitIndex = 0
        val totalBits = fullStream.size * 8
        var upward = true
        var col = size - 1
        while (col > 0) {
            if (col == 6) col--
            for (step in 0 until size) {
                val row = if (upward) size - 1 - step else step
                for (dx in 0..1) {
                    val c = col - dx
                    if (!reserved[row][c]) {
                        val bit = if (bitIndex < totalBits) {
                            val cw = fullStream[bitIndex / 8]
                            ((cw ushr (7 - (bitIndex % 8))) and 1) == 1
                        } else {
                            false
                        }
                        bitIndex++
                        val masked = if ((row + c) % 2 == 0) !bit else bit
                        matrix[row][c] = masked
                    }
                }
            }
            upward = !upward
            col -= 2
        }

        // 4. Write format info for ECC Level L (01) + Mask 0 (000) -> 0b111011111000100 (0x77C4)
        val formatBits = 0x77C4
        for (k in 0..5) matrix[8][k] = ((formatBits ushr (14 - k)) and 1) == 1
        matrix[8][7] = ((formatBits ushr 8) and 1) == 1
        matrix[8][8] = ((formatBits ushr 7) and 1) == 1
        matrix[7][8] = ((formatBits ushr 6) and 1) == 1
        for (k in 0..5) matrix[5 - k][8] = ((formatBits ushr (5 - k)) and 1) == 1

        for (k in 0..6) matrix[size - 1 - k][8] = ((formatBits ushr (14 - k)) and 1) == 1
        for (k in 0..7) matrix[8][size - 8 + k] = ((formatBits ushr (7 - k)) and 1) == 1

        return matrix
    }

    private fun appendBits(out: MutableList<Int>, value: Int, count: Int) {
        for (i in count - 1 downTo 0) out.add((value ushr i) and 1)
    }

    private fun setFunction(m: Array<BooleanArray>, r: Array<BooleanArray>, x: Int, y: Int, dark: Boolean) {
        if (y in m.indices && x in m.indices) {
            m[y][x] = dark
            r[y][x] = true
        }
    }

    private fun placeFinder(m: Array<BooleanArray>, r: Array<BooleanArray>, ox: Int, oy: Int) {
        for (dy in -1..7) {
            for (dx in -1..7) {
                val x = ox + dx
                val y = oy + dy
                if (y !in m.indices || x !in m.indices) continue
                val dark = dx in 0..6 && dy in 0..6 && (
                    dx == 0 || dx == 6 || dy == 0 || dy == 6 || (dx in 2..4 && dy in 2..4)
                    )
                setFunction(m, r, x, y, dark)
            }
        }
    }

    private fun placeAlignment(m: Array<BooleanArray>, r: Array<BooleanArray>, cx: Int, cy: Int) {
        for (dy in -2..2) {
            for (dx in -2..2) {
                val dark = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1
                setFunction(m, r, cx + dx, cy + dy, dark)
            }
        }
    }

    private fun computeReedSolomon(data: IntArray, degree: Int): IntArray {
        var gen = IntArray(degree)
        gen[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in 0 until degree) {
                gen[j] = gfMul(gen[j], root)
                if (j + 1 < degree) gen[j] = gen[j] xor gen[j + 1]
            }
            root = gfMul(root, 2)
        }

        val rem = IntArray(degree)
        for (b in data) {
            val factor = b xor rem[0]
            System.arraycopy(rem, 1, rem, 0, degree - 1)
            rem[degree - 1] = 0
            for (j in 0 until degree) {
                rem[j] = rem[j] xor gfMul(gen[j], factor)
            }
        }
        return rem
    }

    private fun gfMul(a: Int, b: Int): Int {
        var x = a
        var y = b
        var res = 0
        while (y > 0) {
            if ((y and 1) != 0) res = res xor x
            val hi = (x and 0x80) != 0
            x = (x shl 1) and 0xFF
            if (hi) x = x xor 0x1D
            y = y ushr 1
        }
        return res
    }
}
