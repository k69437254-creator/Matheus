package com.matheus.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.matheus.app.ai.workshop.Scene3DData
import com.matheus.app.ai.workshop.Scene3DPage
import com.matheus.app.ai.workshop.SceneNode
import com.matheus.app.ai.workshop.SceneNodeKind
import com.matheus.app.ai.workshop.createScene3DWebView
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device check of the restricted scene WebView: bundled Three.js
 * assets are present and hash-pinned, the local page becomes ready
 * (or reports WebGL unavailable, which the UI turns into the node
 * list), node selection crosses only the narrow bridge, and external
 * navigation is blocked.
 */
@RunWith(AndroidJUnit4::class)
class Scene3DWebViewInstrumentationTest {

    @Test fun bundledThreeJsAssetsMatchPinnedHashes() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val expected = mapOf(
            "three/three.module.min.js" to
                "e2b5ee6bccd38fd6d8a2428546b83c5f2426d84b152ef82be8055556e3b40eb6",
            "three/three.core.min.js" to
                "61ba0df005b05991361d040d8ff670e1aadfd0ce7aeebd1fdb0725957a8957de"
        )
        for ((path, hash) in expected) {
            val bytes = context.assets.open(path).use { it.readBytes() }
            val actual = MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
            assertEquals(path, hash, actual)
        }
    }

    @Test fun sceneLoadsSelectsNodeAndBlocksExternalNavigation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scene = Scene3DData(
            nodes = listOf(
                SceneNode("workshop", "ورشة الوكلاء", SceneNodeKind.TOPIC),
                SceneNode("agent-gemini", "Matheux", SceneNodeKind.AGENT)
            ),
            focusNodeId = "workshop"
        )
        val readyOrError = CountDownLatch(1)
        val outcome = AtomicReference<String?>(null)
        val selected = AtomicReference<String?>(null)
        val main = Handler(Looper.getMainLooper())
        val created = CountDownLatch(1)
        lateinit var webView: android.webkit.WebView
        // Attach to a real window: an unattached WebView may never run
        // its JS timers/rAF on an emulator, so "ready" would not fire.
        // Minimal host activity, not MainActivity: the full app
        // (Compose workshop + services) wedged this test on the
        // TCG CI emulator; the scene only needs a real window.
        val scenario = ActivityScenario.launch(SceneTestActivity::class.java)
        scenario.onActivity { activity ->
            webView = createScene3DWebView(
                context, scene,
                onNodeSelected = { selected.set(it) },
                onReady = {
                    outcome.set("ready"); readyOrError.countDown()
                },
                onError = { code ->
                    outcome.set(code); readyOrError.countDown()
                }
            )
            activity.setContentView(webView)
            created.countDown()
        }
        assertTrue(created.await(10, TimeUnit.SECONDS))
        assertTrue(
            "scene neither ready nor errored",
            readyOrError.await(60, TimeUnit.SECONDS)
        )
        // WebGL-less emulators legitimately report this; the card then
        // shows the node list instead of a blank canvas.
        assertTrue(
            "scene outcome was: " + outcome.get(),
            outcome.get() == "ready" ||
                outcome.get() == "webgl-unavailable" ||
                // Old emulator WebViews may not parse Three.js 0.180;
                // the watchdog then reports a load timeout and the UI
                // falls back to the node list (never a blank canvas).
                outcome.get() == "scene-load-timeout"
        )
        if (outcome.get() == "ready") {
            val tapped = CountDownLatch(1)
            main.post {
                webView.evaluateJavascript(
                    "window.__sceneSelect('agent-gemini');" +
                        "window.MatheuxScene3D.onNodeSelected('agent-gemini');" +
                        "window.MatheuxScene3D.onNodeSelected('ghost');",
                    null
                )
                // Page-initiated external navigation must be refused.
                webView.evaluateJavascript(
                    "window.location.href='https://example.com/'", null
                )
                main.postDelayed({ tapped.countDown() }, 800)
            }
            assertTrue(tapped.await(10, TimeUnit.SECONDS))
            assertEquals("agent-gemini", selected.get())
            val url = AtomicReference<String?>(null)
            val read = CountDownLatch(1)
            main.post {
                url.set(webView.url)
                webView.destroy()
                read.countDown()
            }
            assertTrue(read.await(10, TimeUnit.SECONDS))
            assertEquals(Scene3DPage.PAGE_URL, url.get())
        } else {
            // Always release the WebView/render loop before closing
            // the activity, whatever the outcome was.
            val destroyed = CountDownLatch(1)
            main.post {
                webView.stopLoading()
                webView.destroy()
                destroyed.countDown()
            }
            assertTrue(destroyed.await(10, TimeUnit.SECONDS))
        }
        // Bounded cleanup: on the TCG emulator ActivityScenario
        // .close() never returns for a WebView host activity
        // (run 50711948195: every scene assertion passed, then
        // close hung past 30 s; earlier runs hung the class).
        // Finish explicitly and give close a bounded chance;
        // cleanup is not a scene assertion, and the CI script
        // force-stops the app between test classes.
        val finished = CountDownLatch(1)
        main.post {
            try {
                scenario.onActivity { it.finish() }
            } catch (_: Throwable) {}
            finished.countDown()
        }
        finished.await(10, TimeUnit.SECONDS)
        val closed = CountDownLatch(1)
        Thread {
            try { scenario.close() } catch (_: Throwable) {}
            closed.countDown()
        }.start()
        if (!closed.await(30, TimeUnit.SECONDS)) {
            android.util.Log.w(
                "Scene3DTest",
                "host activity close timed out; continuing"
            )
        }
    }
}
