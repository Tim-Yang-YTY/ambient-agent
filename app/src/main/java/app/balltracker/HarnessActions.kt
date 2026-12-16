package app.balltracker

import android.os.Bundle
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject

/** Must be called on the service main looper. Re-resolves every target before acting. */
internal class HarnessActions(private val svc:TrackerService) {
    private val consumed=HashSet<String>()
    fun execute(command:JSONObject,session:String,generation:Int,observationSequence:Long):JSONObject {
        fun result(state:String)=JSONObject().put("type","action.receipt").put("id",command.optString("id")).put("state",state)
        if(!svc.canObserve() || command.optString("sessionId")!=session || command.optInt("generation",-1)!=generation ||
            command.optLong("sequence",-1)!=observationSequence) return result("stale")
        val expires=command.optLong("expiresAt",0)
        val now=System.currentTimeMillis()
        if(expires<=now || expires>now+2000) return result("expired")
        val id=command.optString("id")
        if(id.isBlank() || consumed.contains(id)) return result("duplicate")
        val root=svc.windowRoot() ?: return result("unavailable")
        if(root.packageName?.toString()!=command.optString("packageName") || UiTree.hasPassword(root)) return result("stale")
        val label=command.optString("label")
        if(label.isBlank() || LiveWire.sensitive(label) || LiveActionPolicy.decide("click",label,"",1,true)!=LiveActionPolicy.Decision.CLICK) return result("needs_user")
        val matches=mutableListOf<AccessibilityNodeInfo>()
        var visited=0
        fun walk(node:AccessibilityNodeInfo,depth:Int) {
            if(depth>16 || ++visited>600) return
            val text=node.text?.toString()?.trim().orEmpty().ifEmpty { node.contentDescription?.toString()?.trim().orEmpty() }
            if(node.isVisibleToUser && node.isEnabled && text==label && !node.isPassword) matches.add(node)
            for(i in 0 until node.childCount) node.getChild(i)?.let { walk(it,depth+1) }
        }
        walk(root,0)
        if(matches.size!=1) return result("ambiguous")
        val target=matches.single()
        val bounds=Rect(); target.getBoundsInScreen(bounds)
        if(command.optString("bounds")!=bounds.flattenToString()) return result("stale")
        consumed.add(id)
        val ok=when(command.optString("action")) {
            "click" -> target.isClickable && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            "scroll_forward" -> target.isScrollable && target.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            "scroll_backward" -> target.isScrollable && target.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            "input" -> {
                val text=command.optString("text")
                target.isEditable && text.length<=1000 && !LiveWire.sensitive(text) && target.performAction(
                    AccessibilityNodeInfo.ACTION_SET_TEXT,Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,text) })
            }
            else -> false
        }
        // Accepted by Android is not verified completion: the daemon must inspect a newer observation.
        return result(if(ok) "dispatched" else "rejected")
    }
}
