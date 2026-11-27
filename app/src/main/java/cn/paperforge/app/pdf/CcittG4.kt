package cn.paperforge.app.pdf

import java.io.ByteArrayOutputStream

/**
 * CCITT Group 4 (ITU-T T.6) coding of two-tone images, written from the recommendation. 黑白 pages are stored this
 * way in PDFs (/CCITTFaxDecode, K -1): lossless, so a page decodes to exactly the same pixels as the 1-bit Flate
 * it replaces, at about half the size on text pages.
 *
 * Rows are given as black flags; the first reference line is an imaginary white line, and the data ends with
 * EOFB. No byte alignment between rows.
 */
object CcittG4 {
    private class Bits {
        val out = ByteArrayOutputStream()
        private var acc = 0
        private var count = 0

        fun put(code: String) {
            for (c in code) {
                acc = (acc shl 1) or (if (c == '1') 1 else 0)
                if (++count == 8) {
                    out.write(acc)
                    acc = 0
                    count = 0
                }
            }
        }

        fun finish(): ByteArray {
            if (count > 0) out.write(acc shl (8 - count))
            return out.toByteArray()
        }
    }

    private val WHITE_TERMINATING =
        ("00110101 000111 0111 1000 1011 1100 1110 1111 10011 10100 00111 01000 001000 000011 110100 110101 " +
                "101010 101011 0100111 0001100 0001000 0010111 0000011 0000100 0101000 0101011 0010011 0100100 " +
                "0011000 00000010 00000011 00011010 00011011 00010010 00010011 00010100 00010101 00010110 00010111 " +
                "00101000 00101001 00101010 00101011 00101100 00101101 00000100 00000101 00001010 00001011 01010010 " +
                "01010011 01010100 01010101 00100100 00100101 01011000 01011001 01011010 01011011 01001010 01001011 " +
                "00110010 00110011 00110100")
            .split(' ')
    private val WHITE_MAKEUP = // 64, 128, … 1728
        ("11011 10010 010111 0110111 00110110 00110111 01100100 01100101 01101000 01100111 011001100 011001101 " +
                "011010010 011010011 011010100 011010101 011010110 011010111 011011000 011011001 011011010 " +
                "011011011 010011000 010011001 010011010 011000 010011011")
            .split(' ')
    private val BLACK_TERMINATING =
        ("0000110111 010 11 10 011 0011 0010 00011 000101 000100 0000100 0000101 0000111 00000100 00000111 " +
                "000011000 0000010111 0000011000 0000001000 00001100111 00001101000 00001101100 00000110111 " +
                "00000101000 00000010111 00000011000 000011001010 000011001011 000011001100 000011001101 " +
                "000001101000 000001101001 000001101010 000001101011 000011010010 000011010011 000011010100 " +
                "000011010101 000011010110 000011010111 000001101100 000001101101 000011011010 000011011011 " +
                "000001010100 000001010101 000001010110 000001010111 000001100100 000001100101 000001010010 " +
                "000001010011 000000100100 000000110111 000000111000 000000100111 000000101000 000001011000 " +
                "000001011001 000000101011 000000101100 000001011010 000001100110 000001100111")
            .split(' ')
    private val BLACK_MAKEUP = // 64, 128, … 1728
        ("0000001111 000011001000 000011001001 000001011011 000000110011 000000110100 000000110101 " +
                "0000001101100 0000001101101 0000001001010 0000001001011 0000001001100 0000001001101 0000001110010 " +
                "0000001110011 0000001110100 0000001110101 0000001110110 0000001110111 0000001010010 0000001010011 " +
                "0000001010100 0000001010101 0000001011010 0000001011011 0000001100100 0000001100101")
            .split(' ')
    private val EXTENDED_MAKEUP = // 1792, 1856, … 2560, both colours
        ("00000001000 00000001100 00000001101 000000010010 000000010011 000000010100 000000010101 000000010110 " +
                "000000010111 000000011100 000000011101 000000011110 000000011111")
            .split(' ')
    private val VERTICAL = arrayOf("0000010", "000010", "010", "1", "011", "000011", "0000011") // a1 - b1 = -3..3
    private const val PASS = "0001"
    private const val HORIZONTAL = "001"
    private const val EOL = "000000000001"

    private fun run(bits: Bits, length: Int, black: Boolean) {
        var left = length
        while (left > 2560) {
            bits.put(EXTENDED_MAKEUP.last())
            left -= 2560
        }
        if (left >= 64) {
            val makeup = left / 64 * 64
            bits.put(
                if (makeup >= 1792) EXTENDED_MAKEUP[(makeup - 1792) / 64]
                else (if (black) BLACK_MAKEUP else WHITE_MAKEUP)[makeup / 64 - 1]
            )
            left -= makeup
        }
        bits.put((if (black) BLACK_TERMINATING else WHITE_TERMINATING)[left])
    }

    /** Positions where a row changes colour (the pixel before the first is white), then [width] twice as sentinels. */
    private fun changes(row: BooleanArray, width: Int, into: IntArray): Int {
        var n = 0
        var black = false
        for (x in 0 until width) if (row[x] != black) {
            into[n++] = x
            black = row[x]
        }
        into[n] = width
        into[n + 1] = width
        return n
    }

    /** Encodes [height] rows of [width] pixels; [row] fills the black flags of row y into the given array. */
    fun encode(width: Int, height: Int, row: (y: Int, black: BooleanArray) -> Unit): ByteArray {
        require(width > 0 && height > 0)
        val bits = Bits()
        val line = BooleanArray(width)
        var reference = IntArray(width + 2).also { it[0] = width; it[1] = width } // imaginary white line
        var referenceCount = 0
        var coding = IntArray(width + 2)
        for (y in 0 until height) {
            line.fill(false)
            row(y, line)
            val count = changes(line, width, coding)
            var a0 = -1
            var black = false // colour of a0
            var i = 0 // first change on the coding line after a0
            while (true) {
                while (i < count && coding[i] <= a0) i++
                val a1 = coding[i]
                val a2 = coding[i + 1]
                // b1: first change on the reference line right of a0 whose colour is opposite to a0's. Changes alternate
                // white→black (even index) and black→white (odd), so it is the next one of the right parity.
                var j = 0
                while (j < referenceCount && (reference[j] <= a0 || (j % 2 == 0) == black)) j++
                val b1 = if (j < referenceCount) reference[j] else width
                val b2 = if (j + 1 < referenceCount) reference[j + 1] else width
                if (b2 < a1) {
                    bits.put(PASS)
                    a0 = b2
                } else if (kotlin.math.abs(a1 - b1) <= 3) {
                    bits.put(VERTICAL[a1 - b1 + 3])
                    a0 = a1
                    black = !black
                    i++
                } else {
                    bits.put(HORIZONTAL)
                    run(bits, a1 - maxOf(a0, 0), black)
                    run(bits, a2 - a1, !black)
                    a0 = a2
                    i += 2
                }
                if (a0 >= width) break
            }
            val swap = reference
            reference = coding
            coding = swap
            referenceCount = count
        }
        bits.put(EOL)
        bits.put(EOL)
        return bits.finish()
    }
}
