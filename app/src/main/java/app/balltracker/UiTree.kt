package app.balltracker

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque

/**
 * Reading the screen's control tree, and finding one control in it.
 *
 * Nothing here is sent anywhere: the tree is used to place a highlight and is dropped
 * afterwards. Text is kept only in memory, for matching.
 */
internal object UiTree {
    private const val MAX_DEPTH = 16
    private const val MAX_NODES = 600

    /**
     * One found control, plus the state a step can be checked against: whether it is
     * checked, a slider's value, its text, whether it is the selected tab. A slider
     * keeps its label after a drag, so "did this step happen" needs the value, not the
     * position.
     */
    class Hit(
        val fp: String,
        val label: String,
        val bounds: Rect,
        val clickable: Boolean,
        val checked: Boolean? = null,
        val range: Float? = null,
        val text: String? = null,
        val selected: Boolean = false,
    )

    /**
     * Visible on this screen. During a list animation a node can report bounds shifted
     * by a row's width; pointing at those paints a ring in the wrong place.
     */
    private fun onScreen(r: Rect, screenW: Int, screenH: Int): Boolean =
        r.left >= 0 && r.top >= 0 && r.right <= screenW && r.bottom <= screenH &&
            r.width() > 0 && r.height() > 0

    /** The same, plus whether it is a field — that changes what the line says. */
    class NodeHit(
        val fp: String,
        val label: String,
        val bounds: Rect,
        val clickable: Boolean,
        val editable: Boolean,
        val checked: Boolean? = null,
        val range: Float? = null,
        val text: String? = null,
        val selected: Boolean = false,
        /** The node itself, not a clickable ancestor: a title is not a control. */
        val selfClickable: Boolean = false,
    ) {
        fun toHit(): Hit = Hit(fp, label, bounds, clickable, checked, range, text, selected)
    }

