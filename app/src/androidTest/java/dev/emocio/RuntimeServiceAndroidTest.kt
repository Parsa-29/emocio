package dev.emocio

import android.Manifest
import android.content.ComponentName
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class RuntimeServiceAndroidTest {
    @Test fun privateForegroundServiceAndWakePermissionArePackaged() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val info = ctx.packageManager.getServiceInfo(ComponentName(ctx, RuntimeService::class.java), 0)
        assertFalse(info.exported)
        assertEquals(0, info.flags and ServiceInfo.FLAG_STOP_WITH_TASK)
        if (Build.VERSION.SDK_INT >= 34) {
            assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE, info.foregroundServiceType)
            assertEquals(PackageManager.PERMISSION_GRANTED,
                ctx.checkSelfPermission(Manifest.permission.FOREGROUND_SERVICE_SPECIAL_USE))
        }
        assertEquals(PackageManager.PERMISSION_GRANTED, ctx.checkSelfPermission(Manifest.permission.WAKE_LOCK))
    }
}
