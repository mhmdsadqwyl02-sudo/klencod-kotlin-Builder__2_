package io.github.myapp.builder

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

class GitHub(private val repo: String, private val token: String) {
    fun call(path: String, body: JSONObject? = null, method: String = if (body == null) "GET" else "POST"): JSONObject {
        val c = URL("https://api.github.com/repos/$repo$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        c.useCaches = false
        c.setRequestProperty("Authorization", "Bearer $token")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        if (body != null) {
            c.doOutput = true
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val ok = c.responseCode < 300
        val text = (if (ok) c.inputStream else c.errorStream).bufferedReader().use { it.readText() }
        if (!ok) error("GitHub ${c.responseCode}: ${JSONObject(text).optString("message")}")
        return JSONObject(text)
    }

    fun upload(zip: InputStream, workflow: String, confirm: () -> Boolean, status: (String) -> Unit): String {
        val skip = Regex("(^|/)(build|\\.gradle|\\.idea|\\.git|__MACOSX)/|(^|/)(local\\.properties|keystore\\.properties|\\.env)$|\\.(jks|keystore|p12|apk|aab)$")
        val files = mutableMapOf<String, ByteArray>()
        ZipInputStream(zip).use { z ->
            generateSequence { z.nextEntry }.filter { !it.isDirectory && !skip.containsMatchIn(it.name) }
                .forEach { files[it.name] = z.readBytes() }
        }
        val settings = files.keys.filter { Regex("(^|/)settings\\.gradle(\\.kts)?$").containsMatchIn(it) }
            .minByOrNull { it.length } ?: error("لم أجد settings.gradle داخل الملف.")
        val root = settings.substring(0, settings.lastIndexOf('/') + 1)

        val info = call("")
        if (!info.getBoolean("private")) error("المستودع عام. اجعله خاصاً أولاً.")
        val branch = info.getString("default_branch")
        val head = call("/git/ref/heads/$branch").getJSONObject("object").getString("sha")
        val old = call("/git/trees/$head").getJSONArray("tree")
        val others = (0 until old.length()).any { old.getJSONObject(it).getString("path") !in listOf("README.md", ".gitignore", "LICENSE") }
        if (others && !confirm()) error("أُلغي الرفع.")

        val tree = JSONArray()
        fun add(path: String, data: ByteArray) {
            val blob = call("/git/blobs", JSONObject().put("content", Base64.encodeToString(data, Base64.NO_WRAP)).put("encoding", "base64"))
            tree.put(JSONObject().put("path", path).put("type", "blob").put("sha", blob.getString("sha"))
                .put("mode", if (path == "gradlew") "100755" else "100644"))
        }
        val wf = ".github/workflows/build-aab.yml"
        val project = files.filterKeys { it.startsWith(root) && it.removePrefix(root) != wf }
        project.entries.forEachIndexed { i, f ->
            status("رفع ${i + 1} من ${project.size}")
            add(f.key.removePrefix(root), f.value)
        }
        add(wf, workflow.toByteArray())
        val t = call("/git/trees", JSONObject().put("tree", tree)).getString("sha")
        val commit = call("/git/commits", JSONObject().put("message", "Upload project").put("tree", t)
            .put("parents", JSONArray().put(head))).getString("sha")
        call("/git/refs/heads/$branch", JSONObject().put("sha", commit), "PATCH")
        return commit
    }

    fun download(path: String, out: java.io.File) {
        var c = URL("https://api.github.com/repos/$repo$path").openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        c.setRequestProperty("Authorization", "Bearer $token")
        if (c.responseCode in 300..399) c = URL(c.getHeaderField("Location")).openConnection() as HttpURLConnection
        if (c.responseCode >= 300) error("تعذر التنزيل: ${c.responseCode}")
        c.inputStream.use { input -> out.outputStream().use { input.copyTo(it) } }
    }
}
