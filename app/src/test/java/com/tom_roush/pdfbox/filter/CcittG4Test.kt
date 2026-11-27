package com.tom_roush.pdfbox.filter

import cn.paperforge.app.pdf.CcittG4
import java.io.ByteArrayInputStream
import java.util.Random
import org.junit.Assert.*
import org.junit.Test

/**
 * Our G4 encoder, decoded by PdfBox's independent CCITT decoder, must give back every pixel. In PdfBox's package
 * because its decoder stream is package-private (the public filter path logs through android.util.Log).
 */
class CcittG4Test {
    private fun roundTrip(width: Int, height: Int, black: (Int, Int) -> Boolean): Int {
        val data = CcittG4.encode(width, height) { y, row -> for (x in 0 until width) row[x] = black(x, y) }
        // Group 4 (TIFF compression 4), no options, rows not byte-aligned: as /CCITTFaxDecode with K -1 reads it.
        val stream = CCITTFaxDecoderStream(ByteArrayInputStream(data), width, 4, 0L, false)
        val decoded = ByteArray((width + 7) / 8 * height)
        java.io.DataInputStream(stream).readFully(decoded)
        val stride = (width + 7) / 8
        for (y in 0 until height) for (x in 0 until width) {
            // The decoder's own output: a 1 bit is black (PdfBox inverts it afterwards for BlackIs1 false).
            val isBlack = (decoded[y * stride + x / 8].toInt() shr (7 - x % 8)) and 1 == 1
            assertEquals("pixel ($x, $y) of $width×$height", black(x, y), isBlack)
        }
        return data.size
    }

    @Test fun plainPages() {
        roundTrip(64, 8) { _, _ -> false }
        roundTrip(64, 8) { _, _ -> true }
        roundTrip(1, 1) { _, _ -> true }
        roundTrip(7, 3) { x, y -> (x + y) % 2 == 0 }
    }

    @Test fun runsLongerThanEveryMakeupCode() {
        // Runs of 0..6000 px of both colours cross every terminating, makeup and extended makeup code.
        val width = 6001
        roundTrip(width, 6) { x, y -> if (y % 2 == 0) x >= 2600 + y * 300 else x < 64 * y + 63 }
        for (n in listOf(63, 64, 65, 127, 128, 1727, 1728, 1729, 1791, 1792, 2559, 2560, 2561, 5120, 5185))
            roundTrip(n + 10, 2) { x, y -> if (y == 0) x in 5 until 5 + n else x !in 5 until 5 + n }
    }

    @Test fun everyRunLengthBelowOneHundredAndThirty() {
        // Each row alternates runs of length k of white and black for k = 0..129 in turn.
        roundTrip(140, 130) { x, y -> y > 0 && (x / y) % 2 == 1 }
    }

    @Test fun noiseAndTextLikeRows() {
        val r = Random(26)
        val noise = Array(40) { BooleanArray(333) { r.nextInt(3) == 0 } }
        roundTrip(333, 40) { x, y -> noise[y][x] }
        // Strokes that shift a little from row to row exercise vertical and pass modes.
        val size = roundTrip(1200, 300) { x, y -> ((x + y / 7) % 37 < 3 && y % 40 < 30) || (y % 40 in 10..12 && x % 300 < 250) }
        assertTrue("text-like rows should compress well: $size bytes", size < 1200 * 300 / 8 / 4)
    }
}
