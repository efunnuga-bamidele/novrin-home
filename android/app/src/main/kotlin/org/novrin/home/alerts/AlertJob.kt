package org.novrin.home.alerts

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.novrin.home.HomeApp
import org.novrin.home.model.BackgroundChecks

/** Asks all servers for new alerts, about every 15 minutes. */
class AlertJob : JobService() {
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as HomeApp
        work = app.scope.launch {
            app.model.checkAlerts()
            jobFinished(params, false)
        }
        return true
    }

    /** The next turn comes by itself. */
    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return false
    }
}

class AlertSchedule(private val context: Context) : BackgroundChecks {
    companion object {
        /** Take another number when [info] changes: a job that is already planned is left as it is. */
        const val ID = 1
        const val EVERY_MILLIS = 15 * 60_000L

        fun info(context: Context): JobInfo = JobInfo.Builder(ID, ComponentName(context, AlertJob::class.java))
            .setPeriodic(EVERY_MILLIS)
            .setPersisted(true)
            // Any network, the VPN too, and also one without internet: the server is at home
            .setRequiredNetwork(NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build())
            .build()
    }

    /** Planning it again would stop the job that may have started this process, and begin the 15 minutes anew. */
    override fun set(on: Boolean) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        if (!on) jobs.cancel(ID) else if (jobs.getPendingJob(ID) == null) jobs.schedule(info(context))
    }
}
