package com.amaan.app

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * The third path that brings protection back, for the phones where the alarm path is refused.
 *
 * Why it exists: starting a foreground service from the background is allowed from an *exact* alarm
 * only. Without `USE_EXACT_ALARM` (removed on purpose: Google Play restricts it to alarm, timer and
 * calendar apps) the watchdog is exact only when the person grants "alarms & reminders". When they
 * refuse, [GuardWatchdog] falls back to a doze-allowed inexact alarm and the platform may refuse the
 * start, so protection would come back only after the app is opened by hand.
 *
 * WorkManager runs its periodic work through JobScheduler, which the platform runs in the background
 * without asking the app to be in the foreground. The worker still cannot force a foreground-service
 * start that the platform refuses; what it guarantees is that the attempt keeps being made, that the
 * alarm chain is re-armed, and that a phone which stays unprotected is not silent about it.
 */
object GuardRevive {

    /** WorkManager's minimum period. Shorter values are silently rounded up to this. */
    private const val PERIOD_MINUTES = 15L

    private const val WORK = "amaan_guard_revive"

    /** Idempotent: KEEP leaves an already-scheduled chain alone. */
    fun schedule(ctx: Context) {
        runCatching {
            val request = PeriodicWorkRequestBuilder<GuardReviveWorker>(PERIOD_MINUTES, TimeUnit.MINUTES).build()
            WorkManager.getInstance(ctx)
                .enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }

    fun cancel(ctx: Context) {
        runCatching { WorkManager.getInstance(ctx).cancelUniqueWork(WORK) }
    }
}

/**
 * One attempt per period. Every refusal is a normal outcome, never an error: the phone may be
 * unpaired, protection may be switched off on this device, or the acceptance may have been withdrawn.
 */
class GuardReviveWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext

        // A withdrawn acceptance stops the chain itself; nothing here may outlive it.
        if (!ConsentStore(ctx).isActive) {
            GuardRevive.cancel(ctx)
            return Result.success()
        }
        val settings = Settings(ctx)
        if (!settings.paired || !settings.guardOn) return Result.success()

        // Same rule as the service: no visible notification, no tracking.
        if (!Notify.allowed(ctx)) {
            runCatching { StopReporter.report(ctx, "الحماية لسه متوقفة: إشعارات أمان مقفولة على فون ${settings.childName}") }
            return Result.success()
        }

        val started = runCatching {
            val svc = Intent(ctx, GuardService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(svc) else ctx.startService(svc)
        }.isSuccess

        // Either way the alarm chain is re-armed: it is the path that works when this one is refused,
        // and a chain that dies after one refused start is not a chain.
        GuardWatchdog.schedule(ctx)
        if (!started) {
            runCatching { StopReporter.report(ctx, "محاولة إعادة تشغيل الحماية من العمل الدوري اترفضت على فون ${settings.childName}") }
        }
        return Result.success()
    }
}
