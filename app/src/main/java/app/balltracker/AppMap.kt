package app.balltracker

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.ArrayDeque

/**
 * An app's navigation map, read-only: which screens exist, what is on them, and which
 * element leads where. The same shape as PhoneGo's YAML maps, converted to JSON at build
 * time (`log/guide/yaml2json.py`) so the phone needs no YAML parser.
 *
 * Used only to answer two questions: "which screen is this?" and "which control gets me
 * one step closer?" It never taps.
 */
internal class AppMap private constructor(
    val pkg: String,
    val appName: String,
    private val screens: List<Screen>,
) {
    class Element(
        val text: String,
        val aliases: List<String>,
        val leadsTo: String?,
        val semantic: String?,
    ) {
        // Immutable map labels belong to the installed map, never to the live UI.
        val names by lazy { (listOf(text) + aliases).map { Goal.norm(it) } }
    }
    class Screen(val id: String, val elements: List<Element>)

    private val byId = screens.associateBy { it.id }
    private val exact by lazy {
        buildMap<String, Pair<Screen, Element>> {
            for (screen in screens) for (element in screen.elements) {
                val match = screen to element
                for (name in element.names) if (name.isNotEmpty() && !containsKey(name)) put(name, match)
            }
        }
    }

    fun warmIndex() { exact.size }

    /** The screen whose labels the live tree matches best, or null when nothing fits. */
    fun identify(labels: List<String>): Screen? {
        val live = labels.map { Goal.norm(it) }.filter { it.isNotEmpty() }
        if (live.isEmpty()) return null
        var best: Screen? = null
        var bestScore = 0.0
        for (s in screens) {
            if (s.elements.isEmpty()) continue
            var matched = 0
            for (e in s.elements) {
                val names = e.names
                if (names.any { n -> n.isNotEmpty() && live.any { l -> l.contains(n) || n.contains(l) } }) matched++
            }
            val coverage = matched.toDouble() / s.elements.size
            val score = matched + coverage
            if (coverage >= 0.34 && score > bestScore) {
                best = s
                bestScore = score
            }
        }
        return best
    }

    /** The element a request is asking for, wherever in the app it lives. */
    fun findGoal(query: String): Pair<Screen, Element>? {
        val q = Goal.norm(query)
        if (q.isEmpty()) return null
        exact[q]?.let { return it }
        var best: Pair<Screen, Element>? = null
        var bestScore = 0.0
        for (s in screens) for (e in s.elements) {
            val names = e.names
            val sc = names.maxOf { Goal.similarity(q, it) }
            if (sc > bestScore) {
                bestScore = sc
                best = s to e
            }
        }
        return if (bestScore >= 0.4) best else null
    }

    /** The map's entry for a control the plan just named. */
    fun elementByText(text: String): Element? =
        screens.asSequence().flatMap { it.elements.asSequence() }.firstOrNull { it.text == text }

    /** Every element from [from] to [to], in order. Null when unreachable. */
    fun path(from: String, to: String): List<Element>? {
        if (from.isEmpty() || to.isEmpty()) return null
        if (from == to) return emptyList()
        val back = HashMap<String, Pair<String, Element>>()
        val seen = HashSet<String>().apply { add(from) }
        val queue = ArrayDeque<String>().apply { add(from) }
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            val s = byId[cur] ?: continue
            for (e in s.elements) {
                val nxt = e.leadsTo ?: continue
                if (!seen.add(nxt)) continue
                back[nxt] = cur to e
                if (nxt == to) {
                    val out = ArrayDeque<Element>()
                    var node = to
                    while (node != from) {
                        val (prev, edge) = back[node] ?: return null
                        out.addFirst(edge)
                        node = prev
                    }
                    return out.toList()
                }
                queue.add(nxt)
            }
        }
        return null
    }

    /** The element to use now, to head from [from] toward [to]. Null when unreachable. */
    fun firstHop(from: String, to: String): Element? {
        if (from.isEmpty() || from == to) return null
        val back = HashMap<String, Pair<String, Element>>()
        val seen = HashSet<String>().apply { add(from) }
        val queue = ArrayDeque<String>().apply { add(from) }
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            val s = byId[cur] ?: continue
            for (e in s.elements) {
                val nxt = e.leadsTo ?: continue
                if (!seen.add(nxt)) continue
                back[nxt] = cur to e
                if (nxt == to) {
                    var node = to
                    while (true) {
                        val (prev, edge) = back[node] ?: return null
                        if (prev == from) return edge
                        node = prev
                    }
                }
                queue.add(nxt)
            }
        }
        return null
    }

    companion object {
        fun load(context: Context, pkg: String): AppMap? {
            if (pkg.isEmpty()) return null
            if (MapCatalog.ready()) return MapCatalog.forPackage(pkg)
            return try {
                val text = context.assets.open("maps/$pkg.json").bufferedReader().use { it.readText() }
                parse(JSONObject(text))
            } catch (e: Exception) {
                null // not every app is mapped, and an unmapped app is not an error
            }
        }

        internal fun parse(o: JSONObject): AppMap {
            val arr: JSONArray = o.optJSONArray("screens") ?: JSONArray()
            val screens = ArrayList<Screen>(arr.length())
            for (i in 0 until arr.length()) {
                val s = arr.getJSONObject(i)
                val els: JSONArray = s.optJSONArray("elements") ?: JSONArray()
                val list = ArrayList<Element>(els.length())
                for (j in 0 until els.length()) {
                    val e = els.getJSONObject(j)
                    val aliases = ArrayList<String>()
                    e.optJSONArray("aliases")?.let { a ->
                        for (k in 0 until a.length()) aliases.add(a.getString(k))
                    }
                    val leads = e.optString("leads_to")
                    list.add(
                        Element(
                            e.getString("text"),
                            aliases,
                            leads.takeIf { it.isNotEmpty() },
                            e.optString("semantic_type").takeIf { it.isNotEmpty() },
                        ),
                    )
                }
                screens.add(Screen(s.getString("id"), list))
            }
            return AppMap(o.optString("package"), o.optString("app"), screens)
        }
    }
}
