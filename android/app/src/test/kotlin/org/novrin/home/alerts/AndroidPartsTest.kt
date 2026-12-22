package org.novrin.home.alerts

import android.app.NotificationManager
import android.app.job.JobScheduler
import android.content.Intent
import android.net.NetworkCapabilities
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.novrin.home.HomeApp
import org.novrin.home.MainActivity
import org.novrin.home.core.AlertNotice
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The job, the notifications and the activity, as Android sees them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidPartsTest {
    private val app = RuntimeEnvironment.getApplication() as HomeApp
    private val jobs = app.getSystemService(JobScheduler::class.java)
    private val manager = app.getSystemService(NotificationManager::class.java)
    private fun notice(id: Int, server: String) = AlertNotice("$server-$id", server, "Home", "Media is almost full", "88 % is used.")

    @Test fun `the job comes back after a restart and needs a network, but no internet`() {
        AlertSchedule(app).set(true)
        val job = jobs.getPendingJob(AlertSchedule.ID)!!
        assertEquals(15 * 60_000L, job.intervalMillis)
        assertTrue(job.isPeriodic && job.isPersisted)
        val network = job.requiredNetwork!!
        for (c in listOf(NetworkCapabilities.NET_CAPABILITY_NOT_VPN, NetworkCapabilities.NET_CAPABILITY_INTERNET, NetworkCapabilities.NET_CAPABILITY_VALIDATED)) assertFalse("$c", network.hasCapability(c))
        AlertSchedule(app).set(false)
        assertNull(jobs.getPendingJob(AlertSchedule.ID))
    }

    @Test fun `a job that is planned is left alone`() {
        AlertSchedule(app).set(true)
        val first = jobs.getPendingJob(AlertSchedule.ID)
        AlertSchedule(app).set(true)
        assertTrue(first === jobs.getPendingJob(AlertSchedule.ID))
    }

    @Test fun `a tap opens the server the alert is about`() {
        val n = Notifications(app)
        n.tell(notice(1, "a"))
        n.tell(notice(1, "b"))
        val intents = manager.activeNotifications.associate { it.tag to shadowOf(it.notification.contentIntent) }
        assertEquals("a", intents["a-1"]!!.savedIntent.getStringExtra(Notifications.SERVER))
        assertEquals("b", intents["b-1"]!!.savedIntent.getStringExtra(Notifications.SERVER))
        assertEquals(MainActivity::class.java.name, intents["a-1"]!!.savedIntent.component!!.className)
        assertNotEquals(intents["a-1"], intents["b-1"])
        n.clear("a")
        assertEquals(listOf("b-1"), manager.activeNotifications.map { it.tag })
    }

    @Test fun `one notification is taken back and the others stay`() {
        val n = Notifications(app)
        n.tell(notice(1, "a"))
        n.tell(notice(2, "a"))
        n.takeBack("a-1")
        assertEquals(listOf("a-2"), manager.activeNotifications.map { it.tag })
    }

    @Test fun `notifications that Android would drop are not allowed`() {
        val n = Notifications(app)
        assertTrue(n.allowed)
        shadowOf(manager).setNotificationsEnabled(false)
        assertFalse(n.allowed)
    }

    @Test fun `a link opens the one activity and is only asked about`() {
        val link = "novrinhome://pair?h=10.66.0.1&p=8686&f=${"a".repeat(64)}&c=7K3QMX9T2B"
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE)
        val found = app.packageManager.resolveActivity(view, 0)!!.activityInfo
        assertEquals(MainActivity::class.java.name, found.name)
        assertEquals(android.content.pm.ActivityInfo.LAUNCH_SINGLE_TASK, found.launchMode)
        assertNull(app.packageManager.resolveActivity(Intent(Intent.ACTION_VIEW, Uri.parse("novrinhome://other")), 0))

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        assertNull(app.model.state.value.asked)
        activity.newIntent(view)
        assertEquals("10.66.0.1", app.model.state.value.asked!!.link!!.address.host)
        assertTrue(app.model.state.value.servers.isEmpty())
        app.model.askedIsDone()
        activity.recreate()
        assertNull(app.model.state.value.asked)
        activity.close()

        Robolectric.buildActivity(MainActivity::class.java, view).setup().close()
        assertNotNull(app.model.state.value.asked)
    }
}
