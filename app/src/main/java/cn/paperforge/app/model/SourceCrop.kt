package cn.paperforge.app.model

/**
 * Where a point of a finished page's working input lies on the camera photo. The input is the photo cut out along
 * [quad] (a perspective warp of the quad onto a rectangle) and then turned by [rotation] degrees, the way
 * ScanProcessor.render draws it; the turn convention is the one DewarpTrace.inputPoint undoes.
 */
object SourceCrop {
    fun onPhoto(input: PointN, quad: Quad, rotation: Int): PointN = squareToQuad(quad, unturn(input, rotation))

    /** The point of the unturned crop that a turn by [rotation] degrees moved to [p]. */
    fun unturn(p: PointN, rotation: Int): PointN =
        when (Math.floorMod(rotation, 360)) {
            90 -> PointN(p.y, 1 - p.x)
            180 -> PointN(1 - p.x, 1 - p.y)
            270 -> PointN(1 - p.y, p.x)
            else -> p
        }

    /** The projective map that sends the unit square's corners (clockwise from top left) to the quad's. */
    fun squareToQuad(quad: Quad, p: PointN): PointN {
        val (x0, y0) = quad.points[0].let { it.x.toDouble() to it.y.toDouble() }
        val (x1, y1) = quad.points[1].let { it.x.toDouble() to it.y.toDouble() }
        val (x2, y2) = quad.points[2].let { it.x.toDouble() to it.y.toDouble() }
        val (x3, y3) = quad.points[3].let { it.x.toDouble() to it.y.toDouble() }
        val dx1 = x1 - x2
        val dx2 = x3 - x2
        val dx3 = x0 - x1 + x2 - x3
        val dy1 = y1 - y2
        val dy2 = y3 - y2
        val dy3 = y0 - y1 + y2 - y3
        val det = dx1 * dy2 - dx2 * dy1
        val g = if (det == 0.0) 0.0 else (dx3 * dy2 - dx2 * dy3) / det
        val h = if (det == 0.0) 0.0 else (dx1 * dy3 - dx3 * dy1) / det
        val a = x1 - x0 + g * x1
        val b = x3 - x0 + h * x3
        val d = y1 - y0 + g * y1
        val e = y3 - y0 + h * y3
        val u = p.x.toDouble()
        val v = p.y.toDouble()
        val w = g * u + h * v + 1
        return PointN(((a * u + b * v + x0) / w).toFloat(), ((d * u + e * v + y0) / w).toFloat())
    }
}
