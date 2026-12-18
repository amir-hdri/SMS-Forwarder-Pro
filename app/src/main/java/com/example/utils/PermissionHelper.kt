package com.example.utils

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

enum class PermissionType {
    RUNTIME_PERMISSION,
    BATTERY_OPTIMIZATION,
    NOTIFICATION_LISTENER
}

enum class PermissionCategory(val faTitle: String, val enTitle: String) {
    SMS("پیامک", "SMS"),
    NOTIFICATION("اعلان‌ها", "Notification"),
    BACKGROUND("پس‌زمینه", "Background")
}

data class PermissionItemInfo(
    val id: String,
    val title: String,
    val description: String,
    val isGranted: Boolean,
    val isRequired: Boolean,
    val permissionType: PermissionType,
    val manifestPermission: String? = null,
    val category: PermissionCategory = PermissionCategory.SMS
)

object PermissionHelper {

    fun isReceiveSmsGranted(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECEIVE_SMS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isReadSmsGranted(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_SMS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isSendSmsGranted(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isReadPhoneStateGranted(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
    }

    /** Required to learn which SIM actually carries the driver's own number. */
    fun isReadPhoneNumbersGranted(context: Context): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return false
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_NUMBERS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isPostNotificationGranted(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun isBatteryOptimizationIgnored(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            powerManager?.isIgnoringBatteryOptimizations(context.packageName) ?: true
        } else {
            true
        }
    }

    fun isNotificationListenerEnabled(context: Context): Boolean {
        return try {
            val enabledListeners = NotificationManagerCompat.getEnabledListenerPackages(context)
            enabledListeners.contains(context.packageName)
        } catch (_: Exception) {
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            )
            flat?.contains(context.packageName) == true
        }
    }

    fun areCriticalPermissionsGranted(context: Context): Boolean {
        return areForwardingPermissionsGranted(context) && isPostNotificationGranted(context)
    }

    fun areForwardingPermissionsGranted(context: Context): Boolean =
        com.example.enrollment.EnrollmentContract.permissionsAllowActivation(
            com.example.BuildConfig.APP_ROLE, isReceiveSmsGranted(context), isSendSmsGranted(context)
        )

    fun areDriverSimPermissionsGranted(context: Context): Boolean {
        if (com.example.BuildConfig.APP_ROLE != "DRIVER") return true
        val hasPhoneState = isReadPhoneStateGranted(context)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            hasPhoneState && isReadPhoneNumbersGranted(context)
        } else {
            hasPhoneState
        }
    }

    fun getRequiredRuntimePermissions(): Array<String> {
        val permissions = mutableListOf(
            Manifest.permission.RECEIVE_SMS
        )
        if (com.example.BuildConfig.APP_ROLE == "DRIVER") permissions.add(Manifest.permission.SEND_SMS)
        // The activation SMS must leave from the SIM whose number was entered, so the
        // platform must let this app read each SIM's own number.
        if (com.example.BuildConfig.APP_ROLE == "DRIVER" &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            permissions.add(Manifest.permission.READ_PHONE_NUMBERS)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return permissions.toTypedArray()
    }

    /** Driver activation also needs READ_PHONE_STATE to enumerate active dual-SIM slots. */
    fun getDriverActivationRuntimePermissions(): Array<String> {
        val permissions = getRequiredRuntimePermissions().toMutableList()
        if (com.example.BuildConfig.APP_ROLE == "DRIVER" &&
            !permissions.contains(Manifest.permission.READ_PHONE_STATE)) {
            permissions.add(Manifest.permission.READ_PHONE_STATE)
        }
        return permissions.toTypedArray()
    }

    fun getAllPermissionsStatus(context: Context): List<PermissionItemInfo> {
        val list = mutableListOf<PermissionItemInfo>()

        list.add(
            PermissionItemInfo(
                id = "receive_sms",
                title = "دریافت پیامک (RECEIVE_SMS)",
                description = "دریافت بلادرنگ پیامک‌های حاوی کد بارنامه و رمز یکبار مصرف به محض رسیدن به گوشی.",
                isGranted = isReceiveSmsGranted(context),
                isRequired = true,
                permissionType = PermissionType.RUNTIME_PERMISSION,
                manifestPermission = Manifest.permission.RECEIVE_SMS,
                category = PermissionCategory.SMS
            )
        )

        list.add(
            PermissionItemInfo(
                id = "send_sms",
                title = "ارسال پیامک پشتیبان اضطراری (SEND_SMS)",
                description = "ارسال کد بارنامه به هاب بارپرو در صورت قطعی اینترنت و ارسال پیامک آزمایشی به درخواست راننده.",
                isGranted = isSendSmsGranted(context),
                isRequired = com.example.BuildConfig.APP_ROLE == "DRIVER",
                permissionType = PermissionType.RUNTIME_PERMISSION,
                manifestPermission = Manifest.permission.SEND_SMS,
                category = PermissionCategory.SMS
            )
        )

        list.add(
            PermissionItemInfo(
                id = "read_phone_state",
                title = "خواندن وضعیت سیم‌کارت (READ_PHONE_STATE)",
                description = "انتخاب خودکار سیم‌کارت هم‌شبکه برای فال‌بک پیامکی و تشخیص خودکار شماره راننده (اختیاری در صورت فعال‌سازی فال‌بک).",
                isGranted = isReadPhoneStateGranted(context),
                isRequired = false,
                permissionType = PermissionType.RUNTIME_PERMISSION,
                manifestPermission = Manifest.permission.READ_PHONE_STATE,
                category = PermissionCategory.SMS
            )
        )

        // READ_PHONE_NUMBERS only exists from API 26; older platforms expose no SIM number.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            list.add(
                PermissionItemInfo(
                    id = "read_phone_numbers",
                    title = "خواندن شمارهٔ سیم‌کارت (READ_PHONE_NUMBERS)",
                    description = "ارسال پیامک تأیید از همان سیم‌کارتی که شمارهٔ راننده است؛ بدون این مجوز سرور اثبات هاب را رد می‌کند.",
                    isGranted = isReadPhoneNumbersGranted(context),
                    isRequired = com.example.BuildConfig.APP_ROLE == "DRIVER",
                    permissionType = PermissionType.RUNTIME_PERMISSION,
                    manifestPermission = Manifest.permission.READ_PHONE_NUMBERS,
                    category = PermissionCategory.SMS
                )
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            list.add(
                PermissionItemInfo(
                    id = "post_notifications",
                    title = "ارسال اعلان‌ها (POST_NOTIFICATIONS)",
                    description = "فعال ماندن سرویس دائم فورگراند در پس‌زمینه و نمایش اعلان وضعیت ارسال پیامک.",
                    isGranted = isPostNotificationGranted(context),
                    isRequired = true,
                    permissionType = PermissionType.RUNTIME_PERMISSION,
                    manifestPermission = Manifest.permission.POST_NOTIFICATIONS,
                    category = PermissionCategory.NOTIFICATION
                )
            )
        }

        list.add(
            PermissionItemInfo(
                id = "battery_optimization",
                title = "استثنای بهینه‌سازی باتری (Doze Mode)",
                description = "جلوگیری از توقف خودکار سرویس فوروارد توسط سیستم‌عامل در سفرهای طولانی جاده‌ای.",
                isGranted = isBatteryOptimizationIgnored(context),
                isRequired = false,
                permissionType = PermissionType.BATTERY_OPTIMIZATION,
                category = PermissionCategory.BACKGROUND
            )
        )

        list.add(
            PermissionItemInfo(
                id = "notification_listener",
                title = "سرویس شنود اعلان‌ها (Notification Listener)",
                description = "مسیر پشتیبان دریافت پیامک در شرایط محدودیت شدید پس‌زمینه در اندروید ۱۱ و بالاتر.",
                isGranted = isNotificationListenerEnabled(context),
                isRequired = false,
                permissionType = PermissionType.NOTIFICATION_LISTENER,
                category = PermissionCategory.NOTIFICATION
            )
        )

        return list
    }

    fun requestBatteryOptimization(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (_: Exception) {
                try {
                    val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                } catch (_: Exception) {
                    openAppSettings(context)
                }
            }
        }
    }

    fun openNotificationListenerSettings(context: Context) {
        try {
            val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            openAppSettings(context)
        }
    }

    fun openAppSettings(context: Context) {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            // Ignore if settings cannot be opened
        }
    }
}
