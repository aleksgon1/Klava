@file:Suppress("DEPRECATION")

package ru.lad.ime

import android.graphics.Rect
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import kotlin.math.roundToInt

/** TalkBack sees the same rectangles and actions as a touch user, including held variants. */
internal class KeysAccessibility(
    private val host: View,
    private val zones: () -> List<Zone>,
    private val config: () -> KeysConfig,
    private val click: (Zone) -> Unit,
    private val longClick: (Zone) -> Unit
) : AccessibilityNodeProvider() {
    private val manager = host.context.getSystemService(AccessibilityManager::class.java)
    private val origin = IntArray(2)
    var focused = 0
        private set
    private var hovering = 0

    fun refresh() {
        focused = 0
        hovering = 0
        if (manager?.isEnabled == true && host.isAttachedToWindow)
            host.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    }

    private fun hasMenu(z: Zone): Boolean {
        val c = config()
        return !c.secure && (z.key.options.isNotEmpty() || z.key.value == ":lang"
            || (z.key.value == "," && c.globe == "hidden"))
    }

    override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
        val keys = zones()
        if (virtualViewId == HOST_VIEW_ID) {
            val parent = AccessibilityNodeInfo.obtain(host)
            host.onInitializeAccessibilityNodeInfo(parent)
            parent.className = "android.view.ViewGroup"
            parent.isFocusable = false
            parent.isClickable = false
            for (i in keys.indices) parent.addChild(host, i + 1)
            return parent
        }
        val z = keys.getOrNull(virtualViewId - 1) ?: return null
        return AccessibilityNodeInfo.obtain().apply {
            setSource(host, virtualViewId)
            setParent(host)
            packageName = host.context.packageName
            className = "android.widget.Button"
            contentDescription = z.key.description(config())
            isEnabled = true
            isFocusable = true
            isClickable = true
            isPassword = config().secure
            isVisibleToUser = host.isShown
            isAccessibilityFocused = virtualViewId == focused
            addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
            if (hasMenu(z)) {
                isLongClickable = true
                addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK)
            }
            addAction(if (isAccessibilityFocused)
                AccessibilityNodeInfo.AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS
                else AccessibilityNodeInfo.AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS)
            val rect = Rect(z.left.roundToInt(), z.top.roundToInt(), z.right.roundToInt(), z.bottom.roundToInt())
            setBoundsInParent(rect)
            host.getLocationOnScreen(origin)
            rect.offset(origin[0], origin[1])
            setBoundsInScreen(rect)
        }
    }

    override fun findFocus(focus: Int): AccessibilityNodeInfo? =
        if (focus == AccessibilityNodeInfo.FOCUS_ACCESSIBILITY && focused > 0)
            createAccessibilityNodeInfo(focused) else null

    private fun send(id: Int, type: Int) {
        if (manager?.isEnabled != true) return
        val z = zones().getOrNull(id - 1) ?: return
        val event = AccessibilityEvent.obtain(type).apply {
            setSource(host, id)
            className = "android.widget.Button"
            packageName = host.context.packageName
            isEnabled = true
            isPassword = config().secure
            if (!isPassword) contentDescription = z.key.description(config())
        }
        host.parent?.requestSendAccessibilityEvent(host, event)
    }

    override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
        if (virtualViewId == HOST_VIEW_ID) return host.performAccessibilityAction(action, arguments)
        val z = zones().getOrNull(virtualViewId - 1) ?: return false
        when (action) {
            AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                if (focused == virtualViewId) return false
                send(focused, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                focused = virtualViewId
                send(focused, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
                host.invalidate()
            }
            AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> {
                if (focused != virtualViewId) return false
                focused = 0
                send(virtualViewId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                host.invalidate()
            }
            AccessibilityNodeInfo.ACTION_CLICK -> {
                send(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED)
                click(z)
            }
            AccessibilityNodeInfo.ACTION_LONG_CLICK -> {
                if (!hasMenu(z)) return false
                send(virtualViewId, AccessibilityEvent.TYPE_VIEW_LONG_CLICKED)
                longClick(z)
            }
            else -> return false
        }
        return true
    }

    fun hover(event: MotionEvent): Boolean {
        if (manager?.isTouchExplorationEnabled != true) return false
        val id = when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE ->
                zones().indexOfFirst { it.contains(event.x, event.y) } + 1
            MotionEvent.ACTION_HOVER_EXIT -> 0
            else -> return false
        }
        if (id != hovering) {
            send(id, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
            send(hovering, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
            hovering = id
        }
        return true
    }
}
