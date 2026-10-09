package com.saketh.liftfuel

import android.content.Context
import com.saketh.liftfuel.core.ServiceAccountKey
import java.io.File

/** The Google service-account key, kept in app-private storage (excluded from backups). */
object KeyFile {
    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "service-account.json")

    fun load(ctx: Context): ServiceAccountKey? =
        file(ctx).takeIf { it.exists() }?.let { runCatching { ServiceAccountKey.parse(it.readText()) }.getOrNull() }

    /** Validates and stores a key; throws IllegalArgumentException with a readable message when it isn't one. */
    fun save(ctx: Context, json: String): ServiceAccountKey {
        val key = ServiceAccountKey.parse(json)
        val dest = file(ctx)
        val tmp = File(dest.parentFile, dest.name + ".tmp")
        tmp.writeText(json)
        if (!tmp.renameTo(dest)) {
            dest.writeText(json)
            tmp.delete()
        }
        TokenCache.clear()
        return key
    }

    /** Imports and deletes a key dropped with adb into the app's external files folder. */
    fun importDropIn(ctx: Context): ServiceAccountKey? {
        val drop = File(ctx.getExternalFilesDir(null) ?: return null, Config.KEY_DROP_FILE)
        if (!drop.exists()) return null
        return try {
            save(ctx, drop.readText())
        } finally {
            drop.delete()
        }
    }
}
