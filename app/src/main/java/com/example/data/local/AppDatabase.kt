package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.model.AuthType
import com.example.data.model.FilterRule
import com.example.data.model.ForwardConfig
import com.example.data.model.ForwardFilterMode
import com.example.data.model.ForwardLog
import com.example.data.model.MatchType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Database(
    entities = [FilterRule::class, ForwardLog::class, ForwardConfig::class],
    version = 11,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun filterRuleDao(): FilterRuleDao
    abstract fun forwardLogDao(): ForwardLogDao
    abstract fun forwardConfigDao(): ForwardConfigDao

    companion object {
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE forward_logs ADD COLUMN recipientPhone TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE forward_logs ADD COLUMN messageFingerprint TEXT NOT NULL DEFAULT ''")
                db.execSQL("UPDATE app_config SET endpointUrl = REPLACE(endpointUrl, '/api/v1/rpa/sms-forwarder', '/api/v1/otp/sms-forwarder')")
                db.execSQL("UPDATE app_config SET authHeaderKey = 'X-OTP-Webhook-Token' WHERE authHeaderKey = 'X-Forwarder-Secret'")
                // Version 6 shipped pre-enabled sample settings without an actual opt-in.
                db.execSQL("UPDATE app_config SET isMasterEnabled = 0, userConsentGiven = 0, enableSmsFallback = 0")
            }
        }

        /** Adds the remote-config / self-update channel and the explicit cleartext acknowledgement. */
        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE app_config ADD COLUMN allowCleartextTransport INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE app_config ADD COLUMN configManifestUrl TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE app_config ADD COLUMN updateManifestUrl TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE app_config ADD COLUMN autoUpdateEnabled INTEGER NOT NULL DEFAULT 1")
                // An existing install is already configured and working; do not send it back
                // through the first-run wizard.
                db.execSQL("ALTER TABLE app_config ADD COLUMN setupCompleted INTEGER NOT NULL DEFAULT 1")
            }
        }

        /** Adds primarySmsRelayEnabled to support always-on SMS relay to BarPro gateway SIM. */
        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE app_config ADD COLUMN primarySmsRelayEnabled INTEGER NOT NULL DEFAULT 1")
            }
        }

        /**
         * Adds the second Hub SIM (Irancell) so carrier-matched on-net relay and SIM failover have a
         * real destination. Existing installs keep working on the single
         * `fallbackServerPhoneNumber` leg until the operator fills this in.
         */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE app_config ADD COLUMN hubIrancellPhoneNumber TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_forward_logs_messageFingerprint_recipientPhone_receivedTimestamp ON forward_logs (messageFingerprint, recipientPhone, receivedTimestamp)")
                db.execSQL("UPDATE forward_logs SET status = 'SMS_DELIVERED' WHERE status = 'SUCCESS' AND httpStatusCode IS NULL AND lastRetryTimestamp IS NOT NULL AND responseSummary LIKE '%ثبت سرور را در پنل بررسی کنید.%'")
            }
        }

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "sms_forwarder_database"
                )
                    .addCallback(DatabaseCallback(context))
                    .addMigrations(MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11)
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                INSTANCE = instance
                instance
            }
        }

        fun getInstance(context: Context): AppDatabase = getDatabase(context)

        private class DatabaseCallback(
            private val context: Context
        ) : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                CoroutineScope(Dispatchers.IO).launch {
                    val database = getDatabase(context)
                    // Pre-populate with default config
                    // Enrollment can finish while this callback runs; defaults must not replace it.
                    database.forwardConfigDao().insertDefaultIfAbsent(
                        com.example.network.ManagedTransport.initialConfiguration()
                    )

                    // Pre-populate with helpful filter rules for BarPro, logistics, and OTPs
                    database.filterRuleDao().insertRule(
                        FilterRule(
                            senderPattern = "BAR PRO",
                            matchType = MatchType.CONTAINS,
                            label = "سامانه بارپرو (BarPro)",
                            keywordFilter = "",
                            isEnabled = true
                        )
                    )
                    database.filterRuleDao().insertRule(
                        FilterRule(
                            senderPattern = "7777000982",
                            matchType = MatchType.PREFIX,
                            label = "سامانه رسمی بارنامه شهری (UTCMS) - ۷۷۷۷۰۰۰۹۸۲",
                            keywordFilter = "",
                            isEnabled = true
                        )
                    )
                    database.filterRuleDao().insertRule(
                        FilterRule(
                            senderPattern = "7777",
                            matchType = MatchType.PREFIX,
                            label = "سرشماره ۷۷۷۷ (سامانه بارنامه شهری)",
                            keywordFilter = "",
                            isEnabled = true
                        )
                    )
                    database.filterRuleDao().insertRule(
                        FilterRule(
                            senderPattern = "20007777",
                            matchType = MatchType.PREFIX,
                            label = "سامانه رسمی بارنامه (UTCMS) - ۲۰۰۰۷۷۷۷",
                            keywordFilter = "",
                            isEnabled = true
                        )
                    )
                    database.filterRuleDao().insertRule(
                        FilterRule(
                            senderPattern = "30001923",
                            matchType = MatchType.PREFIX,
                            label = "سامانه راهداری و حمل‌ونقل - ۳۰۰۰۱۹۲۳",
                            keywordFilter = "",
                            isEnabled = true
                        )
                    )
                    database.filterRuleDao().insertRule(
                        FilterRule(
                            senderPattern = "10008545",
                            matchType = MatchType.PREFIX,
                            label = "سامانه اطلاع‌رسانی راهداری - ۱۰۰۰۸۵۴۵",
                            keywordFilter = "",
                            isEnabled = true
                        )
                    )
                    database.filterRuleDao().insertRule(
                        FilterRule(
                            senderPattern = "3000",
                            matchType = MatchType.PREFIX,
                            label = "سرشماره ۳۰۰۰ (خدماتی و ورود ناوگان)",
                            keywordFilter = "کد,ورود,تایید,بارنامه",
                            isEnabled = true
                        )
                    )
                    database.filterRuleDao().insertRule(
                        FilterRule(
                            senderPattern = "5000",
                            matchType = MatchType.PREFIX,
                            label = "سرشماره ۵۰۰۰ (خدماتی و کد ورود)",
                            keywordFilter = "کد,ورود,تایید,بارنامه",
                            isEnabled = true
                        )
                    )
                    database.filterRuleDao().insertRule(
                        FilterRule(
                            senderPattern = "2000",
                            matchType = MatchType.PREFIX,
                            label = "سرشماره ۲۰۰۰ (پیامک‌های اعتبارسنجی)",
                            keywordFilter = "",
                            isEnabled = true
                        )
                    )
                    database.filterRuleDao().insertRule(
                        FilterRule(
                            senderPattern = "98",
                            matchType = MatchType.PREFIX,
                            label = "سامانه‌های پیامک خدماتی و بانکی",
                            keywordFilter = "کد,رمز,OTP,بارنامه,تایید",
                            isEnabled = true
                        )
                    )
                }
            }
        }
    }
}
