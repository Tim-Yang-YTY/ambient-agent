package app.balltracker

/**
 * What the phone knows about itself that a screen tree does not: where it is. Picked up
 * from the launcher's weather line ("当前位置福田区，…"), because that text is on the
 * home screen without asking for a location permission.
 */
internal object DeviceContext {
    @Volatile
    var place: String = ""

    fun noteHome(labels: List<String>) {
        for (label in labels) {
            val i = label.indexOf("当前位置")
            if (i < 0) continue
            val tail = label.substring(i + 4)
            val cut = tail.indexOfFirst { it == '，' || it == ',' || it == ' ' }
            val p = (if (cut >= 0) tail.substring(0, cut) else tail).trim()
            if (p.isNotEmpty()) {
                place = p
                return
            }
        }
    }

    fun line(): String = if (place.isEmpty()) "" else "手机当前位置：$place"
}
