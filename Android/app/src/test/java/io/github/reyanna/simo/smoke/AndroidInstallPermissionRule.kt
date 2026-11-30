package io.github.reyanna.simo.smoke

import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.rules.ExternalResource
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Robolectric API 29 does not apply install-time signature grants for the host app. */
internal class AndroidInstallPermissionRule : ExternalResource() {
    override fun before() {
        val app = RuntimeEnvironment.getApplication()
        val permission = "${app.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        @Suppress("DEPRECATION")
        val packageInfo = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        assertTrue("The real merged manifest must request its receiver permission", permission in packageInfo.requestedPermissions.orEmpty())
        val declared = app.packageManager.getPermissionInfo(permission, 0)
        assertEquals(PermissionInfo.PROTECTION_SIGNATURE, declared.protectionLevel and PermissionInfo.PROTECTION_MASK_BASE)
        shadowOf(app).grantPermissions(permission)
    }
}
