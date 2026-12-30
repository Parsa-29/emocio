package dev.emocio

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.View
import android.widget.CheckBox
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.thread

/** Opt-in public release checks. Downloads always require a separate confirmation. Never reuse installer or relay credentials for public releases. */
internal object AppUpdates {
    const val APK_TYPE = "application/vnd.android.package-archive"

    private const val DAILY = "daily"
    private const val ATTEMPT = "last_attempt"
    private const val OFFERED = "last_offered"

    private fun preferences(context: Context) =
        context.getSharedPreferences("app_update_checks", Context.MODE_PRIVATE)

    private fun eligible() = AppUpdatePolicy.eligible(BuildConfig.DEBUG, BuildConfig.SELF_SERVICE,
        BuildConfig.INSTALLER_LAB, Build.VERSION.SDK_INT, Build.SUPPORTED_ABIS.firstOrNull())

    fun show(activity: Activity) = Prompt(activity).dialog

    // Only called on foreground entry. Never start Linux, a service or a download from here.
    fun offerIfDue(host: Activity, track: (AlertDialog) -> Unit) {
        if (!eligible() || LocalRuntime.state.serviceActive) return
        val prefs = preferences(host)
        val now = System.currentTimeMillis()
        if (!AppUpdatePolicy.due(prefs.getBoolean(DAILY, false), prefs.getLong(ATTEMPT, 0), now)) return
        prefs.edit().putLong(ATTEMPT, now).apply()
        thread(name = "Emocio-release-check") {
            val asset = runCatching { latest() }.getOrNull() ?: return@thread
            host.runOnUiThread {
                if (host.isFinishing || host.isDestroyed || !host.hasWindowFocus() ||
                    LocalRuntime.state.serviceActive || !prefs.getBoolean(DAILY, false) ||
                    prefs.getString(OFFERED, null) == asset.version) return@runOnUiThread
                track(Prompt(host, asset).dialog)
            }
        }
    }

    internal fun parse(body: String): List<UpdateRelease> {
        val releases = JSONArray(body)
        return List(releases.length()) { index ->
            val release = releases.getJSONObject(index)
            val assets = release.getJSONArray("assets")
            UpdateRelease(release.getString("tag_name"), release.getBoolean("draft"),
                (0 until assets.length()).mapNotNull { i ->
                    val asset = assets.getJSONObject(i)
                    if (asset.getString("state") != "uploaded") null
                    else UpdateAsset(asset.getString("name"), asset.getString("browser_download_url"),
                        asset.optString("digest"), asset.getLong("size"))
                })
        }
    }

    private fun <T> fetch(url: String, asset: Boolean, read: (InputStream) -> T): T {
        var target = url
        repeat(2) { attempt ->
            val request = URL(target).openConnection() as HttpsURLConnection
            try {
                request.instanceFollowRedirects = false
                request.useCaches = false
                request.connectTimeout = 15_000
                request.readTimeout = 30_000
                request.setRequestProperty("User-Agent", "Emocio-Android")
                request.setRequestProperty("Accept", if (asset) "application/octet-stream" else "application/vnd.github+json")
                request.setRequestProperty("Accept-Encoding", "identity")
                val status = request.responseCode
                if (status == 200) return request.inputStream.use(read)
                require(asset && attempt == 0 && status in setOf(301, 302, 303, 307, 308))
                target = requireNotNull(request.getHeaderField("Location"))
                require(AppUpdatePolicy.cdn(target))
            } finally {
                request.disconnect()
            }
        }
        error("Unexpected GitHub redirect")
    }

