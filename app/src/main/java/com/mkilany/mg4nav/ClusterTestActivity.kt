package com.mkilany.mg4nav

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup
import android.widget.*

class ClusterTestActivity : Activity() {
    private lateinit var logView: TextView
    private lateinit var client: SaicMapServiceClient
    private lateinit var nav: ClusterNav

    private fun log(s: String) = runOnUiThread { logView.append(s + "\n") }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        client = SaicMapServiceClient(applicationContext, ::log)
        nav = ClusterNav(client, ::log)
        val prefs = getSharedPreferences("mg4nav", MODE_PRIVATE)
        nav.guideStart = prefs.getInt("guideStart", 1)
        nav.guideFinish = prefs.getInt("guideFinish", 0)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }
        fun btn(t: String, f: () -> Unit) = Button(this).apply { text = t; setOnClickListener { f() } }
        fun num(hint: String, v: Int) = EditText(this).apply {
            this.hint = hint; setText(v.toString()); inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val startE = num("guide START value", nav.guideStart)
        val finishE = num("guide FINISH value", nav.guideFinish)
        val row = LinearLayout(this).apply { addView(startE); addView(finishE) }
        fun sync() {
            nav.guideStart = startE.text.toString().toIntOrNull() ?: 1; nav.guideFinish = finishE.text.toString().toIntOrNull() ?: 0
            prefs.edit().putInt("guideStart", nav.guideStart).putInt("guideFinish", nav.guideFinish).apply()
        }

        root.addView(TextView(this).apply { text = "MG4 cluster test (M1). Values below are saved and used by the map app." })
        root.addView(row)
        root.addView(btn("1. Bind MapService") { client.bind() })
        root.addView(btn("2. Play fake route to cluster") { sync(); nav.start() })
        root.addView(btn("3. END guidance (clean)") { sync(); nav.stop() })
        root.addView(btn("Unbind") { nav.stop(); client.unbind() })
        logView = TextView(this)
        root.addView(ScrollView(this).apply { addView(logView) })
        setContentView(root)
    }

    override fun onDestroy() {
        if (client.isConnected) nav.stop()
        client.unbind()
        super.onDestroy()
    }
}
