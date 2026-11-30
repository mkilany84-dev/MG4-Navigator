package com.mkilany.mg4nav

import android.app.Activity
import android.os.Bundle
import android.widget.ScrollView
import android.widget.TextView

class CrashActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val tv = TextView(this)
        tv.textSize = 14f
        tv.setPadding(24, 24, 24, 24)
        tv.setTextIsSelectable(true)
        tv.text = "MG4 Navigator crashed. Please photograph this screen.\n\n" + (intent.getStringExtra("trace") ?: "no trace")
        val sv = ScrollView(this); sv.addView(tv)
        setContentView(sv)
    }
}
