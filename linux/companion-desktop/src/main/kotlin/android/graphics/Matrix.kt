package android.graphics

/** Desktop stand-in for android.graphics.Matrix: scale only, which is all the companion uses. */
class Matrix {
    internal var scaleX = 1f
    internal var scaleY = 1f

    fun preScale(sx: Float, sy: Float): Boolean {
        scaleX *= sx
        scaleY *= sy
        return true
    }

    fun postScale(sx: Float, sy: Float): Boolean = preScale(sx, sy)

    fun setScale(sx: Float, sy: Float) {
        scaleX = sx
        scaleY = sy
    }
}
