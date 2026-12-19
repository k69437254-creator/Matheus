package com.matheus.app.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64

/** Raven avatar supplied by Aram, stored as a compact Base64 asset so it survives text-only snapshot pushes. */
object MatheuxAvatar {
    @Volatile private var cached: Bitmap? = null

    fun bitmap(context: Context): Bitmap? {
        cached?.let { return it }
        return runCatching {
            val encoded = context.assets.open("matheux_avatar.jpg.b64")
                .bufferedReader().use { it.readText() }.replace("\\s".toRegex(), "")
            val bytes = Base64.decode(encoded, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.also { cached = it }
        }.getOrNull()
    }
}
