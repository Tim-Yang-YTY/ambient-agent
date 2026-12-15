package app.balltracker

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The one place a person can say what they want: tap the ball to type, long-press to
 * speak. A short card with a field, two buttons, and nothing else.
 *
 * It is an accessibility overlay, so it needs no extra grant and disappears with the
 * service. Unlike the guide layer it *is* touchable and focusable — that is the point.
 */
internal class AskPanel(
    private val svc: AccessibilityService,
    private val onAsk: (String) -> Unit,
    private val onLive: (String, String, Boolean) -> Unit,
    /** Ball may go back to the edge when the panel is closed without a request. */
    private val onClosed: (Boolean) -> Unit = {},
    /** Bottom of the enlarged ball, for the voice layout under it. */
    private val ballBottom: () -> Int = { 0 },
    /**
     * Top edge of the keyboard, from the accessibility window list. A floating overlay
     * window does not receive IME insets and its visible frame is the whole screen, so
     * this is the one signal that works on every ROM here.
     */
    private val imeTop: () -> Int = { 0 },
) {
    companion object {
        private const val TAG = "BallTracker"
    }

    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = svc.resources.displayMetrics.density
    private val main = Handler(Looper.getMainLooper())

    private var host: LinearLayout? = null
    private var contextView: TextView? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var field: EditText? = null
    private var hint: TextView? = null
    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var panelVoice = false
    private var mode=0
    private var owner=""
    private var modes: AndeeSkin.Segmented?=null
    private val submitTask = Runnable {
        val q=pending
        pending=null
        if(q!=null) {
            if(mode==0) onAsk(q) else onLive(q,owner,mode==2)
        }
    }
    private var pending: String? = null
    private var imeNow = 0

    /** The keyboard can rise, fall and change height while the panel is open. */
    private val pollIme = object : Runnable {
        override fun run() {
            if (host == null) return
            val reported = host?.rootWindowInsets?.getInsets(WindowInsets.Type.ime())?.bottom ?: 0
            if (reported > 0) applyIme(reported) else applyImeTop(imeTop())
            main.postDelayed(this, 120L)
        }
    }

    private fun dp(v: Int): Int = (v * density + 0.5f).toInt()

    fun isShowing(): Boolean = host != null

    fun show(voice: Boolean, prefill: String? = null, context: String? = null) {
        main.removeCallbacks(submitTask)
        pending = null
        owner = svc.rootInActiveWindow?.packageName?.toString().orEmpty()
        mode=0
        panelVoice = voice
        val card = ensure() ?: return
        modes?.select(0,notify=false)
        val ctx = contextView
        if (ctx != null) {
            if (context.isNullOrBlank()) {
                ctx.visibility = View.GONE
            } else {
                ctx.visibility = View.VISIBLE
                ctx.text = "上下文 · $context"
            }
        }
        if (!prefill.isNullOrBlank()) field?.setText(prefill)
        // Voice: the ball has flown to the top and grown; the field belongs under it.
        // Typed: the card stays where the thumb is, at the bottom edge.
        panelParams?.let { lp ->
            if (voice) {
                lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                lp.y = (ballBottom() + dp(10)).coerceAtLeast(dp(64))
            } else {
                lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                lp.y = dp(20) + imeNow
            }
            runCatching { wm.updateViewLayout(card, lp) }
        }
        card.visibility = View.VISIBLE
        AndeeSkin.enter(card)
        // The keyboard is opened below; follow its top edge from the first frame on.
        imeNow = 0
        main.removeCallbacks(pollIme)
        main.post(pollIme)
        listening = false
        hint?.text = if (voice) "按住说话，或直接打字" else "要做什么？"
        if (!voice) field?.post {
            if (host !== card) return@post
            field?.requestFocus()
            // The window has focus a frame or two after it is added; asking too early
            // is dropped and the field sits there with no keyboard. Ask again once the
            // window is focused, and through the window controller as a second route.
            fun ask() {
                if (host !== card || panelVoice) return
                val f = field ?: return
                val im = svc.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                im.showSoftInput(f, InputMethodManager.SHOW_IMPLICIT)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    card.windowInsetsController?.show(WindowInsets.Type.ime())
                }
            }
            ask()
            main.postDelayed({ ask() }, 180L)
            main.postDelayed({ ask() }, 420L)
        }
        if (voice) main.postDelayed({ if (host === card && panelVoice) startVoice() }, 250L)
    }

    /**
     * Takes the window down instead of hiding it. A hidden but focused window can still be
     * `rootInActiveWindow` for a moment, and then the request would be read against our
     * own panel instead of the app.
     */
    fun hide(restoreBall: Boolean = true) {
        main.removeCallbacks(submitTask)
        pending = null
        stopVoice()
        field?.let {
            val im = svc.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            im.hideSoftInputFromWindow(it.windowToken, 0)
        }
        val h = host ?: return
        main.removeCallbacks(pollIme)
        host = null
        modes=null
        panelParams = null
        field = null
        hint = null
        imeNow = 0
        runCatching { wm.removeView(h) }
        onClosed(restoreBall)
    }

    fun destroy() {
        main.removeCallbacks(submitTask)
        stopVoice()
        main.removeCallbacks(pollIme)
        val h = host ?: return
        host = null
        field = null
        hint = null
        runCatching { wm.removeView(h) }
    }

    private fun submit() {
        val q = field?.text?.toString()?.trim().orEmpty()
        if (q.isEmpty()) return
        // A request takes the ball on to the guide; it must not first fly home.
        hide(restoreBall = false)
        // Let the app underneath take focus back before reading the screen.
        pending = q
        main.postDelayed(submitTask, 55L)
    }

    private fun ensure(): LinearLayout? {
        host?.let { return it }
        return try {
            val card = LinearLayout(svc).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(12), dp(10), dp(10))
                background = AndeeSkin.card(svc, dp(AndeeSkin.RADIUS_DP))
                elevation = dp(8).toFloat()
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            // A tap anywhere else means "never mind".
            card.isClickable = true
            card.setOnTouchListener { _, e ->
                if (e.action == MotionEvent.ACTION_OUTSIDE) {
                    hide()
                    true
                } else {
                    false
                }
            }

            val caption = TextView(svc).apply {
                text = "要做什么？"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, AndeeSkin.CAPTION_SP)
                setTextColor(AndeeSkin.MUTED)
                setPadding(dp(2), 0, 0, dp(2))
            }
            hint = caption
            contextView = TextView(svc).apply {
                visibility = View.GONE
                setTextSize(TypedValue.COMPLEX_UNIT_SP, AndeeSkin.CAPTION_SP)
                setTextColor(AndeeSkin.MUTED)
                setPadding(dp(2), 0, 0, dp(4))
            }

            val row = LinearLayout(svc).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val et = EditText(svc).apply {
                hint = "比如：把字体调大"
                setSingleLine(true)
                inputType = InputType.TYPE_CLASS_TEXT
                imeOptions = EditorInfo.IME_ACTION_SEND
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setTextColor(AndeeSkin.TITLE)
                setHintTextColor(0xFF9A9AA0.toInt())
                setBackground(null)
                setPadding(dp(4), dp(6), dp(4), dp(6))
            }
            field = et
            et.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    submit()
                    true
                } else {
                    false
                }
            }

            val micButton = TextView(svc).apply {
                text = "语音"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(AndeeSkin.ACCENT)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                isClickable = true
                setOnClickListener { startVoice() }
            }
            val send = TextView(svc).apply {
                text = "发送"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(AndeeSkin.ACCENT)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                isClickable = true
                setOnClickListener { submit() }
            }

            val cancel = TextView(svc).apply {
                text = "取消"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(AndeeSkin.MUTED)
                setPadding(dp(8), dp(8), dp(4), dp(8))
                isClickable = true
                setOnClickListener { hide() }
            }

            row.addView(et, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(micButton, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            row.addView(send, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            row.addView(cancel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            contextView?.let { card.addView(it) }
            if (LiveSetup.access!=null && owner.isNotEmpty() && owner!=svc.packageName) {
                val options=if(Build.VERSION.SDK_INT>=34) listOf("本地","实时文字","实时窗口") else listOf("本地","实时文字")
                val picker=AndeeSkin.Segmented(svc,options,0) { i ->
                    mode=i
                    caption.text=when(i) {
                        1 -> "本次向百炼发送目标和部分控件文字"
                        2 -> "本次共享应用画面和控件文字，避免隐私页面"
                        else -> "要做什么？"
                    }
                }
                modes=picker
                card.addView(picker,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(8) })
            }
            card.addView(caption)
            card.addView(row)

            // Keep the card above the keyboard. It is a window of its own at the bottom
            // edge, so the panel moves by changing the window's y; translating the view
            // would only move it inside a window surface that ends at the screen edge.
            // The keyboard's top comes from the accessibility window list ([imeTop]);
            // a floating overlay gets no IME insets and its visible frame is the screen.

            val dm = svc.resources.displayMetrics
            val lp = WindowManager.LayoutParams(
                (dm.widthPixels - dp(24)).coerceAtLeast(dp(200)),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                (WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                    or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                    or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS),
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = dp(20)
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                fitInsetsTypes = 0
                title = "AskPanel"
            }
            card.setOnApplyWindowInsetsListener { _, insets ->
                if (host === card) applyIme(insets.getInsets(WindowInsets.Type.ime()).bottom)
                insets
            }
            wm.addView(card, lp)
            host = card
            panelParams = lp
            card
        } catch (t: Throwable) {
            Log.e(TAG, "the ask panel could not be shown", t)
            null
        }
    }

    /**
     * The window's own y, not the view's translation: a view cannot draw above its
     * window. Typed layout sits at the bottom edge, so the IME height is added to its
     * offset from the bottom; the voice layout is at the top and never moves.
     */
    private fun applyImeTop(top: Int) {
        if (panelVoice) return
        // The window's gravity is measured against the display, navigation bar included;
        // displayMetrics.heightPixels leaves that bar out and puts the panel under the IME.
        val h = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.currentWindowMetrics.bounds.height()
        } else {
            svc.resources.displayMetrics.heightPixels
        }
        val ime = if (top in 1 until h - dp(60)) h - top else 0
        applyIme(ime)
    }

    private fun applyIme(ime: Int) {
        if (panelVoice) return
        if (ime < 0) return
        if (imeNow != 0 && ime != 0 && kotlin.math.abs(ime - imeNow) < dp(2)) return
        if (ime == imeNow) return
        imeNow = ime
        val lp = panelParams ?: return
        if ((lp.gravity and Gravity.VERTICAL_GRAVITY_MASK) != Gravity.BOTTOM) return
        lp.y = dp(20) + ime
        host?.let { runCatching { wm.updateViewLayout(it, lp) } }
    }

    private fun startVoice() {
        if (listening) return
        if (svc.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            hint?.text = "没有麦克风权限，先打字吧"
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(svc)) {
            hint?.text = "这台设备没有语音识别，先打字吧"
            return
        }
        val r = try {
            SpeechRecognizer.createSpeechRecognizer(svc)
        } catch (t: Throwable) {
            hint?.text = "语音启动失败，先打字吧"
            return
        }
        recognizer = r
        listening = true
        hint?.text = "在听…"
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(bundle: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onError(error: Int) {
                listening = false
                hint?.text = "没听清，再说一次或直接打字"
                stopVoice()
            }

            override fun onResults(results: Bundle?) {
                listening = false
                val heard = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                stopVoice()
                if (heard.isNullOrEmpty()) {
                    hint?.text = "没听清，再说一次或直接打字"
                } else {
                    field?.setText(heard)
                    submit()
                }
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        r.startListening(intent)
    }

    private fun stopVoice() {
        listening = false
        recognizer?.let {
            runCatching { it.stopListening() }
            runCatching { it.destroy() }
        }
        recognizer = null
    }
}
