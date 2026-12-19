package com.matheus.app.frida

/**
 * Pure, JVM-testable decisions for how Gadget is loaded.
 *
 * Root-cause context: the previous flow copied the embedded Gadget into the
 * writable `filesDir` and dlopen()ed that copy, only so that
 * `libfrida-gadget.config.so` could sit beside it. Loading executable code
 * from a writable app-data directory is exactly what modern Android
 * W^X/SELinux policy and the Android 16 writable-executable checks restrict,
 * and the isolated `:gadget` process died natively during that load.
 *
 * The documented Frida layout is the opposite: Gadget and its
 * `libfrida-gadget.config.so` live together in the APK native library
 * directory (extracted read-only by the package manager because both names
 * match `lib*.so`), and the config's script `path` may be an absolute
 * filesystem path. Matheus therefore bundles the config in `jniLibs`
 * pointing at the writable agent script in `filesDir`, and dlopen()s the
 * embedded, hash-verified Gadget directly from `nativeLibraryDir`.
 *
 * The bundled config can only name one absolute script path
 * (`/data/user/0/com.matheus.app/...`, the primary user). When the actual
 * `filesDir` differs (secondary user / work profile / adopted storage), the
 * planner falls back to a private copy whose config is generated for the
 * real path, and that copy is made read-only+executable before dlopen.
 */
object GadgetLoadPlan {
    enum class Source { EMBEDDED_NATIVE_DIR, PRIVATE_COPY }

    data class Plan(
        val source: Source,
        val libraryPath: String,
        val allowedDirectory: String,
        val configPath: String,
        val scriptPath: String,
        val reason: String
    ) {
        val embedded: Boolean get() = source == Source.EMBEDDED_NATIVE_DIR
    }

    const val GADGET_NAME = "libfrida-gadget.so"
    const val CONFIG_NAME = "libfrida-gadget.config.so"
    const val JAVA_BRIDGE_NAME = "libfrida-java-bridge.script.so"
    const val SCRIPT_NAME = "agent.js"

    /** Script path baked into the bundled jniLibs config (primary user). */
    const val BUNDLED_SCRIPT_PATH =
        "/data/user/0/com.matheus.app/files/frida/local-gadget/agent.js"

    /**
     * Chooses the load source. [embeddedConfigJson] is the content of the
     * config found beside the embedded Gadget, or null when absent.
     */
    fun choose(
        nativeLibraryDir: String?,
        privateRoot: String,
        embeddedLibraryExists: Boolean,
        embeddedConfigJson: String?
    ): Plan {
        val scriptPath = "$privateRoot/$SCRIPT_NAME"
        val privatePlan = { reason: String ->
            Plan(
                Source.PRIVATE_COPY,
                "$privateRoot/$GADGET_NAME",
                privateRoot,
                "$privateRoot/$CONFIG_NAME",
                scriptPath,
                reason
            )
        }
        if (nativeLibraryDir.isNullOrBlank() || !embeddedLibraryExists) {
            return privatePlan("embedded Gadget not present in nativeLibraryDir")
        }
        if (embeddedConfigJson.isNullOrBlank()) {
            return privatePlan("bundled $CONFIG_NAME missing beside embedded Gadget")
        }
        val configured = configScriptPath(embeddedConfigJson)
            ?: return privatePlan("bundled $CONFIG_NAME has no script path")
        if (!isScriptInteraction(embeddedConfigJson)) {
            return privatePlan("bundled $CONFIG_NAME is not a script interaction")
        }
        if (configured != scriptPath) {
            return privatePlan(
                "bundled config script path ($configured) does not match this " +
                    "user's filesDir script ($scriptPath); secondary user or adopted storage"
            )
        }
        return Plan(
            Source.EMBEDDED_NATIVE_DIR,
            "$nativeLibraryDir/$GADGET_NAME",
            nativeLibraryDir,
            "$nativeLibraryDir/$CONFIG_NAME",
            scriptPath,
            "embedded Gadget + bundled config match this user's script path"
        )
    }

