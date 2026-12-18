package com.example

import android.app.Application
import com.example.enrollment.DriverNameMismatchException
import com.example.enrollment.EnrollmentContract
import com.example.enrollment.EnrollmentCredentials
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The typed driver name is compared with the registered name from the grant.
 * Persian/Arabic keyboard variants of the same name must match (mirrors the
 * server-side `_driver_identity_signature` normalization in BarPro), while a
 * genuinely different name must still be refused.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EnrollmentNameNormalizationTest {

    private fun credentials(driverName: String) = EnrollmentCredentials(
        driverPhone = "09120000001",
        endpointUrl = "http://87.107.160.251/api/v1/otp/sms-forwarder/09120000001",
        webhookToken = "token",
        hubMci = "",
        hubIrancell = "",
        driverName = driverName
    )

    @Test fun arabicYehAndKafMatchPersianOnes() {
        // Registered with ی (U+06CC) and ک (U+06A9); typed with ي (U+064A) and ك (U+0643).
        EnrollmentContract.requireNameMatch(
            credentials("غلامحسن ابکتی"),
            "غلامحسن ابكتي"
        )
    }

    @Test fun arabicTehMarbutaAndYehMatchPersianForms() {
        EnrollmentContract.requireNameMatch(
            credentials("فاطمه هوشیار"),
            "فاطمة هوشيار"
        )
    }

    @Test fun alefVariantsMatchPlainAlef() {
        EnrollmentContract.requireNameMatch(credentials("آرش قاسمی"), "ارش قاسمی")
        EnrollmentContract.requireNameMatch(credentials("ارش قاسمی"), "أرش قاسمی")
        EnrollmentContract.requireNameMatch(credentials("ارش قاسمی"), "إرش قاسمی")
    }

    @Test fun alefMaksuraMatchesYeh() {
        EnrollmentContract.requireNameMatch(credentials("مصطفی کریمی"), "مصطفى كريمي")
    }

    @Test fun zwnjAndSpaceAreEquivalent() {
        EnrollmentContract.requireNameMatch(
            credentials("نیم فاصله"),
            "نیم‌فاصله"
        )
        EnrollmentContract.requireNameMatch(
            credentials("محمد‌رضا کریمی"),
            "محمد رضا کریمی"
        )
    }

    @Test fun diacriticsAreIgnored() {
        EnrollmentContract.requireNameMatch(
            credentials("محمد کریمی"),
            "مُحمد کرِیمی"
        )
    }

    @Test fun surroundingAndRepeatedWhitespaceIsCollapsed() {
        EnrollmentContract.requireNameMatch(
            credentials("غلامحسن ابکتی"),
            "  غلامحسن   ابکتی  "
        )
    }

    @Test fun genuinelyDifferentNameIsStillRefused() {
        assertThrows(DriverNameMismatchException::class.java) {
            EnrollmentContract.requireNameMatch(
                credentials("غلامحسن ابکتی"),
                "غلامحسن محمدی"
            )
        }
    }

    @Test fun blankRequestedNameKeepsTheLegacySkip() {
        // No typed name means "skip the check" (legacy path); a typed name
        // against an empty registered name is still a mismatch.
        EnrollmentContract.requireNameMatch(credentials("غلامحسن ابکتی"), "")
        assertThrows(DriverNameMismatchException::class.java) {
            EnrollmentContract.requireNameMatch(credentials(""), "غلامحسن ابکتی")
        }
    }
}
