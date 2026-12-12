package com.dash.headunit.navi.cluster

import android.graphics.Path
import android.graphics.RectF
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin

/**
 * Контур дуги кольца [a0]..[a1] (° по часовой от «3 часов») с радиальными
 * торцами и скруглёнными углами радиуса [corner]. [corner] = полуширине
 * кольца — торец целиком полукруглый (прибор температур «M»); меньше —
 * прямой торец со скруглёнными углами (спидометр «M»).
 * [append] — добавить к [path], не сбрасывая. [oval] — рабочий прямоугольник.
 */
internal fun ringArcPath(
    path: Path, oval: RectF, cx: Float, cy: Float, ro: Float, ri: Float,
    a0: Float, a1: Float, corner: Float, append: Boolean = false
) {
    val rc = corner.coerceIn(0.01f, (ro - ri) / 2f)
    // Центры скруглений: внешний — на радиусе ro−rc, внутренний — ri+rc;
    // от торца они отстоят на rc, т. е. на угол dO / dI.
    val dO = Math.toDegrees(asin((rc / (ro - rc)).toDouble())).toFloat()
    val dI = Math.toDegrees(asin((rc / (ri + rc)).toDouble())).toFloat()
    if (!append) path.reset()
    oval.set(cx - ro, cy - ro, cx + ro, cy + ro)
    path.arcTo(oval, a0 + dO, (a1 - dO) - (a0 + dO), true)
    // Конец a1: внешний угол → торец → внутренний угол.
    cornerArc(path, oval, cx, cy, ro - rc, a1 - dO, rc, a1 - dO, 90f + dO)
    cornerArc(path, oval, cx, cy, ri + rc, a1 - dI, rc, a1 + 90f, 90f - dI)
    oval.set(cx - ri, cy - ri, cx + ri, cy + ri)
    path.arcTo(oval, a1 - dI, (a0 + dI) - (a1 - dI))
    // Конец a0: внутренний угол → торец → внешний угол.
    cornerArc(path, oval, cx, cy, ri + rc, a0 + dI, rc, a0 + dI + 180f, 90f - dI)
    cornerArc(path, oval, cx, cy, ro - rc, a0 + dO, rc, a0 + 270f, 90f + dO)
    path.close()
}

/** Дуга скругления: центр на радиусе [r] под углом [at], от направления [from] на [sweep]° по часовой. */
private fun cornerArc(path: Path, oval: RectF, cx: Float, cy: Float, r: Float, at: Float, rc: Float, from: Float, sweep: Float) {
    val a = Math.toRadians(at.toDouble())
    val x = cx + cos(a).toFloat() * r
    val y = cy + sin(a).toFloat() * r
    oval.set(x - rc, y - rc, x + rc, y + rc)
    path.arcTo(oval, from, sweep)
}
