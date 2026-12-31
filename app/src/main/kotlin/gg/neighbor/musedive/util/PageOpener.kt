// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.util

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import gg.neighbor.musedive.a11y.PilotAccessibilityService
import gg.neighbor.musedive.core.command.OpenPageRequest
import gg.neighbor.musedive.core.command.OpenPageResult
import gg.neighbor.musedive.museDive
import gg.neighbor.musedive.notify.MuseNotificationListener

/** Opens specific app pages, deep links, Activities, or jumps directly into a recent notification's chat. */
object PageOpener {
    fun open(context: Context, req: OpenPageRequest): OpenPageResult {
        val launcher: Context = PilotAccessibilityService.current ?: context.applicationContext

        // 1. Direct jump via captured notification PendingIntent (e.g. WeChat group / Douyin DM).
        if (req.notificationId != null) {
            val pi = MuseNotificationListener.intentForId(req.notificationId!!)
                ?: return OpenPageResult(false, "no cached notification intent for id=${req.notificationId}")
            return firePendingIntent(launcher, pi, "notif#${req.notificationId}")
        }
        if (req.chat != null) {
            val pi = MuseNotificationListener.intentForChat(req.packageName, req.chat!!)
            if (pi != null) {
                return firePendingIntent(launcher, pi, "chat=${req.chat}")
            }
            val match = context.museDive.notifications.findLatestByChat(req.chat!!, req.packageName)
            if (match != null) {
                val pi2 = MuseNotificationListener.intentForId(match.id)
                if (pi2 != null) return firePendingIntent(launcher, pi2, "chat=${match.conversation}")
            }
            return OpenPageResult(false, "no recent notification found for chat='${req.chat}'")
        }

        // 2. Explicit Intent / URI / Component launch.
        val intent = Intent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        when {
            req.action != null -> intent.action = req.action
            req.uri != null -> intent.action = Intent.ACTION_VIEW
        }
        req.uri?.let { intent.data = Uri.parse(it) }
        if (req.packageName != null && req.activity != null) {
            val cls = if (req.activity!!.startsWith(".")) req.packageName!! + req.activity!! else req.activity!!
            intent.component = ComponentName(req.packageName!!, cls)
        } else if (req.packageName != null) {
            intent.`package` = req.packageName
            if (intent.action == null && intent.data == null) {
                val launch = context.packageManager.getLaunchIntentForPackage(req.packageName!!)
                    ?: return OpenPageResult(false, "no launchable activity for ${req.packageName}")
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                req.extras.forEach { (k, v) -> launch.putExtra(k, v) }
                return startIntent(launcher, launch, req.packageName!!)
            }
        }
        req.extras.forEach { (k, v) -> intent.putExtra(k, v) }
        val target = req.uri ?: "${req.packageName.orEmpty()}/${req.activity.orEmpty()}".trim('/')
        return startIntent(launcher, intent, target.ifEmpty { req.action.orEmpty() })
    }

    private fun startIntent(context: Context, intent: Intent, target: String): OpenPageResult = runCatching {
        context.startActivity(intent)
        OpenPageResult(true, "launched", target)
    }.getOrElse { e ->
        OpenPageResult(false, e.javaClass.simpleName + ": " + (e.message ?: "launch failed"), target)
    }

    private fun firePendingIntent(context: Context, pi: PendingIntent, target: String): OpenPageResult = runCatching {
        val opts = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                .toBundle()
        } else null
        pi.send(context, 0, null, null, null, null, opts)
        OpenPageResult(true, "opened_via_notification", target)
    }.getOrElse { e ->
        OpenPageResult(false, e.javaClass.simpleName + ": " + (e.message ?: "pendingIntent failed"), target)
    }
}
