package com.example.autoclicker

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView

class AutoClickService : AccessibilityService() {

    companion object {
        var instance: AutoClickService? = null
    }

    private lateinit var windowManager: WindowManager
    private var plusTargetView: TextView? = null
    private lateinit var plusTargetParams: WindowManager.LayoutParams

    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var isScriptRunning = false
    private var scriptThread: Thread? = null

    private data class LoopFrame(val startIndex: Int, var remaining: Int)

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {
        stopScript()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopScript()
        hidePlusTarget()
        instance = null
    }

    fun performBackAction() {
        performGlobalAction(GLOBAL_ACTION_BACK)
    }

    fun performHomeAction() {
        performGlobalAction(GLOBAL_ACTION_HOME)
    }

    fun isPlusTargetVisible(): Boolean = plusTargetView != null

    @SuppressLint("ClickableViewAccessibility")
    fun showPlusTarget() {
        if (plusTargetView != null) return
        plusTargetView = TextView(this).apply {
            text = "+"
            textSize = 24f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#BBFF0000"))
                setStroke(4, Color.WHITE)
            }
        }
        val size = 120
        plusTargetParams = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 400
            y = 700
        }

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        plusTargetView?.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = plusTargetParams.x
                    initialY = plusTargetParams.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    plusTargetParams.x = initialX + (event.rawX - touchX).toInt()
                    plusTargetParams.y = initialY + (event.rawY - touchY).toInt()
                    windowManager.updateViewLayout(plusTargetView, plusTargetParams)
                    true
                }
                else -> false
            }
        }
        windowManager.addView(plusTargetView, plusTargetParams)
    }

    fun hidePlusTarget() {
        plusTargetView?.let {
            windowManager.removeView(it)
            plusTargetView = null
        }
    }

    // ဘယ်လောက်ရှည်တဲ့ script ဖြစ်ဖြစ် memory မပြည့်ဘဲ Nested Loop နဲ့ run နိုင်တဲ့ Stack Engine
    fun runScript(rawScript: String) {
        stopScript()
        // Block comments /* ... */ ဖယ်ရှား
        val stripped = rawScript.replace(Regex("/\*[\s\S]*?\*/"), "")
        // Semicolon သို့မဟုတ် Newline နဲ့ အဆင့်တိုင်း ခွဲထုတ် (JS-style & Macro ၂ မျိုးလုံးရ)
        val lines = stripped.split(Regex("[\r\n]+"))
            .map { it.trim().removeSuffix(";").trim() }
            .filter {
                it.isNotEmpty() &&
                !it.startsWith("#") &&
                !it.startsWith("//") &&
                !it.startsWith("await ") || it.lowercase().startsWith("await ")
            }
            .map { if (it.lowercase().startsWith("await ")) it.substring(6).trim() else it }

        if (lines.isEmpty()) return

        isScriptRunning = true
        scriptThread = Thread {
            try {
                val loopStack = ArrayDeque<LoopFrame>()
                var ip = 0
                while (ip < lines.size && isScriptRunning) {
                    val line = lines[ip]
                    val lower = line.lowercase()

                    if (lower.startsWith("loop ") || lower.startsWith("repeat ")) {
                        val countStr = line.substringAfter(" ").trim().trimEnd('{').trim()
                        val count = countStr.toIntOrNull()?.coerceAtLeast(1) ?: 1
                        loopStack.addLast(LoopFrame(ip + 1, count))
                        ip++
                    } else if (lower == "end" || lower == "}") {
                        if (loopStack.isNotEmpty()) {
                            val top = loopStack.last()
                            top.remaining--
                            if (top.remaining > 0) {
                                ip = top.startIndex
                            } else {
                                loopStack.removeLast()
                                ip++
                            }
                        } else {
                            ip++
                        }
                    } else {
                        executeFlexibleLine(line)
                        ip++
                    }
                }
            } catch (_: InterruptedException) {
            } finally {
                isScriptRunning = false
            }
        }.apply { start() }
    }

    fun stopScript() {
        isScriptRunning = false
        scriptThread?.interrupt()
        scriptThread = null
    }

    private fun resolveX(token: String): Float? {
        val clean = token.trim().trim('"', ''')
        val width = resources.displayMetrics.widthPixels.toFloat()
        return if (clean.endsWith("%")) {
            clean.dropLast(1).toFloatOrNull()?.let { (it / 100f) * width }
        } else {
            clean.toFloatOrNull()
        }
    }

    private fun resolveY(token: String): Float? {
        val clean = token.trim().trim('"', ''')
        val height = resources.displayMetrics.heightPixels.toFloat()
        return if (clean.endsWith("%")) {
            clean.dropLast(1).toFloatOrNull()?.let { (it / 100f) * height }
        } else {
            clean.toFloatOrNull()
        }
    }

    private fun tokenize(line: String): List<String> {
        // Supports BOTH:
        //   swipe 50% 80% 50% 25% 300
        //   swipe("50%", "80%", "50%", "25%", 300)
        //   clickText("Like")
        val normalized = line
            .replace("(", " ")
            .replace(")", " ")
            .replace(",", " ")
        return normalized.trim().split(Regex("\s+")).filter { it.isNotEmpty() }
    }

    private fun executeFlexibleLine(line: String) {
        val parts = tokenize(line)
        if (parts.isEmpty()) return
        val cmd = parts[0].lowercase()

        when (cmd) {
            "tap", "click", "clickxy" -> {
                if (parts.size >= 3) {
                    val x = resolveX(parts[1]) ?: return
                    val y = resolveY(parts[2]) ?: return
                    handler.post { tapAt(x, y, 50L) }
                }
            }
            "hold", "longpress", "press" -> {
                if (parts.size >= 4) {
                    val x = resolveX(parts[1]) ?: return
                    val y = resolveY(parts[2]) ?: return
                    val ms = parts[3].trim('"', ''').toLongOrNull()?.coerceAtLeast(50L) ?: 600L
                    handler.post { tapAt(x, y, ms) }
                }
            }
            "swipe", "scroll", "drag" -> {
                if (parts.size >= 5) {
                    val x1 = resolveX(parts[1]) ?: return
                    val y1 = resolveY(parts[2]) ?: return
                    val x2 = resolveX(parts[3]) ?: return
                    val y2 = resolveY(parts[4]) ?: return
                    val ms = parts.getOrNull(5)?.trim('"', ''')?.toLongOrNull()?.coerceAtLeast(50L) ?: 300L
                    handler.post { swipeGesture(x1, y1, x2, y2, ms) }
                }
            }
            "text", "clicktext", "find" -> {
                val rawArg = if (line.contains("(")) {
                    line.substringAfter("(").substringBeforeLast(")").trim().trim('"', ''')
                } else {
                    line.substringAfter(" ", "").trim().trim('"', ''')
                }
                if (rawArg.isNotEmpty()) {
                    handler.post { findAndClickInOtherApps(rawArg) }
                }
            }
            "wait", "sleep", "delay" -> {
                val ms = parts.getOrNull(1)?.trim('"', ''')?.toLongOrNull()?.coerceAtLeast(0L) ?: 500L
                Thread.sleep(ms)
            }
            "back" -> handler.post { performBackAction() }
            "home" -> handler.post { performHomeAction() }
        }
    }

    private fun tapAt(x: Float, y: Float, durationMs: Long) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun swipeGesture(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long) {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun findAndClickInOtherApps(keyword: String): Boolean {
        val query = keyword.lowercase()
        val roots = mutableListOf<AccessibilityNodeInfo>()

        windows?.forEach { window ->
            val r = window.root
            if (r != null && r.packageName?.toString() != packageName) {
                roots.add(r)
            }
        }
        if (roots.isEmpty()) {
            val activeRoot = rootInActiveWindow
            if (activeRoot != null && activeRoot.packageName?.toString() != packageName) {
                roots.add(activeRoot)
            }
        }

        for (root in roots) {
            val matches = mutableListOf<AccessibilityNodeInfo>()
            collectMatchingNodes(root, query, matches)
            for (node in matches) {
                if (clickNodeOrParent(node)) return true
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                if (!bounds.isEmpty) {
                    tapAt(bounds.exactCenterX(), bounds.exactCenterY(), 50L)
                    return true
                }
            }
        }
        return false
    }

    private fun collectMatchingNodes(
        node: AccessibilityNodeInfo?,
        query: String,
        out: MutableList<AccessibilityNodeInfo>
    ) {
        if (node == null) return
        val text = node.text?.toString()?.lowercase().orEmpty()
        val desc = node.contentDescription?.toString()?.lowercase().orEmpty()

        if ((text.contains(query) || desc.contains(query)) && node.isVisibleToUser) {
            out.add(node)
        }
        for (i in 0 until node.childCount) {
            collectMatchingNodes(node.getChild(i), query, out)
        }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        var depth = 0
        while (current != null && depth < 5) {
            if (current.isClickable) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
            depth++
        }
        return false
    }
}
