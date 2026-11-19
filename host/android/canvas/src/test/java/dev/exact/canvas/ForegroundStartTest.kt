package dev.exact.canvas

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ServiceInfo
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A foreground service's start follows Android's rule for a start from the foreground: the app has a visible
 * activity. Paused under a dialog it does, as when a permission's answer arrives before the resume; stopped it does
 * not (expo/exact#382). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE, shadows = [ExtensionInvokeTest.Host::class])
class ForegroundStartTest {
    private val application = RuntimeEnvironment.getApplication()
    private val services = ForegroundServices(application, "calls") { false }

    @Before fun declare() {
        declare(ForegroundService.Call::class.java, ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL)
        declare(ForegroundService.Playback::class.java, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        Extensions.front = { activity }
        Extensions.started()
        Extensions.resumed()
    }

    private fun declare(service: Class<out ForegroundService>, type: Int) {
        val info = ServiceInfo().apply {
            packageName = application.packageName
            name = service.name
        }
        // `foregroundServiceType` has a getter alone; the manifest's attribute sets the field.
        ServiceInfo::class.java.getDeclaredField("mForegroundServiceType").apply { isAccessible = true }
            .setInt(info, type)
        shadowOf(application.packageManager).addOrUpdateService(info)
    }

    @After fun leave() {
        Exact.hidden(false)
        Claims.held.toList().forEach { it.release() }
        Extensions.paused()
        Extensions.stopped(false)
        Extensions.front = { Exact.reader?.get() }
    }

    private fun started() = shadowOf(application).nextStartedService?.component

    @Test fun promotedClaimsKeepExecutionUntilTheLastOneEndsWhileHidden() {
        val first = services.claim("call", setOf("phoneCall"), "app")!!
        val second = services.claim("call", setOf("phoneCall"), "app")!!
        Exact.hidden(true)
        assertFalse("a requested service is not yet promoted", Exact.executionEligible())
        val service = Robolectric.buildService(ForegroundService.Call::class.java).create().get()
        try {
            ExtensionInvokeTest.Host.eligibility.clear()
            Claims.started(service)
            assertTrue(Exact.executionEligible())
            assertEquals(listOf(true), ExtensionInvokeTest.Host.eligibility)
            Exact.hidden(false)
            Exact.hidden(true)
            assertTrue("a promoted service keeps execution when the Activity stops", Exact.executionEligible())
            first.release()
            assertTrue(Exact.executionEligible())
            second.release()
            assertFalse(Exact.executionEligible())
            assertEquals(false, ExtensionInvokeTest.Host.eligibility.last())
            assertEquals(true, ExtensionInvokeTest.Host.visibility.last())
        } finally { service.onDestroy() }
    }

    @Test fun playbackPauseAndServiceLossEndBackgroundExecution() {
        lateinit var claim: ForegroundClaim
        val pauseAction = "app.pause"
        claim = ForegroundServices.playback(application, {}, pauseAction, { claim.release() }, {})!!
        assertEquals(ComponentName(application, ForegroundService.Playback::class.java), started())
        val service = Robolectric.buildService(ForegroundService.Playback::class.java).create().get()
        try {
            service.onStartCommand(null, 0, 1)
            Exact.hidden(true)
            assertTrue(Exact.executionEligible())
            service.onStartCommand(Intent(pauseAction), 0, 2)
            assertTrue(claim.released)
            assertFalse(Exact.executionEligible())
        } finally { service.onDestroy() }

        var lost = false
        val next = ForegroundServices.playback(application, {}, pauseAction, {}, { lost = true })!!
        val replacement = Robolectric.buildService(ForegroundService.Playback::class.java).create().get()
        replacement.onStartCommand(null, 0, 1)
        assertTrue(Exact.executionEligible())
        replacement.onDestroy()
        assertTrue(lost)
        assertTrue(next.released)
        assertFalse(Exact.executionEligible())
    }

    @Test fun extensionClaimsCannotUseTheHostsPlaybackService() {
        assertFalse(services.declared("playback"))
        assertFalse(services.declared("playback", "mediaPlayback"))
        assertNull(services.claim("playback", setOf("mediaPlayback"), "app"))
        assertNull(started())
    }

    @Test fun aFailedPromotionCannotKeepExecutionAfterTheActivityStops() {
        var lost = false
        val claim = services.claim("call", setOf("phoneCall"), "app",
            notification = { throw SecurityException("promotion refused") }, lost = { lost = true })!!
        val service = Robolectric.buildService(ForegroundService.Call::class.java).create().get()
        try {
            Claims.started(service)
            assertTrue(lost)
            assertTrue(claim.released)
            Exact.hidden(true)
            assertFalse(Exact.executionEligible())
            assertEquals(false, ExtensionInvokeTest.Host.eligibility.last())
        } finally { service.onDestroy() }
    }

    @Test fun aStartWhileTheActivityShowsPausedUnderADialogIsMade() {
        Extensions.paused()
        val claim = services.claim("call", setOf("phoneCall"), "app")
        assertNotNull(claim)
        assertEquals(ComponentName(application, ForegroundService.Call::class.java), started())
    }

    @Test fun aStartOnceTheAppStoppedIsRefused() {
        Extensions.paused()
        Extensions.stopped(false)
        assertNull(services.claim("call", setOf("phoneCall"), "app"))
        assertNull(started())
    }
}
