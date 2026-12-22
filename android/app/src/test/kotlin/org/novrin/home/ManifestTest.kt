package org.novrin.home

import android.content.pm.ApplicationInfo
import android.content.pm.FeatureInfo
import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The merged manifest, as Android reads it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ManifestTest {
    private val flags = RuntimeEnvironment.getApplication().applicationInfo.flags

    @Test fun `nothing is backed up`() = assertEquals(0, flags and ApplicationInfo.FLAG_ALLOW_BACKUP)

    @Test fun `no plain HTTP`() = assertEquals(0, flags and ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC)

    @Test fun `a phone without a camera can have the app`() {
        val app = RuntimeEnvironment.getApplication()
        val all = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_CONFIGURATIONS).reqFeatures.orEmpty()
        assertEquals(emptyList<String>(), all.filter { it.name?.contains("camera") == true && it.flags and FeatureInfo.FLAG_REQUIRED != 0 }.map { it.name })
    }
}
