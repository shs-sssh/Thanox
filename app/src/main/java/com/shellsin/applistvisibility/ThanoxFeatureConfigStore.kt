package com.shellsin.applistvisibility

import android.content.Context
import android.os.Bundle

object ThanoxFeatureConfigStore {
    private const val AUTHORITY = "com.shellsin.applistvisibility.provider"

    fun load(context: Context): ThanoxFeatureConfig {
        val uri = android.net.Uri.parse("content://$AUTHORITY/config")
        val result = runCatching {
            context.contentResolver.call(uri, "getFeatureConfig", null, null)
        }.getOrNull()
        return ThanoxFeatureConfigCodec.decode(result?.getString("json"))
    }

    fun save(context: Context, config: ThanoxFeatureConfig) {
        val uri = android.net.Uri.parse("content://$AUTHORITY/config")
        val extras = Bundle().apply {
            putString("json", ThanoxFeatureConfigCodec.encode(config))
        }
        val result = context.contentResolver.call(uri, "setFeatureConfig", null, extras)
        check(result?.getBoolean("ok") == true) {
            result?.getString("error") ?: "Feature configuration write failed"
        }
        ThanoxRemoteConfig.publish(ThanoxFeatureConfigCodec.encode(config))
        context.contentResolver.notifyChange(uri, null)
    }
}