    /**
     * The state of the control the person will actually touch. A settings row is a
     * clickable container; the SeekBar or Switch that carries checked/range is one of
     * its children, not the text node we matched. Walk to that container, then scan a
     * little of its subtree.
     */
    private fun stateFor(node: AccessibilityNodeInfo): Pair<Float?, Boolean?> {
        // Walk up a few levels and scan each ancestor's subtree. The SeekBar is often a
        // *sibling* of the label inside a non-clickable wrapper, so the first clickable
        // row is not always the container that holds it.
        val row = Rect()
        node.getBoundsInScreen(row)
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 4) {
            // Never borrow a switch from another row or the entire list.
            val box = Rect()
            cur.getBoundsInScreen(box)
            if (depth > 0 && (cur.isScrollable || box.height() > row.height() * 4 || cur.childCount > 8)) break
            var range: Float? = null
            var checked: Boolean? = null
            val q = ArrayDeque<AccessibilityNodeInfo>()
            q.addLast(cur)
            var seen = 0
            while (q.isNotEmpty() && seen < 80) {
                val n = q.removeFirst()
                seen++
                if (range == null) range = runCatching { n.rangeInfo?.current }.getOrNull()
                if (checked == null && n.isCheckable) {
                    checked = runCatching { n.isChecked }.getOrNull()
                }
                if (range != null || checked != null) break
                for (i in 0 until n.childCount) n.getChild(i)?.let { q.addLast(it) }
            }
            if (range != null || checked != null) return range to checked
            cur = runCatching { cur!!.parent }.getOrNull()
            depth++
        }
        return null to null
    }

    /** The first scrollable container with room to move, top to bottom of the tree. */
    fun scrollable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.addLast(root)
        var seen = 0
        while (q.isNotEmpty() && seen < MAX_NODES) {
            val n = q.removeFirst()
            seen++
            val scrolls = runCatching { n.isScrollable }.getOrDefault(false)
            if (scrolls) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let { q.addLast(it) }
        }
        return null
    }

    /** One candidate the decision model may pick. */
    class Cand(
        val id: Int,
        val label: String,
        val cls: String,
        val bounds: Rect,
        val clickable: Boolean,
        val editable: Boolean = false,
    )

    /**
     * Visible, plausibly actionable controls, numbered for the model. Labels are what
     * the guide can find again; page-sized containers are left out so the answer is a
     * real control and not "the screen". Text that is only a title or a message is not
     * offered at all: an answer the person cannot touch is worse than no answer.
     */
    fun candidates(root: AccessibilityNodeInfo, limit: Int = 24): List<Cand> {
        val screen = Rect()
        root.getBoundsInScreen(screen)
        val w = screen.width()
        val h = screen.height()
        val out = ArrayList<Cand>(limit)
        val used = HashSet<String>()
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.addLast(root)
        var seen = 0
        while (q.isNotEmpty() && seen < MAX_NODES && out.size < limit) {
            val n = q.removeFirst()
            seen++
            val text = n.text?.toString()?.trim().orEmpty()
            val desc = n.contentDescription?.toString()?.trim().orEmpty()
            val label = text.ifEmpty { desc }
            if (label.isNotEmpty()) {
                val own = Rect()
                n.getBoundsInScreen(own)
                val r = tapBounds(n, w, h)
                val hasRange = runCatching { n.rangeInfo != null }.getOrDefault(false)
                val quick = n.isClickable || r != own || n.isEditable || hasRange || n.isCheckable
                val state = if (quick) stateFor(n) else (null to null)
                val actionable = quick || state.first != null || state.second != null
                val page = w > 0 && h > 0 && r.width() > w * 0.95f && r.height() > h * 0.3f
                val key = "${label.take(40)}|${r.left}|${r.top}|${r.right}|${r.bottom}"
                if (actionable && n.isEnabled && n.isVisibleToUser && !n.isPassword && !page && onScreen(r, w, h) && used.add(key)) {
                    out.add(
                        Cand(
                            out.size,
                            label.take(40),
                            n.className?.toString()?.substringAfterLast('.') ?: "",
                            r,
                            n.isClickable || r != own,
                            n.isEditable,
                        ),
                    )
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { q.addLast(it) }
        }
        return out
    }

    /** Diagnostic: one matched control's container subtree with range/checked state. */
    fun probe(root: AccessibilityNodeInfo, needle: String): org.json.JSONArray {
        val out = org.json.JSONArray()
        var target: AccessibilityNodeInfo? = null
        val q0 = ArrayDeque<AccessibilityNodeInfo>()
        q0.addLast(root)
        var seen0 = 0
        while (q0.isNotEmpty() && seen0 < MAX_NODES) {
            val n = q0.removeFirst()
            seen0++
            val txt = n.text?.toString()?.trim().orEmpty()
            if (txt == needle) {
                target = n
                break
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { q0.addLast(it) }
        }
        var start = target ?: return out
        start = runCatching { start!!.parent }.getOrNull() ?: start
        start = runCatching { start!!.parent }.getOrNull() ?: start
        val q = ArrayDeque<AccessibilityNodeInfo>()
        q.addLast(start)
        var seen = 0
        while (q.isNotEmpty() && seen < 40) {
            val n = q.removeFirst()
            seen++
            val r = Rect()
            n.getBoundsInScreen(r)
            out.put(
                org.json.JSONObject()
                    .put("cls", n.className?.toString()?.substringAfterLast('.') ?: "")
                    .put("text", Events.clip(n.text?.toString() ?: "", 16))
                    .put("desc", Events.clip(n.contentDescription?.toString() ?: "", 16))
                    .put("stateDesc", Events.clip(n.stateDescription?.toString() ?: "", 16))
                    .put("range", runCatching { n.rangeInfo?.current }.getOrNull() ?: -1f)
                    .put("checked", runCatching { if (n.isCheckable) n.isChecked else false }.getOrDefault(false))
                    .put("bounds", Events.bounds(r)),
            )
            for (i in 0 until n.childCount) n.getChild(i)?.let { q.addLast(it) }
        }
        return out
    }

    /**
     * Diagnostic: the node matching [needle] and its ancestors, with class, clickable
     * and bounds. Used to answer "why did the ring land there?" on a real screen.
     */
    fun traceNode(root: AccessibilityNodeInfo, needle: String): org.json.JSONArray {
        val out = org.json.JSONArray()
        val wanted = listOf(needle)
        var target: AccessibilityNodeInfo? = null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)
        var seen = 0
        while (queue.isNotEmpty() && seen < MAX_NODES) {
            val n = queue.removeFirst()
            seen++
            val text = n.text?.toString()?.trim().orEmpty()
            val desc = n.contentDescription?.toString()?.trim().orEmpty()
            if (scoreOf(text, desc, wanted) > 0) {
                val t = target
                if (t == null || (!t.isClickable && n.isClickable)) target = n
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let(queue::addLast)
        }
        var cur = target
        var depth = 0
        while (cur != null && depth < 6) {
            val r = Rect()
            cur.getBoundsInScreen(r)
            out.put(
                org.json.JSONObject()
                    .put("depth", depth)
                    .put("cls", cur.className?.toString()?.substringAfterLast('.') ?: "")
                    .put("clickable", cur.isClickable)
                    .put("editable", cur.isEditable)
                    .put("text", Events.clip(cur.text?.toString() ?: "", 24))
                    .put("bounds", Events.bounds(r)),
            )
            cur = runCatching { cur!!.parent }.getOrNull()
            depth++
        }
        return out
    }

    /**
     * The box that actually takes the tap.
     *
     * A settings row is one clickable parent with a small text child. Ringing the text
     * alone is what makes a highlight look wrong: the ring sits inside the row and the
     * ball lands beside the words, mid-row. Walk up at most three levels to the clickable
     * container, but never accept a page-sized one.
     */
    private fun tapBounds(node: AccessibilityNodeInfo, screenW: Int, screenH: Int): Rect {
        val own = Rect()
        node.getBoundsInScreen(own)
        if (node.isClickable) return own
        // Keep climbing past layout wrappers that are not clickable themselves; the row
        // is often two or three levels up.
        var cur: AccessibilityNodeInfo? = node
        var hops = 5
        while (hops-- > 0) {
            val parent = runCatching { cur?.parent }.getOrNull() ?: break
            cur = parent
            if (!parent.isClickable) continue
            val pr = Rect()
            parent.getBoundsInScreen(pr)
            if (pr.isEmpty || pr.width() <= 0 || pr.height() <= 0) continue
            if (!pr.contains(own)) continue
            val pageSized = screenW > 0 && screenH > 0 &&
                pr.width() > screenW * 0.95f && pr.height() > screenH * 0.45f
            // A full-width box that starts well inside the screen is a transient or
            // offset container (seen during a page transition); ringing it cuts through
            // the text. Keep the label's own box instead.
            val offsetWide = screenW > 0 &&
                pr.width() >= screenW * 0.9f && pr.left > screenW * 0.05f
            if (!pageSized && !offsetWide) return pr
        }
        return own
    }

    /** True when any visible field on this screen is a password field (never highlighted). */
    fun hasPassword(root: AccessibilityNodeInfo): Boolean {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)
        var seen = 0
        while (queue.isNotEmpty() && seen < MAX_NODES) {
            val n = queue.removeFirst()
            seen++
            val secret = runCatching { n.isPassword }.getOrDefault(false)
            if (secret) return true
            for (i in 0 until n.childCount) n.getChild(i)?.let(queue::addLast)
        }
        return false
    }

    /**
     * Identity, not pixels. `resource-id` when the app gives one, otherwise class + the
     * start of its text + its index path. Same control on a later frame -> same fingerprint.
     */
    fun fpOf(resId: String?, cls: String?, text: String?, path: String): String {
        // `resource-id` alone is not an identity: a settings list gives every row the
        // same one (`android:id/title`), so a table of five rows would share a fingerprint;
        // the text separates them. The index path is used only when there is no text,
        // because a recycled list renumbers its rows on every scroll and the path would
        // then change under a control that did not move.
        val label = (text ?: "").take(24)
        val key = "${resId ?: ""}|$cls|$label" + if (label.isEmpty()) "|$path" else ""
        var h = -0x340d631b
        for (c in key) h = h * 0x1b3 + c.code
        return Integer.toHexString(h)
    }

    /** The best visible control whose text or description matches one of [needles]. */
    fun find(root: AccessibilityNodeInfo, needles: List<String>): Hit? {
        val wanted = needles.map { it.trim() }.filter { it.isNotEmpty() }
        if (wanted.isEmpty()) return null
        val screen = Rect()
        root.getBoundsInScreen(screen)
        var best: Hit? = null
        var bestScore = 0
        var bestArea = Int.MAX_VALUE
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, String>>()
        queue.addLast(root to "")
        var seen = 0
        while (queue.isNotEmpty() && seen < MAX_NODES) {
            val (node, path) = queue.removeFirst()
            seen++
            val depth = path.count { it == '/' }
            if (depth <= MAX_DEPTH) {
                val hit = hitOf(node, path, wanted, screen.width(), screen.height())?.let { (h, score) ->
                    val total = score + if (h.clickable) 1 else 0
                    val area = h.bounds.width() * h.bounds.height()
                    if (total > bestScore || (total == bestScore && area < bestArea)) {
                        bestScore = total
                        bestArea = area
                        h
                    } else {
                        null
                    }
                }
                if (hit != null) best = hit
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.addLast(it to "$path/$i") }
                }
            }
        }
        return best
    }

    /** Like [find], but keeps the node so the caller can act on it. */
    fun findNode(root: AccessibilityNodeInfo, needles: List<String>): NodeHit? {
        val wanted = needles.map { it.trim() }.filter { it.isNotEmpty() }
        if (wanted.isEmpty()) return null
        val screen = Rect()
        root.getBoundsInScreen(screen)
        var best: NodeHit? = null
        var bestScore = 0
        var bestArea = Int.MAX_VALUE
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, String>>()
        queue.addLast(root to "")
        var seen = 0
        while (queue.isNotEmpty() && seen < MAX_NODES) {
            val (node, path) = queue.removeFirst()
            seen++
            val depth = path.count { it == '/' }
            if (depth <= MAX_DEPTH) {
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                if (text.isNotEmpty() || desc.isNotEmpty()) {
                    val score = scoreOf(text, desc, wanted)
                    if (score > 0 && node.isVisibleToUser && node.isEnabled && !node.isPassword) {
                        val own = Rect()
                        node.getBoundsInScreen(own)
                        val r = tapBounds(node, screen.width(), screen.height())
                        // Taking the clickable ancestor's box also makes the control
                        // "clickable" for ranking: a row beats a page heading with the
                        // same words. A row whose state (switch, slider) is a child is
                        // touchable even when no ancestor is marked clickable.
                        val state = stateFor(node)
                        val effectiveClick = node.isClickable || r != own || node.isEditable ||
                            state.first != null || state.second != null
                        if (score > 0 && onScreen(r, screen.width(), screen.height())) {
                            val total = score + if (effectiveClick) 5 else 0
                            val area = r.width() * r.height()
                            if (total > bestScore || (total == bestScore && area < bestArea)) {
                                bestScore = total
                                bestArea = area
                                val label = text.ifEmpty { desc }
                                val rid = runCatching { node.viewIdResourceName }.getOrNull()
                                val cls = node.className?.toString()?.substringAfterLast('.')
                                best = NodeHit(
                                    fpOf(rid, cls, label, path), label, r,
                                    effectiveClick, node.isEditable,
                                    checked = state.second,
                                    range = state.first,
                                    text = node.text?.toString(),
                                    selected = node.isSelected,
                                    selfClickable = node.isClickable,
                                )
                            }
                        }
                    }
                }
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.addLast(it to "$path/$i") }
                }
            }
        }
        return best
    }

    /** The first visible text field: the way out of an app with no table entry. */
    fun firstEditable(root: AccessibilityNodeInfo): NodeHit? {
        val screen = Rect()
        root.getBoundsInScreen(screen)
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, String>>()
        queue.addLast(root to "")
        var seen = 0
        while (queue.isNotEmpty() && seen < MAX_NODES) {
            val (node, path) = queue.removeFirst()
            seen++
            val depth = path.count { it == '/' }
            if (depth <= MAX_DEPTH) {
                if (node.isEditable && node.isVisibleToUser && node.isEnabled && !node.isPassword) {
                    val text = node.text?.toString()?.trim().orEmpty()
                    val desc = node.contentDescription?.toString()?.trim().orEmpty()
                    val label = text.ifEmpty { desc }.ifEmpty { "输入框" }
                    val r = tapBounds(node, screen.width(), screen.height())
                    if (onScreen(r, screen.width(), screen.height())) {
                        val rid = runCatching { node.viewIdResourceName }.getOrNull()
                        val cls = node.className?.toString()?.substringAfterLast('.')
                        return NodeHit(
                            fpOf(rid, cls, label, path), label, r,
                            clickable = true, editable = true,
                            text = node.text?.toString(),
                            selfClickable = node.isClickable,
                        )
                    }
                }
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.addLast(it to "$path/$i") }
                }
            }
        }
        return null
    }

    /**
     * The value shown under a label ("Model" -> "sdk_gphone64_x86_64"). This is how one
     * app's data travels into another without asking the person to retype it.
     */
    fun valueBelow(root: AccessibilityNodeInfo, needles: List<String>): String? {
        val rows = labels(root, 200)
        val key = rows.firstOrNull { (text, _) ->
            needles.any { it.isNotBlank() && text.contains(it) }
        } ?: return null
        var best: Pair<String, Rect>? = null
        for (row in rows) {
            if (row === key) continue
            val gap = row.second.top - key.second.bottom
            val sameColumn = kotlin.math.abs(row.second.left - key.second.left) < 24
            if (sameColumn && gap in -8..180) {
                val current = best
                if (current == null || row.second.top < current.second.top) best = row
            }
        }
        return best?.first
    }

    /** The same control, if it is still on screen. Null means the screen moved on. */
    fun findByFp(root: AccessibilityNodeInfo, fp: String): Hit? {
        val screen = Rect()
        root.getBoundsInScreen(screen)
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, String>>()
        queue.addLast(root to "")
        var seen = 0
        while (queue.isNotEmpty() && seen < MAX_NODES) {
            val (node, path) = queue.removeFirst()
            seen++
            val depth = path.count { it == '/' }
            if (depth <= MAX_DEPTH) {
                val rid = runCatching { node.viewIdResourceName }.getOrNull()
                val cls = node.className?.toString()?.substringAfterLast('.')
                val text = node.text?.toString()?.trim().orEmpty()
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val label = text.ifEmpty { desc }
                if (node.isVisibleToUser && node.isEnabled && !node.isPassword && label.isNotEmpty() && fpOf(rid, cls, label, path) == fp) {
                    val r = tapBounds(node, screen.width(), screen.height())
                    if (onScreen(r, screen.width(), screen.height())) {
                        val state = stateFor(node)
                        return Hit(
                            fp, label, r, node.isClickable,
                            checked = state.second,
                            range = state.first,
                            text = node.text?.toString(),
                            selected = node.isSelected,
                        )
                    }
                }
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.addLast(it to "$path/$i") }
                }
            }
        }
        return null
    }

    /**
     * Boxes the pointer must not cover: anything clickable or carrying text. A guide that
     * stands on the button above the one it points at is worse than no guide.
     */
    fun obstacles(root: AccessibilityNodeInfo, limit: Int = 60): List<Rect> {
        val out = ArrayList<Rect>()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.addLast(root to 0)
        var seen = 0
        while (queue.isNotEmpty() && seen < MAX_NODES && out.size < limit) {
            val (node, depth) = queue.removeFirst()
            seen++
            if (depth <= MAX_DEPTH) {
                val hasText = !node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank()
                if (hasText || node.isClickable) {
                    val r = Rect()
                    node.getBoundsInScreen(r)
                    if (!r.isEmpty && r.width() > 0 && r.height() > 0) out.add(r)
                }
                if (depth < MAX_DEPTH) {
                    for (i in 0 until node.childCount) {
                        node.getChild(i)?.let { queue.addLast(it to depth + 1) }
                    }
                }
            }
        }
        return out
    }

    /** Every visible label with a box, for `dump`. Text is clipped; nothing else leaves. */
    fun labels(root: AccessibilityNodeInfo, limit: Int = 40): List<Pair<String, Rect>> {
        val out = ArrayList<Pair<String, Rect>>()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.addLast(root to 0)
        var seen = 0
        while (queue.isNotEmpty() && seen < MAX_NODES && out.size < limit) {
            val (node, depth) = queue.removeFirst()
            seen++
            if (depth <= MAX_DEPTH) {
                val text = node.text?.toString()?.trim().orEmpty()
                    .ifEmpty { node.contentDescription?.toString()?.trim().orEmpty() }
                if (text.isNotEmpty()) {
                    val r = Rect()
                    node.getBoundsInScreen(r)
                    if (!r.isEmpty) out.add(Events.clip(text, 24) to r)
                }
                if (depth < MAX_DEPTH) {
                    for (i in 0 until node.childCount) {
                        node.getChild(i)?.let { queue.addLast(it to depth + 1) }
                    }
                }
            }
        }
        return out
    }

    private fun hitOf(
        node: AccessibilityNodeInfo,
        path: String,
        needles: List<String>,
        screenW: Int,
        screenH: Int,
    ): Pair<Hit, Int>? {
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        if (text.isEmpty() && desc.isEmpty()) return null
        val score = scoreOf(text, desc, needles)
        if (score == 0) return null
        val own = Rect()
        node.getBoundsInScreen(own)
        val r = tapBounds(node, screenW, screenH)
        if (!onScreen(r, screenW, screenH)) return null
        val label = text.ifEmpty { desc }
        val rid = runCatching { node.viewIdResourceName }.getOrNull()
        val cls = node.className?.toString()?.substringAfterLast('.')
        val state = stateFor(node)
        val effectiveClick = node.isClickable || r != own || node.isEditable ||
            state.first != null || state.second != null
        return Hit(
            fpOf(rid, cls, label, path), label, r, effectiveClick,
            checked = state.second,
            range = state.first,
            text = node.text?.toString(),
            selected = node.isSelected,
        ) to score
    }

    /**
     * Visible text beats a description: a card that merely *describes* itself "深色"
     * (a preview) must not outrank the 深色 button the person has to touch.
     */
    private fun scoreOf(text: String, desc: String, needles: List<String>): Int {
        var best = 0
        for (n in needles) {
            val s = when {
                text == n -> 4
                desc == n -> 3
                text.startsWith(n) -> 3
                desc.startsWith(n) -> 2
                text.contains(n) -> 2
                desc.contains(n) -> 1
                else -> 0
            }
            if (s > best) best = s
        }
        return best
    }
}
