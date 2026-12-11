package `in`.bipul.passman

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class PermissionsTest {

    @Test
    fun `the app has no network permission and asks only for camera and biometrics`() {
        val context = RuntimeEnvironment.getApplication()
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        // androidx.core adds a signature permission of the app's own for its non-exported receivers.
        val requested = info.requestedPermissions.orEmpty().filterNot { it.startsWith(context.packageName) }.toSet()
        assertFalse("Must never request INTERNET", Manifest.permission.INTERNET in requested)
        assertFalse("Must never request ACCESS_NETWORK_STATE", Manifest.permission.ACCESS_NETWORK_STATE in requested)
        assertEquals(
            setOf(
                Manifest.permission.CAMERA,
                Manifest.permission.USE_BIOMETRIC,
                Manifest.permission.USE_FINGERPRINT,
            ),
            requested,
        )
    }

    @Test
    fun `credential transfer's Google Play services implementation is in the app`() {
        // The transfer library finds its implementation through this service's meta-data; without the
        // providerevents-play-services dependency it isn't there, and every transfer fails.
        val context = RuntimeEnvironment.getApplication()
        val holder = ComponentName(context, "androidx.credentials.providerevents.playservices.ProviderEventsMetadataHolder")
        val info = context.packageManager.getServiceInfo(holder, PackageManager.GET_META_DATA)
        val implementation = info.metaData?.getString("androidx.credentials.providerevents.PROVIDER_EVENTS_API_PROVIDER_KEY")
        assertNotNull(implementation)
        Class.forName(implementation!!).getConstructor(Context::class.java)
    }
}
