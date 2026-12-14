package android.content.res

/** Desktop stand-in for android.content.res.Configuration (screen size in dp only). */
class Configuration(
    var screenWidthDp: Int = 0,
    var screenHeightDp: Int = 0,
    var densityDpi: Int = 160,
) {
    constructor(other: Configuration) : this(other.screenWidthDp, other.screenHeightDp, other.densityDpi)
}
