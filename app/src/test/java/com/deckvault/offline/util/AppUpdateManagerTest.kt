package com.deckvault.offline.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateManagerTest {

    @Test
    fun `compareVersions orders stable and prerelease semver correctly`() {
        assertTrue(AppUpdateManager.compareVersions("1.2.0", "1.2.0-beta.10") > 0)
        assertTrue(AppUpdateManager.compareVersions("1.2.0-beta.10", "1.2.0-beta.2") > 0)
        assertTrue(AppUpdateManager.compareVersions("1.2.0-beta.2", "1.2.0-beta.1") > 0)
        assertTrue(AppUpdateManager.compareVersions("1.2.0-beta.1", "1.1.1") > 0)
        assertTrue(AppUpdateManager.compareVersions("v1.1.1", "1.1.1") == 0)
        assertEquals(-1, AppUpdateManager.compareVersions("1.1.0", "1.2.0-beta.1").compareTo(0))
    }
}
