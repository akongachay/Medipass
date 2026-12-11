package vn.medipass.android

import android.os.Build
import java.io.File

object DeviceRiskSignals {
    fun current(): vn.medipass.android.api.DeviceSignals =
        vn.medipass.android.api.DeviceSignals(
            rootIndicators = Build.TAGS?.contains("test-keys") == true ||
                listOf(
                    "/system/app/Superuser.apk",
                    "/system/xbin/su",
                    "/system/bin/su",
                    "/sbin/su",
                    "/data/adb/magisk"
                ).any { File(it).exists() },
            emulator = Build.FINGERPRINT.startsWith("generic") ||
                Build.MODEL.contains("Emulator", ignoreCase = true) ||
                Build.MODEL.contains("Android SDK built for", ignoreCase = true) ||
                Build.HARDWARE in setOf("goldfish", "ranchu") ||
                Build.PRODUCT in setOf("sdk", "sdk_gphone64_x86_64")
        )
}
