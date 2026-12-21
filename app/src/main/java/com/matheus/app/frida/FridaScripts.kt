package com.matheus.app.frida

/**
 * Pure generators for ready-to-run Frida Java scripts.
 *
 * These are intentionally independent of Android so the chat agent and unit
 * tests can generate and inspect a script before any session is started.
 */
object FridaScripts {
    data class Preset(val id: String, val title: String, val description: String, val source: String)

    private val identifier = Regex("[A-Za-z_$][A-Za-z0-9_$]*")
    private val classNamePattern = Regex("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*")

    fun presets(): List<Preset> = listOf(
        Preset("network", "تتبع الشبكة", "يراقب URL وOkHttp وSocket دون تعديل البيانات", networkTraceScript()),
        Preset("crypto", "تتبع التشفير", "يراقب Cipher وMessageDigest وMac دون كشف مفاتيح خام افتراضياً", cryptoTraceScript())
    )

    /**
     * Generates a hook for every overload of [methodName].
     *
     * When [scriptBody] is supplied it is inserted after the original call and
     * may use `args` (JavaScript array), `retval`, `className`, and
     * `methodName`. It may assign `retval` to replace the return value. The
     * body is trusted code supplied by the user/agent and is not escaped.
     */
    fun generateHookScript(className: String, methodName: String, scriptBody: String? = null): String {
        val cleanClass = className.trim()
        val cleanMethod = methodName.trim()
        require(classNamePattern.matches(cleanClass)) { "اسم الكلاس غير صالح: $className" }
        require(identifier.matches(cleanMethod) || cleanMethod == "\$init") { "اسم الدالة غير صالح: $methodName" }
        val body = scriptBody?.trim().orEmpty()
        return """
            'use strict';
            Java.perform(function () {
              var className = ${jsString(cleanClass)};
              var methodName = ${jsString(cleanMethod)};
              var Target = Java.use(className);
              var member = Target[methodName];
              if (!member) throw new Error('Method not found: ' + className + '.' + methodName);
              var overloads = member.overloads || [member];
              overloads.forEach(function (overload, overloadIndex) {
                overload.implementation = function () {
                  var args = Array.prototype.slice.call(arguments);
                  var startedAt = Date.now();
                  Matheus.emit('hook', className + '.' + methodName + '#' + overloadIndex + ' args=' + args.map(String).join(', '));
                  var retval = overload.apply(this, args);
                  ${if (body.isBlank()) "Matheus.emit('hook', className + '.' + methodName + '#' + overloadIndex + ' return=' + String(retval) + ' elapsedMs=' + (Date.now() - startedAt));" else body}
                  return retval;
                };
              });
              Matheus.emit('hook', 'Installed ' + overloads.length + ' overload hook(s) for ' + className + '.' + methodName);
            });
        """.trimIndent()
    }

    fun networkTraceScript(): String = """
        'use strict';
        Java.perform(function () {
          function hook(className, methodName, describe) {
            try {
              var Target = Java.use(className);
              var member = Target[methodName];
              if (!member) return;
              (member.overloads || [member]).forEach(function (overload) {
                overload.implementation = function () {
                  var args = Array.prototype.slice.call(arguments);
                  try { Matheus.emit('network', className + '.' + methodName + ' ' + describe(args, this)); } catch (e) {}
                  return overload.apply(this, args);
                };
              });
            } catch (e) {
              Matheus.emit('network', 'Unavailable ' + className + '.' + methodName + ': ' + e);
            }
          }
          hook('java.net.URL', '${'$'}init', function (args) { return args.map(String).join(' '); });
          hook('java.net.HttpURLConnection', 'connect', function (args, self) { return String(self.getURL()); });
          hook('okhttp3.OkHttpClient', 'newCall', function (args) { return String(args[0].url()); });
          hook('java.net.Socket', 'connect', function (args) { return args.map(String).join(' '); });
          Matheus.emit('network', 'Network trace hooks installed');
        });
    """.trimIndent()

    fun cryptoTraceScript(): String = """
        'use strict';
        Java.perform(function () {
          function hook(className, methodName, describe) {
            try {
              var Target = Java.use(className);
              var member = Target[methodName];
              if (!member) return;
              (member.overloads || [member]).forEach(function (overload) {
                overload.implementation = function () {
                  var args = Array.prototype.slice.call(arguments);
                  var retval = overload.apply(this, args);
                  try { Matheus.emit('crypto', className + '.' + methodName + ' ' + describe(args, retval, this)); } catch (e) {}
                  return retval;
                };
              });
            } catch (e) {
              Matheus.emit('crypto', 'Unavailable ' + className + '.' + methodName + ': ' + e);
            }
          }
          hook('javax.crypto.Cipher', 'getInstance', function (args) { return 'transformation=' + String(args[0]); });
          hook('javax.crypto.Cipher', 'doFinal', function (args, retval) {
            return 'inputBytes=' + (args[0] ? args[0].length : 0) + ' outputBytes=' + (retval ? retval.length : 0);
          });
          hook('java.security.MessageDigest', 'getInstance', function (args) { return 'algorithm=' + String(args[0]); });
          hook('javax.crypto.Mac', 'getInstance', function (args) { return 'algorithm=' + String(args[0]); });
          Matheus.emit('crypto', 'Crypto trace hooks installed');
        });
    """.trimIndent()

    private fun jsString(value: String): String = buildString {
        append('\'')
        value.forEach { ch ->
            when (ch) {
                '\\' -> append("\\\\")
                '\'' -> append("\\'")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                else -> append(ch)
            }
        }
        append('\'')
    }
}
