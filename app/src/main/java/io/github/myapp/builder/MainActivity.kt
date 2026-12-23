package io.github.myapp.builder

import android.app.*
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.*
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val projects by lazy { File(filesDir, "projects").apply { mkdirs() } }
    private val library by lazy { File(filesDir, "library").apply { mkdirs() } }
    private val types = listOf("AAB", "APK", "AAB و APK")
    private val account by lazy { Account(this) }
    private var current: File? = null
    private var menu = false
    private var steps = listOf<Pair<String, String>>()
    private var started = 0L
    private var link = ""
    private var tab = 0
    private var busy = false
    private var status = ""
    private var saving: File? = null
    private lateinit var page: LinearLayout
    private val dark get() = prefs.getBoolean("dark", true)

    override fun onCreate(state: Bundle?) {
        setTheme(if (dark) android.R.style.Theme_Material_NoActionBar else android.R.style.Theme_Material_Light_NoActionBar)
        super.onCreate(state)
        tab = state?.getInt("tab") ?: 0
        if (android.os.Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 3)
        render()
    }

    private fun render() {
        page = column().apply { setPadding(dp(16), dp(16), dp(16), dp(16)) }
        val root = column().apply {
            fitsSystemWindows = true
            setBackgroundColor(Color.parseColor(if (dark) "#10141C" else "#F1F4F9"))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        root.addView(ScrollView(this).apply { addView(page) }, LinearLayout.LayoutParams(-1, 0, 1f))
        val bar = LinearLayout(this)
        listOf("مشاريع", "المكتبة", "الإعدادات").forEachIndexed { i, s ->
            bar.addView(button(s, i == tab) { tab = i; render() }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        if (current == null) root.addView(bar)
        val frame = FrameLayout(this).apply { addView(root) }
        setContentView(frame)
        when {
            current != null -> projectPage(current!!, frame)
            tab == 0 -> projectsPage()
            tab == 1 -> libraryPage()
            else -> settingsPage()
        }
    }

    private fun projectsPage() {
        title("البنّا")
        add(button("+ استيراد مشروع من ZIP", true) {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/zip").addCategory(Intent.CATEGORY_OPENABLE), 1)
        })
        if (status.isNotEmpty()) add(text(status))
        projects.listFiles()?.sortedByDescending { it.lastModified() }?.forEach { f ->
            add(button("${f.nameWithoutExtension}\nAndroid (Kotlin)  •  اضغط للفتح", false) { current = f; render() })
            add(button("حذف المشروع", false) { confirmDelete(f) })
        }
    }

    private fun libraryPage() {
        title("المكتبة")
        add(text("الملفات المبنية وسجلات الأخطاء محفوظة هنا."))
        library.listFiles()?.sortedByDescending { it.lastModified() }?.forEach { f ->
            add(text("${f.name}\n${f.length() / 1024} KB"))
            add(button("حفظ في الهاتف", true) { export(f) })
            add(button("حذف", false) { confirmDelete(f) })
        }
    }

    private fun settingsPage() {
        title("الإعدادات")
        if (account.token.isEmpty()) {
            val id = EditText(this).apply { hint = "Client ID (مرة واحدة فقط)"; setText(account.clientId) }
            add(id)
            add(button("تسجيل الدخول إلى GitHub", true) { account.clientId = id.text.toString().trim(); login() })
            add(button("كيف أحصل على Client ID؟", false) { browser("https://github.com/settings/applications/new", "فعّل Enable Device Flow ثم انسخ Client ID") })
        } else {
            add(text("الحساب: @${account.user}"))
            add(button("تسجيل الخروج", false) { if (!busy) { account.logout(); render() } })
        }
        add(button("نوع البناء: " + types[prefs.getInt("type", 0)], false) {
            prefs.edit().putInt("type", (prefs.getInt("type", 0) + 1) % 3).apply(); render()
        })
        add(button(if (dark) "المظهر: داكن" else "المظهر: فاتح", false) {
            if (!busy) { prefs.edit().putBoolean("dark", !dark).apply(); tab = 2; recreate() }
        })
    }

    private fun browser(url: String, hint: String): Dialog {
        val dialog = Dialog(this, android.R.style.Theme_Material_Light_NoActionBar)
        val web = android.webkit.WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = android.webkit.WebViewClient()
        web.loadUrl(url)
        val box = column().apply { fitsSystemWindows = true }
        box.addView(button("$hint\n(إغلاق)", true) { dialog.dismiss() })
        box.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        dialog.setContentView(box)
        dialog.show()
        return dialog
    }

    private fun login() {
        if (account.clientId.isEmpty()) return toast("أدخل Client ID أولاً")
        thread {
            try {
                val id = account.clientId
                val d = account.request("https://github.com/login/device/code", org.json.JSONObject().put("client_id", id).put("scope", "repo workflow"))
                val code = d.getString("user_code")
                var dialog: Dialog? = null
                runOnUiThread {
                    getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("code", code))
                    dialog = browser(d.getString("verification_uri"), "الرمز: $code (تم نسخه)")
                }
                var wait = d.getLong("interval")
                val end = System.currentTimeMillis() + d.getLong("expires_in") * 1000
                while (System.currentTimeMillis() < end) {
                    Thread.sleep(wait * 1000 + 500)
                    val r = account.request("https://github.com/login/oauth/access_token", org.json.JSONObject()
                        .put("client_id", id).put("device_code", d.getString("device_code"))
                        .put("grant_type", "urn:ietf:params:oauth:grant-type:device_code"))
                    if (r.has("access_token")) {
                        account.token = r.getString("access_token")
                        account.user = account.request("https://api.github.com/user").getString("login")
                        runOnUiThread { dialog?.dismiss(); toast("تم ربط الحساب"); render() }
                        return@thread
                    }
                    val err = r.optString("error")
                    if (err == "slow_down") wait += 5
                    else if (err != "authorization_pending") error(err)
                }
                error("انتهت صلاحية الرمز")
            } catch (e: Exception) { runOnUiThread { toast("فشل الدخول: ${e.message}") } }
        }
    }

    private fun projectPage(project: File, frame: FrameLayout) {
        add(button("☰  ${project.nameWithoutExtension}", false) { menu = true; render() })
        if (status.isNotEmpty()) add(text(status))
        if (busy) add(text("الوقت: ${(System.currentTimeMillis() - started) / 1000} ثانية"))
        steps.forEach { (name, state) ->
            val color = when (state) { "success" -> "#2EA44F"; "failure" -> "#D73A49"; "in_progress" -> "#F2A93B"; else -> "#8B949E" }
            add(text("●  $name").apply { setTextColor(Color.parseColor(color)) })
        }
        if (link.isNotEmpty()) add(button("صفحة البناء في GitHub", false) { browser(link, "GitHub") })
        if (!menu) return
        val panel = column().apply {
            setPadding(dp(16), dp(40), dp(16), dp(40))
            setBackgroundColor(Color.parseColor(if (dark) "#171C26" else "#FFFFFF"))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            isClickable = true
        }
        fun item(v: View) = panel.addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        item(text(if (account.user.isEmpty()) "لم يتم ربط حساب" else "@${account.user}"))
        item(button("بناء " + types[prefs.getInt("type", 0)], true) {
            menu = false
            when {
                busy -> toast("هناك عملية بناء جارية بالفعل")
                account.token.isEmpty() -> { current = null; tab = 2; toast("سجّل الدخول أولاً") }
                else -> build(project)
            }
            render()
        })
        item(button("المكتبة", false) { menu = false; current = null; tab = 1; render() })
        item(button("كل المشاريع", false) { menu = false; current = null; tab = 0; render() })
        item(button("إغلاق", false) { menu = false; render() })
        frame.addView(panel, FrameLayout.LayoutParams(dp(280), -1, android.view.Gravity.RIGHT))
    }

    private fun notify(message: String, done: Int, total: Int) {
        val manager = getSystemService(NotificationManager::class.java)
        val b = if (android.os.Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel("build", "البناء", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, "build")
        } else Notification.Builder(this)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        manager.notify(1, b.setSmallIcon(R.drawable.icon).setContentTitle("البنّا").setContentText(message)
            .setContentIntent(open).setOnlyAlertOnce(true).setProgress(total, done, false).setOngoing(total > 0).build())
    }

    private fun build(project: File) {
        busy = true
        steps = emptyList()
        link = ""
        started = System.currentTimeMillis()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val type = prefs.getInt("type", 0)
        val name = project.nameWithoutExtension + "_" + System.currentTimeMillis() / 1000
        fun say(s: String, done: Int = 0, total: Int = 0) = runOnUiThread {
            status = s
            notify(s, done, total)
            if (current != null) render()
        }
        thread {
            try {
                val clean = project.nameWithoutExtension.replace(Regex("[^A-Za-z0-9-]"), "-").trim('-')
                val short = "banna-" + clean.ifEmpty { "app" + Math.abs(project.name.hashCode()) }
                say("تجهيز المستودع…", 0, 100)
                val made = account.request("https://api.github.com/user/repos", org.json.JSONObject()
                    .put("name", short).put("private", true).put("auto_init", true))
                if (made.has("id")) Thread.sleep(3000)
                val git = GitHub("${account.user}/$short", account.token)
                val tasks = listOf("bundleRelease", "assembleDebug", "bundleRelease assembleDebug")[type]
                val wf = assets.open("build-aab.yml").bufferedReader().use { it.readText() }
                    .replace("bundleRelease assembleDebug", tasks)
                val sha = project.inputStream().use { git.upload(it, wf, ::confirmReplace) { m -> say("جارٍ الرفع: $m", 0, 100) } }
                say("جارٍ البناء…", 0, 100)
                for (i in 1..360) {
                    Thread.sleep(5000)
                    val run = git.call("/actions/runs?head_sha=$sha").getJSONArray("workflow_runs").optJSONObject(0) ?: continue
                    val id = run.getLong("id")
                    link = run.getString("html_url")
                    val job = git.call("/actions/runs/$id/jobs").getJSONArray("jobs").optJSONObject(0)
                    val list0 = job?.optJSONArray("steps")
                    if (list0 != null) {
                        val now = (0 until list0.length()).map { list0.getJSONObject(it) }.map {
                            it.getString("name") to if (it.getString("status") == "completed") it.optString("conclusion") else it.getString("status")
                        }
                        val done = now.count { it.second == "success" || it.second == "skipped" }
                        runOnUiThread { steps = now }
                        say("جارٍ البناء: $done من ${now.size}", done, now.size)
                    }
                    if (run.getString("status") != "completed") continue
                    if (run.getString("conclusion") == "success") {
                        val list = git.call("/actions/runs/$id/artifacts").getJSONArray("artifacts")
                        say("جارٍ تنزيل التطبيق…", 0, 100)
                        for (n in 0 until list.length()) unpack(git, list.getJSONObject(n).getLong("id"), name)
                        say("نجح البناء. تجد الملفات في المكتبة.")
                    } else {
                        val jobs = git.call("/actions/runs/$id/jobs").getJSONArray("jobs")
                        git.download("/actions/jobs/${jobs.getJSONObject(0).getLong("id")}/logs", File(library, "${name}_error.txt"))
                        say("فشل البناء. سجل الأخطاء في المكتبة، احفظه وأرسله للمساعدة.")
                    }
                    return@thread
                }
                say("انتهت مهلة الانتظار. راجع تبويب Actions.")
            } catch (e: Exception) {
                File(library, "${name}_error.txt").writeText(e.stackTraceToString())
                say("حدث خطأ: ${e.message}\nحُفظ السجل في المكتبة.")
            } finally {
                busy = false
                runOnUiThread { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
            }
        }
    }

    private fun unpack(git: GitHub, id: Long, name: String) {
        val zip = File(cacheDir, "artifact.zip")
        git.download("/actions/artifacts/$id/zip", zip)
        ZipInputStream(zip.inputStream()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val ext = e.name.substringAfterLast('.')
                if (ext == "aab" || ext == "apk") File(library, "$name.$ext").outputStream().use { z.copyTo(it) }
            }
        }
        zip.delete()
    }

    private fun confirmReplace(): Boolean {
        val latch = CountDownLatch(1)
        var yes = false
        runOnUiThread {
            AlertDialog.Builder(this).setMessage("سيُستبدل محتوى المستودع بهذا المشروع. هل تتابع؟")
                .setPositiveButton("تابع") { _, _ -> yes = true }.setNegativeButton("إلغاء", null)
                .setOnDismissListener { latch.countDown() }.show()
        }
        latch.await()
        return yes
    }

    private fun confirmDelete(f: File) {
        AlertDialog.Builder(this).setMessage("حذف ${f.name}؟")
            .setPositiveButton("حذف") { _, _ -> f.delete(); render() }.setNegativeButton("إلغاء", null).show()
    }

    private fun export(f: File) {
        saving = f
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/octet-stream")
            .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, f.name), 2)
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        val uri: Uri = data?.data ?: return
        if (result != RESULT_OK) return
        try {
            if (request == 1) {
                var name = "project_${System.currentTimeMillis() / 1000}"
                contentResolver.query(uri, null, null, null, null)?.use {
                    if (it.moveToFirst()) name = it.getString(it.getColumnIndexOrThrow("_display_name")).removeSuffix(".zip")
                }
                contentResolver.openInputStream(uri)!!.use { input -> File(projects, "$name.zip").outputStream().use { input.copyTo(it) } }
                render()
            } else {
                contentResolver.openOutputStream(uri)!!.use { out -> saving!!.inputStream().use { it.copyTo(out) } }
                toast("تم الحفظ")
            }
        } catch (e: Exception) { toast("تعذرت العملية: ${e.message}") }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            menu -> { menu = false; render() }
            current != null -> { current = null; render() }
            else -> super.onBackPressed()
        }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putInt("tab", tab)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun add(v: View) = page.addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun text(s: String) = TextView(this).apply { text = s; textSize = 15f }
    private fun title(s: String) = add(text(s).apply { textSize = 30f })
    private fun button(s: String, main: Boolean, click: () -> Unit) = Button(this).apply {
        text = s
        isAllCaps = false
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(Color.parseColor(if (main) "#1F66D6" else if (dark) "#1B212C" else "#FFFFFF"))
        }
        setTextColor(Color.parseColor(if (main || dark) "#FFFFFF" else "#10141C"))
        setPadding(dp(12), dp(14), dp(12), dp(14))
        setOnClickListener { click() }
    }
}