package dev.skydroid

import android.accessibilityservice.AccessibilityService
import android.app.AlertDialog
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo as Node

class Controls : AccessibilityService() {
    companion object {
        internal var instance: Controls? = null
            private set
    }
    private val windows by lazy { getSystemService(WindowManager::class.java) }
    private var indicator: Indicator? = null
    private var bubble: ControlBubble? = null
    private var review: AlertDialog? = null
    private var revision = 0
    private var snapshot: List<Target> = emptyList()

    override fun onServiceConnected() { instance = this }
    override fun onInterrupt() { ShareService.active?.end() }
    override fun onDestroy() {
        if (instance === this) {
            instance = null
            ShareService.active?.end()
        }
        super.onDestroy()
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (ShareService.active != null && event.isPassword) ShareService.active?.end()
    }

    private fun allowed(root: Node): Boolean {
        val pkg = root.packageName?.toString() ?: return false
        return isUnlocked() && pkg != packageName && pkg != "android" &&
            !pkg.endsWith(".settings") && !pkg.endsWith(".systemui") &&
            !pkg.contains("permissioncontroller") && !pkg.contains("packageinstaller") &&
            root.findFocus(Node.FOCUS_INPUT)?.isPassword != true && !root.isPassword
    }

    internal val shareable get() = runCatching {
        ShareService.active != null && review == null && rootInActiveWindow?.let(::allowed) == true
    }.getOrDefault(false)

