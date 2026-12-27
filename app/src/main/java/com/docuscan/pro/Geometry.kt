package com.docuscan.pro

import android.graphics.Bitmap
import android.graphics.PointF
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// Crop corners TL, TR, BR, BL in PERCENT of image size
typealias Quad = List<PointF>

fun fullQuad(): Quad = listOf(PointF(0f, 0f), PointF(100f, 0f), PointF(100f, 100f), PointF(0f, 100f))
fun defaultQuad(): Quad = listOf(PointF(3f, 3f), PointF(97f, 3f), PointF(97f, 97f), PointF(3f, 97f))

fun isFullQuad(q: Quad): Boolean {
    val t = fullQuad()
    return q.indices.all { abs(q[it].x - t[it].x) < .5f && abs(q[it].y - t[it].y) < .5f }
}

private fun pu(a: ByteArray, i: Int): Int = a[i].toInt() and 0xFF
private fun pc(v: Double): Byte = v.roundToInt().coerceIn(0, 255).toByte()

// ---------- auto crop (OpenCV): page ke kinare edges se, phir 4 corners ----------
fun detectQuad(src: Bitmap): Quad? {
    val k = min(1.0, 900.0 / max(src.width, src.height))
    val w = max(2, (src.width * k).roundToInt())
    val h = max(2, (src.height * k).roundToInt())
    val small = Bitmap.createScaledBitmap(src, w, h, true)

    val rgba = Mat()
    Utils.bitmapToMat(small, rgba)
    val gray = Mat()
    Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
    Imgproc.GaussianBlur(gray, gray, Size(5.0, 5.0), 0.0)
    val edges = Mat()
    Imgproc.Canny(gray, edges, 60.0, 180.0)
    Imgproc.dilate(edges, edges, Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0)))

    val contours = ArrayList<MatOfPoint>()
    Imgproc.findContours(edges, contours, Mat(), Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)
    contours.sortByDescending { Imgproc.contourArea(it) }

    val imgArea = w.toDouble() * h
    var found: List<Point>? = null
    var fallback: List<Point>? = null
    for (c in contours.take(8)) {
        val area = Imgproc.contourArea(c)
        if (area < imgArea * 0.15) break
        val c2 = MatOfPoint2f(*c.toArray())
        val peri = Imgproc.arcLength(c2, true)
        val approx = MatOfPoint2f()
        Imgproc.approxPolyDP(c2, approx, 0.02 * peri, true)
        if (approx.rows() == 4) {
            found = approx.toArray().toList()
            break
        }
        if (fallback == null) {
            val box = Array(4) { Point() }
            Imgproc.minAreaRect(c2).points(box)
            fallback = box.toList()
        }
    }
    rgba.release()
    gray.release()
    edges.release()

    val p = found ?: fallback ?: return null
    // TL: x+y sabse chhota, BR: x+y sabse bada, TR: y-x sabse chhota, BL: y-x sabse bada
    val tl = p.minBy { it.x + it.y }
    val br = p.maxBy { it.x + it.y }
    val tr = p.minBy { it.y - it.x }
    val bl = p.maxBy { it.y - it.x }
    return listOf(tl, tr, br, bl).map {
        PointF(
            (it.x / w * 100).toFloat().coerceIn(0.0f, 100f),
            (it.y / h * 100).toFloat().coerceIn(0.0f, 100f)
        )
    }
}

// ---------- perspective warp (bilinear) ----------
fun warpQuad(src: Bitmap, q: Quad): Bitmap {
    val W = src.width
    val H = src.height
    val P = q.map { PointF(it.x * W / 100f, it.y * H / 100f) }
    fun d(a: PointF, b: PointF): Double = hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble())
    var w = max(d(P[0], P[1]), d(P[3], P[2])).roundToInt()
    var h = max(d(P[0], P[3]), d(P[1], P[2])).roundToInt()
    val k = min(1.0, 3000.0 / max(w, h))
    w = max(2, (w * k).roundToInt())
    h = max(2, (h * k).roundToInt())

    val S = src.toRgb()
    val D = ByteArray(w * h * 3)
    for (y in 0 until h) {
        val v = y.toDouble() / (h - 1)
        val lx = P[0].x + (P[3].x - P[0].x) * v
        val ly = P[0].y + (P[3].y - P[0].y) * v
        val rx = P[1].x + (P[2].x - P[1].x) * v
        val ry = P[1].y + (P[2].y - P[1].y) * v
        for (x in 0 until w) {
            val u = x.toDouble() / (w - 1)
            val px = lx + (rx - lx) * u
            val py = ly + (ry - ly) * u
            val x0 = floor(px).toInt().coerceIn(0, W - 2)
            val y0 = floor(py).toInt().coerceIn(0, H - 2)
            val fx = (px - x0).coerceIn(0.0, 1.0)
            val fy = (py - y0).coerceIn(0.0, 1.0)
            val i = (y0 * W + x0) * 3
            val i2 = i + W * 3
            val o = (y * w + x) * 3
            for (c in 0..2) {
                val top = pu(S, i + c) * (1 - fx) + pu(S, i + 3 + c) * fx
                val bot = pu(S, i2 + c) * (1 - fx) + pu(S, i2 + 3 + c) * fx
                D[o + c] = pc(top * (1 - fy) + bot * fy)
            }
        }
    }
    return D.toBitmap(w, h)
}
