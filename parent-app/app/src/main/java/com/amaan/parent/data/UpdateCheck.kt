package com.amaan.parent.data

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** نتيجة سؤال موقع السياسات: فيه إصدار أحدث ولا لأ. */
sealed class UpdateResult {
    data class Newer(
        val version: String,
        val versionCode: Int,
        val pageUrl: String,
        val sha256: String?
    ) : UpdateResult()

    data class Current(val version: String) : UpdateResult()
    data class Failed(val reason: String) : UpdateResult()
}

/**
 * فحص التحديثات من ملف الإصدارات المنشور.
 * مفيش تنزيل ولا تثبيت هنا: الشاشة بتعرض النتيجة بس، والمستخدم بيفتح صفحة التنزيل بنفسه.
 */
object UpdateCheck {
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    /** بتحجب — تنادى من coroutine. مبتـthrowش أبدًا. */
    fun check(ctx: Context): UpdateResult {
        val installed = runCatching {
            @Suppress("DEPRECATION")
            val i = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            i.versionCode to (i.versionName ?: "")
        }.getOrNull() ?: return UpdateResult.Failed("مش قادر أقرا إصدار التطبيق")

        return try {
            val req = Request.Builder()
                .url("${SupportLinks.LATEST_JSON}?t=${System.currentTimeMillis()}")
                .header("Cache-Control", "no-cache")
                .build()
            client.newCall(req).execute().use { res ->
                val body = res.body?.string().orEmpty()
                if (!res.isSuccessful || body.isBlank()) {
                    return UpdateResult.Failed("الخادم رد ${res.code}")
                }
                val app = JSONObject(body)
                    .getJSONObject("apps")
                    .optJSONObject(SupportLinks.UPDATE_KEY)
                    ?: return UpdateResult.Failed("التطبيق مش متسجل في ملف الإصدارات")
                val code = app.optInt("versionCode", 0)
                val name = app.optString("version", "")
                if (code > installed.first) {
                    UpdateResult.Newer(
                        version = name,
                        versionCode = code,
                        pageUrl = app.optString("url").ifBlank { app.optString("apk") },
                        sha256 = app.optString("sha256").ifBlank { null }
                    )
                } else {
                    UpdateResult.Current(installed.second.ifBlank { installed.first.toString() })
                }
            }
        } catch (e: Exception) {
            UpdateResult.Failed(e.message ?: "مفيش اتصال")
        }
    }
}