    private fun params(w: Int, h: Int, extra: Int) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or extra,
        PixelFormat.TRANSLUCENT
    ).apply {
        @Suppress("RtlHardcoded")
        gravity = Gravity.LEFT or Gravity.TOP
        setFitInsetsTypes(0)
    }

    internal fun showControl(stop: () -> Unit) {
        val layer = Indicator(this)
        indicator = layer
        windows.addView(layer, params(-1, -1, WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE))
        val layout = params(1, 1, 0)
        val disc = ControlBubble(this, move = { p ->
            layout.x = p.x
            layout.y = p.y
            bubble?.takeIf { it.isAttachedToWindow }?.let { windows.updateViewLayout(it, layout) }
        }, redrawHint = layer::postInvalidateOnAnimation)
        bubble = disc
        layer.bubble = disc
        val bounds = windows.maximumWindowMetrics.bounds
        disc.begin(true, this, bounds.width(), bounds.height())
        disc.setOnClickListener { stop() }
        layout.width = disc.diameter
        layout.height = disc.diameter
        windows.addView(disc, layout)
        disc.show(AgentState.PREPARING, null)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val bounds = windows.maximumWindowMetrics.bounds
        bubble?.resize(bounds.width(), bounds.height())
        snapshot = emptyList()
    }

    internal fun listening() = bubble?.show(AgentState.LISTENING, null)

    internal fun hideControl() {
        review?.dismiss()
        review = null
        listOfNotNull(bubble, indicator).forEach { runCatching { windows.removeView(it) } }
        bubble = null
        indicator = null
        snapshot = emptyList()
    }

    private data class Target(val node: Node, val label: String, val bounds: Rect, val window: Int, val pkg: String) {
        fun matches(root: Node): Boolean {
            if (window != root.windowId || pkg != root.packageName.toString() || !node.refresh()) return false
            return node.isVisibleToUser && node.isEnabled && !node.isPassword &&
                bounds == Rect().also(node::getBoundsInScreen) && label == describe(node)
        }
        companion object {
            fun describe(n: Node) = (n.contentDescription ?: n.text ?: n.hintText ?: n.className)
                .toString().replace('\n', ' ').take(80)
        }
    }

    private fun inspect(root: Node): String {
        val queue = ArrayDeque<Node>()
        queue.add(root)
        val items = mutableListOf<Target>()
        var count = 0
        while (queue.isNotEmpty() && count++ < 350 && items.size < 50) {
            val node = queue.removeFirst()
            if (!node.isVisibleToUser || node.isPassword) continue
            if (node.isEnabled && (node.isClickable || node.isEditable || node.isScrollable)) {
                items.add(Target(node, Target.describe(node), Rect().also(node::getBoundsInScreen),
                    node.windowId, node.packageName.toString()))
            }
            for (i in 0 until minOf(node.childCount, 64)) node.getChild(i)?.let(queue::add)
        }
        snapshot = items
        revision++
        return "Screen revision $revision\n" + items.mapIndexed { i, t ->
            "ref ${i + 1} ${if (t.node.isEditable) "field" else "control"} ${t.label}"
        }.joinToString("\n")
    }

    internal fun execute(a: LiveAction, valid: () -> Boolean, result: (String) -> Unit) {
        if (!valid() || review != null || !shareable) return result("Screen unavailable. Stop.")
        val root = rootInActiveWindow?.takeIf(::allowed) ?: return result("No active screen.")
        if (a.action == "read_screen") return result(inspect(root))
        val target = if (a.revision != revision) null else if (a.action == "scroll")
            snapshot.firstOrNull { it.node.isScrollable } else snapshot.getOrNull(a.ref - 1)
        snapshot = emptyList()
        if (a.action in setOf("tap", "type", "scroll") && target?.matches(root) != true)
            return result("Stale target. Read the screen again.")

        fun perform() {
            if (!valid() || !shareable) return result("Cancelled.")
            val now = rootInActiveWindow?.takeIf(::allowed) ?: return result("No screen.")
            if (target != null && !target.matches(now)) return result("Target changed. Stop.")
            bubble?.show(AgentState.ACTING, null)
            val ok = runCatching {
                when (a.action) {
                    "open" -> launchApp(a.text)
                    "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
                    "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
                    "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
                    "scroll" -> target!!.node.performAction(when (a.text) {
                        "up" -> Node.AccessibilityAction.ACTION_SCROLL_UP.id
                        "down" -> Node.AccessibilityAction.ACTION_SCROLL_DOWN.id
                        "left" -> Node.AccessibilityAction.ACTION_SCROLL_LEFT.id
                        else -> Node.AccessibilityAction.ACTION_SCROLL_RIGHT.id
                    })
                    "tap" -> {
                        val pos = target!!.bounds
                        bubble?.avoid(pos.exactCenterX(), pos.exactCenterY())
                        indicator?.clickAt(pos.exactCenterX(), pos.exactCenterY())
                        target.node.performAction(Node.ACTION_CLICK)
                    }
                    "type" -> target!!.node.isEditable && target.node.performAction(Node.ACTION_SET_TEXT,
                        Bundle().apply { putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, a.text) })
                    else -> false
                }
            }.getOrDefault(false)
            listening()
            result(if (ok) "Action dispatched. Verify with a fresh read." else "Action unavailable.")
        }

        if (a.action !in setOf("type", "tap")) return perform()
        val t = checkNotNull(target)
        val task = if (a.action == "tap") "Tap “${t.label}”" else "Replace “${t.label}” with “${a.text}”"
        bubble?.show(AgentState.WAITING, null)
        var accepted = false
        val dialog = AlertDialog.Builder(this).setTitle("Allow this action?")
            .setMessage("$task in ${t.pkg}?")
            .setNegativeButton("Decline", null).setPositiveButton("Allow") { _, _ -> accepted = true }.create()
        dialog.window?.setType(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        review = dialog
        dialog.setOnDismissListener {
            review = null
            if (accepted) indicator?.postDelayed({ perform() }, 180)
            else { listening(); result("Declined. Stop.") }
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
        indicator?.postDelayed({ if (review === dialog) dialog.dismiss() }, 20_000)
    }

    private fun launchApp(label: String): Boolean {
        val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val app = packageManager.queryIntentActivities(launch, 0).singleOrNull {
            it.loadLabel(packageManager).toString().equals(label.trim(), ignoreCase = true)
        } ?: return false
        if (app.activityInfo.packageName == packageName) return false
        startActivity(launch.setClassName(app.activityInfo.packageName, app.activityInfo.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        return true
    }
}
