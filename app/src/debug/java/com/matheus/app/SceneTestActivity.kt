package com.matheus.app

import android.app.Activity
import android.os.Bundle
import android.widget.FrameLayout

/**
 * Minimal host activity (debug source set only, never in
 * release) for the Scene3D WebView instrumentation test. Launching the full MainActivity (Compose workshop, name
 * dialog, background services) on the 2-core TCG CI emulator
 * wedged the test for the full 360 s class timeout on runs
 * 50697084304 / 50700683288 / 50705826087 ("Tests 1/2 completed"
 * then hang), while the scene itself only needs a real window so
 * JS timers/rAF run. This activity provides exactly that window
 * and nothing else.
 */
class SceneTestActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(FrameLayout(this))
    }
}