    /** Extracts interaction.path from a Gadget config without a JSON dependency. */
    fun configScriptPath(configJson: String): String? =
        Regex(""""path"\s*:\s*"((?:\\.|[^"\\])*)"""")
            .find(configJson)?.groupValues?.get(1)
            ?.replace("\\/", "/")?.replace("\\\\", "\\")

    fun isScriptInteraction(configJson: String): Boolean =
        Regex(""""type"\s*:\s*"script"""").containsMatchIn(configJson) &&
            Regex(""""on_change"\s*:\s*"reload"""").containsMatchIn(configJson)

    /** Config written beside a private-copy Gadget (fallback path only). */
    fun configJson(scriptPath: String): String = """
        {
          "interaction": {
            "type": "script",
            "path": "${escapeJson(scriptPath)}",
            "on_change": "reload"
          },
          "teardown": "minimal"
        }
    """.trimIndent()

    /**
     * Fail-closed 16 KiB-page preflight: an unparseable alignment (0) is a
     * refusal, not a pass. A 4 KiB-aligned library on a 16 KiB-page device
     * aborts inside the linker, which is the crash this check exists to avoid.
     */
    fun isAlignmentCompatible(alignment: Long, pageSize: Long): Boolean =
        alignment > 0 && pageSize > 0 && alignment >= pageSize

    internal fun escapeJson(value: String): String = buildString {
        for (c in value) when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
        }
    }

    internal fun escapeJsString(value: String): String = escapeJson(value).replace("'", "\\'")
}

/**
 * Builds the agent script Gadget runs.
 *
 * Two deliberate changes from the previous wrapper:
 * 1. `Matheus.emit` appends the JSONL event natively via Frida's File API.
 *    It no longer goes through `Java.perform`/`Java.use`, so the self-check
 *    event does not depend on the Java bridge initializing inside the
 *    Activity-less `:gadget` process (a prime suspect in the native crash,
 *    and impossible on Frida 17 where the bridge is not bundled).
 * 2. `Java` is defined lazily: the bundled frida-java-bridge is only read
 *    and evaluated the first time a user script actually touches `Java`.
 *    Scripts that never use it never pay for, or crash inside, the bridge.
 */
object GadgetScriptWrapper {
    fun build(userSource: String, eventFilePath: String, javaBridgePath: String?): String {
        val events = GadgetLoadPlan.escapeJsString(eventFilePath)
        val bridge = javaBridgePath?.let { GadgetLoadPlan.escapeJsString(it) }
        val lazyJava = if (bridge == null) {
            """
            if (typeof globalThis.Java === 'undefined') {
              Object.defineProperty(globalThis, 'Java', { configurable: true, enumerable: true,
                get: function () { throw new Error('frida-java-bridge bundle is not available in this build'); } });
            }
            """.trimIndent()
        } else {
            """
            if (typeof globalThis.Java === 'undefined') {
              Object.defineProperty(globalThis, 'Java', { configurable: true, enumerable: true,
                get: function () {
                  delete globalThis.Java;
                  var __bridgeSource = File.readAllText('$bridge');
                  (0, eval)(__bridgeSource);
                  if (typeof globalThis.Java === 'undefined') {
                    throw new Error('frida-java-bridge bundle did not define the Java global');
                  }
                  return globalThis.Java;
                } });
            }
            """.trimIndent()
        }
        return """
            'use strict';
            var __matheusEventPath = '$events';
            var __matheusHandles = [];
            function __matheusAppendEvent(kind, message) {
              try {
                var line = JSON.stringify({ time: Date.now(), kind: String(kind), message: String(message) }) + '\n';
                var file = new File(__matheusEventPath, 'a');
                file.write(line);
                file.flush();
                file.close();
                return true;
              } catch (e) {
                try { console.error('[Matheus event sink] ' + e); } catch (ignored) {}
                return false;
              }
            }
            $lazyJava
            globalThis.Matheus = {
              emit: function (kind, message) { return __matheusAppendEvent(kind, message); },
              track: function (handle) { __matheusHandles.push(handle); return handle; },
              detachAll: function () { __matheusHandles.splice(0).forEach(function (handle) { try { handle.detach(); } catch (e) {} }); }
            };
            Matheus.emit('runtime', 'Gadget script entered in Matheus process');
            $userSource
        """.trimIndent()
    }
}
