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
            text="北京地域 · Qwen3.8 Omni Flash Realtime\n密钥只在本次进程有效。每次在球上选择实时模式后，目标和当前应用的部分控件文字会发给阿里云，可能产生费用。" +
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
        val space=field("Workspace ID")
        val token=field("DashScope API Key", true)
        val dialog=AlertDialog.Builder(a).setTitle("实时指引 · "+if(access==null)"未配置" else "已配置")
            .setView(ScrollView(a).apply { addView(form) }).setNegativeButton("取消",null)
            .setNeutralButton("清除") { _,_ -> access=null; TrackerService.instance?.endLive() }
            .setPositiveButton("本次使用",null).create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val url=runCatching { LiveWire.endpoint(space.text.toString().trim()) }.getOrNull()
            val key=token.text.toString().trim()
            when {
                url==null -> space.error="仅填写工作空间 ID"
                key.length<8 || key.any { it.code !in 33..126 } -> token.error="请检查密钥"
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