    private fun latest() = fetch(AppUpdatePolicy.RELEASES, false) { input ->
        val result = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            require(result.size() + n <= 2 * 1024 * 1024)
            result.write(buffer, 0, n)
        }
        AppUpdatePolicy.latest(BuildConfig.VERSION_NAME, parse(result.toString("UTF-8")))
    }

    private fun PackageInfo.identity(): UpdateIdentity {
        if (Build.VERSION.SDK_INT < 28) throw UnsupportedOperationException()
        val app = requireNotNull(applicationInfo)
        // Match the sole current signer, never a historical certificate or package name alone.
        val certificate = requireNotNull(signingInfo).apkContentsSigners.single()
        return UpdateIdentity(packageName, requireNotNull(versionName), longVersionCode,
            certificate.toCharsString(), app.minSdkVersion, app.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
    }

    @Suppress("DEPRECATION")
    private fun download(ctx: Context, asset: UpdateAsset): Uri {
        if (Build.VERSION.SDK_INT < 28) throw UnsupportedOperationException()
        val dir = File(ctx.cacheDir, "app-updates")
        check(dir.isDirectory || dir.mkdirs())
        val temp = File.createTempFile("pending-", ".apk", dir)
        try {
            fetch(asset.url, true) { input ->
                temp.outputStream().use { AppUpdatePolicy.copyVerified(asset, input, it) }
            }
            val pm = ctx.packageManager
            val flags = PackageManager.GET_SIGNING_CERTIFICATES
            val installed = pm.getPackageInfo(ctx.packageName, flags).identity()
            val candidate = requireNotNull(pm.getPackageArchiveInfo(temp.path, flags)).identity()
            require(AppUpdatePolicy.accept(installed, candidate, asset, Build.VERSION.SDK_INT))
            val apk = File(dir, asset.digest.removePrefix("sha256:") + ".apk")
            check(temp.renameTo(apk))
            dir.listFiles()?.filter { it != apk && it.lastModified() < System.currentTimeMillis() - 86_400_000L }
                ?.forEach { it.delete() }
            return Uri.parse("content://${ctx.packageName}.updates/${apk.name}")
        } finally {
            temp.delete()
        }
    }

    private class Prompt(private val host: Activity, offer: UpdateAsset? = null) {
        private val prefs = preferences(host)
        private val daily = CheckBox(host).apply {
            setText(R.string.app_update_daily)
            filterTouchesWhenObscured = true
            isChecked = prefs.getBoolean(DAILY, false)
            setOnCheckedChangeListener { _, enabled ->
                prefs.edit().putBoolean(DAILY, enabled).apply()
            }
        }
        val dialog: AlertDialog = AlertDialog.Builder(host).setTitle(R.string.app_update_title)
            .setMessage(host.getString(R.string.app_update_prompt, BuildConfig.VERSION_NAME))
            .apply { if (eligible()) setView(daily) }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.app_update_check, null).show()
        private val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        private var worker: Thread? = null

        init {
            button.filterTouchesWhenObscured = true
            button.setOnClickListener { checkUpdates() }
            if (offer != null) available(offer)
            dialog.window?.decorView?.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {}
                override fun onViewDetachedFromWindow(view: View) { worker?.interrupt() }
            })
        }

        private fun display(message: String, action: Int = android.R.string.ok, onTap: () -> Unit = { dialog.dismiss() }) {
            dialog.setMessage(message)
            button.setText(action)
            button.isEnabled = true
            button.setOnClickListener { onTap() }
        }

        private fun failed() = display(host.getString(R.string.app_update_failed), R.string.app_update_retry, ::checkUpdates)

        private fun <T> run(message: String, task: () -> T, success: (T) -> Unit) {
            dialog.setMessage(message)
            button.isEnabled = false
            worker = thread(name = "Emocio-update") {
                val result = runCatching(task)
                host.runOnUiThread {
                    if (dialog.isShowing && !host.isDestroyed && !host.isFinishing) {
                        result.fold(success) { failed() }
                    }
                }
            }
        }

        private fun checkUpdates() = run(host.getString(R.string.app_update_searching), ::latest) { asset ->
            when {
                asset == null -> display(host.getString(R.string.app_update_current, BuildConfig.VERSION_NAME))
                !eligible() -> display(host.getString(R.string.app_update_unavailable))
                else -> available(asset)
            }
            prefs.edit().putLong(ATTEMPT, System.currentTimeMillis()).apply()
        }

        private fun available(asset: UpdateAsset) {
            prefs.edit().putString(OFFERED, asset.version).apply()
            val size = DeviceCheck.displayBytes(asset.size, host.resources.configuration.locales[0])
            display(host.getString(R.string.app_update_available, asset.version, size),
                R.string.app_update_download) { prepare(asset) }
        }

        private fun prepare(asset: UpdateAsset) {
            if (LocalRuntime.state.serviceActive) return display(host.getString(R.string.app_update_stop))
            if (!host.packageManager.canRequestPackageInstalls()) {
                return display(host.getString(R.string.app_update_allow), R.string.app_update_settings) {
                    open(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${host.packageName}")))
                }
            }
            val context = host.applicationContext
            run(host.getString(R.string.app_update_downloading, asset.version), { download(context, asset) }) { uri ->
                display(host.getString(R.string.app_update_ready, asset.version), R.string.app_update_install) {
                    if (LocalRuntime.state.serviceActive) display(host.getString(R.string.app_update_stop))
                    else open(Intent(Intent.ACTION_VIEW).setDataAndType(uri, APK_TYPE)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }
            }
        }

        private fun open(intent: Intent) {
            try {
                host.startActivity(intent)
                dialog.dismiss()
            } catch (_: RuntimeException) {
                failed()
            }
        }
    }
}
