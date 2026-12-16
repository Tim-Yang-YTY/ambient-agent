package app.balltracker

import android.app.Activity
import android.app.AlertDialog
import android.os.Build
import android.text.InputType
import android.view.WindowManager
import android.widget.*

/** Process lifetime only. Never include these fields in settings, logs or the APK. */
internal object LiveSetup {
    class Access(val url:String, val key:String)
    var access:Access? = null
        private set

    fun show(a:Activity) {
        val pad=AndeeSkin.dp(a,20)
        val form=LinearLayout(a).apply { orientation=LinearLayout.VERTICAL; setPadding(pad,pad,pad,0) }
        form.addView(TextView(a).apply {
            text="Qwen Live Harness · 本机桥接\n连接令牌只在本次进程有效。请先在电脑启动 Harness，并通过 adb reverse 连接。Qwen API 密钥由电脑端配置。实时模式会向配置的模型发送麦克风与当前应用画面，可能产生费用。" +
                (if(Build.VERSION.SDK_INT>=34) "选「窗口」还会发送该应用画面，可能含个人信息。" else "") +
                "\n轻点顶部状态条停止。请勿用于敏感页面。"
        })
        fun field(label:String, secret:Boolean=false) = EditText(a).apply {
            hint=label
            setSingleLine()
            isSaveEnabled=false
            importantForAutofill=android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            if(secret) inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            form.addView(this)
        }
        val token=field("本机 Harness 连接令牌（至少32位）", true)
        val dialog=AlertDialog.Builder(a).setTitle("实时指引 · "+if(access==null)"未配置" else "已配置")
            .setView(ScrollView(a).apply { addView(form) }).setNegativeButton("取消",null)
            .setNeutralButton("清除") { _,_ -> access=null; TrackerService.instance?.endLive() }
            .setPositiveButton("本次使用",null).create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val url="ws://127.0.0.1:19301"
            val key=token.text.toString().trim()
            when {
                key.length<32 || key.any { it.code !in 33..126 } -> token.error="请检查连接令牌"
                else -> {
                    TrackerService.instance?.endLive()
                    access=Access(url,key)
                    token.text.clear()
                    dialog.dismiss()
                    Toast.makeText(a,"打开目标应用，点球选择实时模式",Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
