package usb.multitool

import android.Manifest
import android.os.Bundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowEnvironment
import usb.ui.OperationState

/**
 * Notification permission contract of the real launcher Activity: plain startup must not
 * ask for POST_NOTIFICATIONS; the first Running/Queued operation on Android 13+ asks once
 * while the permission is missing. A granted permission or an older platform never asks.
 * Nothing here mocks the app: the Activity, launcher, merged manifest and platform check
 * are production code.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MainActivityPermissionsTest {
    @Before
    fun seedExternalDir() {
        // API 30+ Environment.isExternalStorageManager() indexes getExternalDirs()[0];
        // Robolectric 4.17 ships that list empty. Harmless once the probe is gone.
        ShadowEnvironment.addExternalDir("usb-multitool-test")
    }

    @Test
    fun android13LaunchDoesNotRequestPostNotifications() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()

        assertNull(shadowOf(activity).lastRequestedPermission)
    }

    @Test
    fun android13OperationStartRequestsPostNotifications() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()

        activity.onOperationStateChanged(OperationState.Running)

        assertEquals(
            listOf(Manifest.permission.POST_NOTIFICATIONS),
            shadowOf(activity).lastRequestedPermission?.requestedPermissions?.toList(),
        )
    }

    @Test
    fun finishedOperationWithoutStartDoesNotRequestPostNotifications() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()

        activity.onOperationStateChanged(null)
        activity.onOperationStateChanged(OperationState.Completed)

        assertNull(shadowOf(activity).lastRequestedPermission)
    }

    @Test
    fun grantedPostNotificationsAreNotRequestedOnOperationStart() {
        shadowOf(RuntimeEnvironment.getApplication())
            .grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()

        activity.onOperationStateChanged(OperationState.Queued)

        assertNull(shadowOf(activity).lastRequestedPermission)
    }

    @Test
    fun notificationRequestLatchSurvivesRecreation() {
        val firstController = Robolectric.buildActivity(MainActivity::class.java).setup()
        val first = firstController.get()
        first.onOperationStateChanged(OperationState.Running)
        assertNotNull(shadowOf(first).lastRequestedPermission)
        val saved = Bundle()
        firstController.saveInstanceState(saved).pause().stop().destroy()

        val second = Robolectric.buildActivity(MainActivity::class.java)
            .create(saved).start().resume().get()
        second.onOperationStateChanged(OperationState.Running)

        assertNull(shadowOf(second).lastRequestedPermission)
    }

    @Test
    @Config(sdk = [31])
    fun android12DoesNotAskForPostNotificationsOnOperationStart() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).create().get()

        activity.onOperationStateChanged(OperationState.Running)

        assertNull(shadowOf(activity).lastRequestedPermission)
    }
}
