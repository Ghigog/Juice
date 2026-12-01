package com.juice.overlay

import kotlinx.coroutines.flow.first
import com.juice.RegisterComposeActivity
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.juice.ui.liquid.JuiceLiquidView
import com.juice.ui.liquid.LiquidRunner
import org.junit.Rule
import kotlin.random.Random
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class OverlayServiceTest {
    val compose = createComposeRule()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(RegisterComposeActivity()).around(compose)

    @Test
    fun reservoirShowsTheMeterAndFollowsIt() {
        val reservoir = JuiceLiquidView(ApplicationProvider.getApplicationContext(), Random(1), LiquidRunner.immediate)
        val fill = mutableFloatStateOf(0.39f)
        compose.setContent { ReservoirHost(reservoir, fill.floatValue, Modifier) }
        compose.runOnIdle { assertEquals(0.39f, reservoir.fill) }
        fill.floatValue = 0.6f
        compose.runOnIdle { assertEquals(0.6f, reservoir.fill) }
    }

    @Test
    fun overlayWindowIsHardwareAccelerated() {
        val flags = overlayLayoutParams().flags
        assertTrue(flags and WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED != 0)
    }

    @Test
    fun keyboardDoesNotResizeTheOverlayWindow() {
        val mode = overlayLayoutParams().softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
        assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING, mode)
    }

    @Test
    fun overlayIsAnOverlayDialogWithTheOverlayParams() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val attrs = overlayDialog(context, View(context)) {}.window!!.attributes
        assertEquals(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, attrs.type)
        assertEquals(WindowManager.LayoutParams.MATCH_PARENT, attrs.width)
        assertEquals(WindowManager.LayoutParams.MATCH_PARENT, attrs.height)
        assertTrue(attrs.flags and WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED != 0)
        assertEquals(0, attrs.fitInsetsTypes)
    }

    // The blur is the window's own background blur. FLAG_BLUR_BEHIND hands it to a system dim
    // layer that the window manager drops and re-adds on its own (docs/overlay-blur-flicker.md).
    @Test
    fun overlayWindowDoesNotUseBlurBehindOrDim() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val flags = overlayDialog(context, View(context)) {}.window!!.attributes.flags
        assertEquals(0, flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
        assertEquals(0, flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    }

    // Without FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS the window paints black bars behind the status
    // and navigation bars, so the overlay looked like it was not full screen.
    @Test
    @Suppress("DEPRECATION")
    fun overlayDrawsTransparentSystemBarBackgrounds() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val window = overlayDialog(context, View(context)) {}.window!!
        assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS != 0)
        assertEquals(android.graphics.Color.TRANSPARENT, window.statusBarColor)
        assertEquals(android.graphics.Color.TRANSPARENT, window.navigationBarColor)
    }

    @Test
    fun backGoesToTheOverlayInsteadOfClosingTheDialog() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        // Robolectric does not read android:enableOnBackInvokedCallback from the manifest.
        context.applicationInfo.javaClass.getMethod("setEnableOnBackInvokedCallback", Boolean::class.java)
            .invoke(context.applicationInfo, true)
        var backs = 0
        val dialog = overlayDialog(context, View(context)) { backs++ }
        var cancelled = false
        dialog.setOnCancelListener { cancelled = true }
        dialog.show()
        shadowOf(android.os.Looper.getMainLooper()).idle() // delivers the show listener
        val dispatcher = dialog.onBackInvokedDispatcher
        // Robolectric has no window manager to deliver Back, so invoke what the proxy dispatcher
        // holds, as (callback, priority) pairs, until a window is attached.
        val pending = dispatcher.javaClass.getDeclaredField("mCallbacks")
            .apply { isAccessible = true }.get(dispatcher) as List<*>
        val callbacks = pending.map { it as android.util.Pair<*, *> }.map { it.first }
        (callbacks.last() as android.window.OnBackInvokedCallback).onBackInvoked()
        assertEquals(1, backs)
        assertEquals(false, cancelled)
        assertTrue(dialog.isShowing)
    }

    @Test
    fun blurNeverDropsToZeroWhileBlurred() {
        assertEquals(1, windowBlurRadius(Backdrop.BLUR, 0))
        assertEquals(BLUR_RADIUS_PX, windowBlurRadius(Backdrop.BLUR, BLUR_RADIUS_PX))
    }

    @Test
    fun scrimHasNoBlur() {
        assertEquals(0, windowBlurRadius(Backdrop.SCRIM, BLUR_RADIUS_PX))
    }

    @Test
    fun overlayWindowRunsUnderTheSystemBars() {
        assertEquals(0, overlayLayoutParams().fitInsetsTypes)
    }

    @Test
    fun failureBuildingOverlayCleansUpAndRestoresStrip() {
        val calls = mutableListOf<String>()
        guardedShowOverlay(
            show = { error("boom") },
            cleanup = { calls += "cleanup" },
            restoreStrip = { calls += "strip" },
            onFailure = { calls += "report: ${it.message}" },
        )
        assertEquals(listOf("cleanup", "strip", "report: boom"), calls)
    }

    @Test
    fun overlayFailureShowsAToastAndLeavesTheClipboardAlone() {
        val service = Robolectric.buildService(OverlayService::class.java).create().get()
        val clipboard = service.getSystemService(android.content.ClipboardManager::class.java)
        service.reportOverlayFailure(IllegalStateException("boom"))
        assertEquals(null, clipboard.primaryClip)
        assertTrue(org.robolectric.shadows.ShadowToast.getTextOfLatestToast().contains("IllegalStateException: boom"))
    }

    @Test
    fun successLeavesStripHidden() {
        val calls = mutableListOf<String>()
        guardedShowOverlay({ calls += "show" }, { calls += "cleanup" }, { calls += "strip" })
        assertEquals(listOf("show"), calls)
    }

    @Test
    fun openIntentTargetsTheServiceWithActionOpen() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = OverlayService.openIntent(context)
        assertEquals(OverlayService.ACTION_OPEN, intent.action)
        assertEquals(OverlayService::class.java.name, intent.component?.className)
    }

    @Test
    fun openActionWithoutOverlayPermissionStopsTheServiceAndShowsNothing() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        shadowOf(context as android.app.Application).denyPermissions()
        android.provider.Settings.canDrawOverlays(context).let { assertEquals(false, it) }
        val controller = Robolectric.buildService(OverlayService::class.java, OverlayService.openIntent(context)).create()
        controller.startCommand(0, 1)
        assertTrue(shadowOf(controller.get()).isStoppedBySelf)
    }

    @Test
    fun handleSlicesPickUpARoutineThatFallsDueAfterMidnight() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true)
        val clock = MutableClock(java.time.Instant.parse("2026-01-01T23:59:00Z"))
        // The database is one shared instance, so other tests' rows may still be in it.
        val database = com.juice.data.JuiceDatabase.open(context)
        val repository = com.juice.data.ItemRepository(database.itemDao())
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            database.clearAllTables()
            repository.save(
                com.juice.core.model.Item(
                    "r", com.juice.core.intake.ItemType.Routine, "Water plants",
                    cadence = com.juice.core.routine.Cadence(setOf(java.time.DayOfWeek.FRIDAY)),
                    nextDueOn = java.time.LocalDate.parse("2026-01-02"),
                ),
            )
        }
        val controller = Robolectric.buildService(OverlayService::class.java).create()
        controller.get().clock = clock
        controller.startCommand(0, 1)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        awaitOpenItems(controller.get(), 0)

        clock.now = java.time.Instant.parse("2026-01-02T00:01:00Z")
        context.sendBroadcast(android.content.Intent(android.content.Intent.ACTION_DATE_CHANGED))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        awaitOpenItems(controller.get(), 1)
        assertEquals(1, controller.get().handleSlices)
    }

    private val base = java.time.Instant.parse("2026-01-01T08:00:00Z")

    /** A clock that reads the test scheduler's virtual time. */
    private fun kotlinx.coroutines.test.TestScope.virtualClock() = object : java.time.Clock() {
        override fun getZone() = java.time.ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId) = this
        override fun instant(): java.time.Instant = base.plusMillis(testScheduler.currentTime)
    }

    private fun incoming(id: String, reminderInMin: Long, deadlineInMin: Long) = com.juice.core.model.Item(
        id, com.juice.core.intake.ItemType.Task, id,
        notifyAt = base.plusSeconds(reminderInMin * 60), deadline = base.plusSeconds(deadlineInMin * 60),
    )

    @Test
    fun nudgeStartsAtTheReminderSpeedsUpAndKeepsSpinningPastTheDeadline() = kotlinx.coroutines.test.runTest {
        val seen = mutableListOf<Pair<Long, com.juice.core.notify.DeadlineNudge>>()
        val job = launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            nudgeTicker(listOf(incoming("a", 10, 130)), virtualClock()).collect { seen += testScheduler.currentTime to it }
        }
        testScheduler.advanceTimeBy(3 * 60 * 60_000L)
        job.cancel()
        val (firstAt, first) = seen.first { it.second.incomingCount == 1 }
        assertEquals(10 * 60_000L, firstAt)
        assertEquals(com.juice.core.notify.MIN_NUDGE_SPIN_DEG_PER_SEC, first.spinDegPerSec, 0.01f)
        val speeds = seen.filter { it.second.incomingCount == 1 }.map { it.second.spinDegPerSec }
        assertTrue(speeds.zipWithNext().all { (a, b) -> b >= a } && speeds.last() > speeds.first())
        val (lastAt, last) = seen.last()
        assertTrue(lastAt >= 130 * 60_000L)
        assertEquals(1, last.incomingCount)
        assertEquals(com.juice.core.notify.MAX_NUDGE_SPIN_DEG_PER_SEC, last.spinDegPerSec, 0.01f)
    }

    @Test
    fun nudgeStopsOnceTheOverdueItemIsCompleted() = kotlinx.coroutines.test.runTest {
        val overdue = incoming("a", 10, 130)
        val done = overdue.copy(status = com.juice.core.model.ItemStatus.Completed)
        val clock = virtualClock()
        testScheduler.advanceTimeBy(200 * 60_000L)
        val before = nudgeTicker(listOf(overdue), clock).first()
        val after = nudgeTicker(listOf(done), clock).first()
        assertEquals(1, before.incomingCount)
        assertEquals(0, after.incomingCount)
        assertEquals(0f, after.spinDegPerSec)
    }

    @Test
    fun nudgeCountsASecondItemWhenItsReminderPasses() = kotlinx.coroutines.test.runTest {
        val seen = mutableListOf<Pair<Long, Int>>()
        val job = launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            nudgeTicker(listOf(incoming("a", 10, 300), incoming("b", 60, 120)), virtualClock())
                .collect { seen += testScheduler.currentTime to it.incomingCount }
        }
        testScheduler.advanceTimeBy(70 * 60_000L)
        job.cancel()
        assertEquals(1, seen.first { it.first == 10 * 60_000L }.second)
        assertEquals(2, seen.first { it.first == 60 * 60_000L }.second)
    }

    @Test
    fun handleCountsIncomingDeadlinesWithTheOverlayClosed() {
        // The handle's frame callback re-posts itself, so a running Choreographer would keep the looper busy forever.
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        org.robolectric.shadows.ShadowSettings.setCanDrawOverlays(true)
        val clock = MutableClock(base.plusSeconds(30 * 60))
        val database = com.juice.data.JuiceDatabase.open(context)
        val repository = com.juice.data.ItemRepository(database.itemDao())
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            database.clearAllTables()
            repository.save(incoming("a", 10, 130))
            repository.save(incoming("b", 20, 300))
        }
        val controller = Robolectric.buildService(OverlayService::class.java).create()
        controller.get().clock = clock
        controller.startCommand(0, 1)
        awaitOpenItems(controller.get(), 2)
        // The nudge is collected in its own coroutine after the count lands, so wait for it as well.
        awaitCondition { controller.get().handleNudge?.count == 2 }
        assertEquals(2, controller.get().handleNudge?.count)
        assertTrue(controller.get().handleNudge!!.spinDegPerSec > 0f)
        assertEquals(controller.get().getResources().getQuantityString(com.juice.R.plurals.strip_open_deadlines, 2, 2), "Open Juice, 2 deadlines coming")
    }

    // Room's query executors run off the main thread. Hand the looper over until the count lands, parking
    // briefly between checks so a loaded machine gives those executors time instead of exhausting a fixed spin.
    private fun awaitOpenItems(service: OverlayService, count: Int) {
        awaitCondition { service.openItemCount == count }
        assertEquals(count, service.openItemCount)
    }

    private fun awaitCondition(done: () -> Boolean) {
        val looper = shadowOf(android.os.Looper.getMainLooper())
        var checks = 0
        while (true) {
            looper.idle()
            if (done() || ++checks >= MAX_AWAIT_CHECKS) break
            java.util.concurrent.locks.LockSupport.parkNanos(AWAIT_PARK_NANOS)
        }
    }

    private companion object {
        const val AWAIT_PARK_NANOS = 1_000_000L
        const val MAX_AWAIT_CHECKS = 60_000
    }
}
