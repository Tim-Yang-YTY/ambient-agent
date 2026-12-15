package app.balltracker

import android.view.accessibility.AccessibilityNodeInfo

/**
 * Coco's observer, translated from pixels to a control tree.
 *
 * Coco sends a screenshot to a VLM and gets back a status JSON. A phone does not need the
 * screenshot for most screens: the accessibility tree already carries the labels, the
 * bounds and whether a field is a password. So this reads the tree and produces the same
 * *shape* of state — what app, which screen, is the goal reachable from here, is anything
 * sensitive — and never calls a model.
 *
 * Images stay a last resort in the guide path, not in the perception path.
 */
internal object Perceiver {
    /**
     * One reading of the screen. [expected] is the label of the next control toward the
     * goal; it lives in memory only and is never written to the event stream.
     */
    class State(
        val app: String,
        val screen: String?,
        val recognized: Boolean,
        val onPath: Boolean,
        val expected: String?,
        val sensitive: Boolean,
        val signature: String,
    )

    fun read(
        root: AccessibilityNodeInfo,
        map: AppMap?,
        goalScreen: String?,
        goalElement: String?,
        liveTarget: String?,
    ): State {
        val pkg = root.packageName?.toString().orEmpty()
        val labels = UiTree.labels(root, 60).map { it.first }
        val current = map?.identify(labels)
        val expected = when {
            // Without a map the goal is a label; it only counts as on-path while that
            // label is still on this screen.
            map == null -> liveTarget?.takeIf { t ->
                labels.any { l -> l.contains(t) || t.contains(l) }
            }
            current == null || goalScreen == null -> null
            current.id == goalScreen -> goalElement
            else -> map.firstHop(current.id, goalScreen)?.text
        }
        // A map screen id is already a stable fingerprint; without a map, hash the first
        // few labels so a redraw with the same content does not look like a new screen.
        val signature = current?.id
            ?: "raw-" + labels.take(8).joinToString("|").hashCode().toUInt().toString(16)
        return State(
            app = pkg,
            screen = current?.id,
            recognized = current != null,
            onPath = expected != null,
            expected = expected,
            sensitive = UiTree.hasPassword(root),
            signature = signature,
        )
    }
}
