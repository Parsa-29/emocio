package dev.emocio

import android.app.AlertDialog
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class AppUpdatesAndroidTest {
    @Test fun checksAreOptInAndShowTheInstalledVersion() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val activity = inst.startActivitySync(Intent(inst.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        inst.runOnMainSync {
            try {
                val dialog = AppUpdates.show(activity)
                assertTrue(dialog.findViewById<android.widget.TextView>(android.R.id.message)!!
                    .text.contains(BuildConfig.VERSION_NAME))
                assertEquals(activity.getString(R.string.app_update_check),
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
                dialog.cancel()
            } finally {
                activity.finish()
            }
        }
    }

    @Test fun readsPublishedPrereleaseAssetFromLocalGithubFixture() {
        val url = "https://github.com/Parsa-29/emocio/releases/download/v0.2.0-beta.1/Emocio-0.2.0-beta.1.apk"
        val fixture = """[{"draft":false,"prerelease":true,"tag_name":"v0.2.0-beta.1","assets":[
            {"name":"Emocio-0.2.0-beta.1.apk","browser_download_url":"$url","state":"uploaded",
             "digest":"sha256:${"a".repeat(64)}","size":1234}]}]"""
        fun select(json: String) = AppUpdatePolicy.latest("0.1.0", AppUpdates.parse(json))
        assertEquals(url, select(fixture)?.url)
        assertNull(select(fixture.replace("uploaded", "starter")))
        assertThrows(IllegalArgumentException::class.java) { select(fixture.replace("digest", "missing")) }
    }
}
