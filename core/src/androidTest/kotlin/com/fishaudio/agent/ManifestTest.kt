package com.fishaudio.agent

import android.Manifest
import android.content.ComponentName
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What the SDK's manifest adds to an app, read from an installed package. */
@RunWith(AndroidJUnit4::class)
class ManifestTest {
    private val context = targetContext

    private val service: ServiceInfo
        get() = context.packageManager.getServiceInfo(ComponentName(context.packageName, CALL_SERVICE_CLASS), 0)

    @Test
    fun theCallServiceIsDeclaredUnderItsNameAndNotExported() {
        assertEquals(CALL_SERVICE_CLASS, service.name)
        assertFalse(service.exported)
    }

    @Test
    fun theCallServiceIsAMicrophoneService() {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, service.foregroundServiceType)
    }

    @Test
    fun theAppRequestsWhatACallNeeds() {
        val requested = context.packageManager
            .getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions.orEmpty().toSet()
        val needed = listOf(
            Manifest.permission.INTERNET,
            Manifest.permission.ACCESS_NETWORK_STATE,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.MODIFY_AUDIO_SETTINGS,
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_MICROPHONE",
            "android.permission.POST_NOTIFICATIONS",
        )
        val missing = needed - requested
        assertTrue("Missing from the merged manifest, $missing", missing.isEmpty())
    }

    /** LiveKit declares them for video and screen sharing. The SDK's manifest takes them out again. */
    @Test
    fun liveKitsCameraAndScreenCaptureAreLeftOut() {
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES,
        )
        val requested = info.requestedPermissions.orEmpty().toSet()
        assertFalse(Manifest.permission.CAMERA in requested)
        assertFalse("android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" in requested)
        assertTrue(info.services.orEmpty().none { it.name.endsWith("ScreenCaptureService") })
    }
}
