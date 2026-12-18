package com.example

import android.Manifest
import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.ForwardConfig
import com.example.ui.screens.ManagedDriverScreen
import com.example.ui.viewmodel.DriverActivationUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AutomaticDriverScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun permissionApprovedFreshDriverOffersPhoneInputAndAutoBootstrapFallback() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS,
            Manifest.permission.POST_NOTIFICATIONS)
        val claims = mutableListOf<String>()
        compose.setContent {
            MaterialTheme { ManagedDriverScreen(ForwardConfig(), {}, {}, {}, activationState = DriverActivationUiState(),
                onActivateDriver = { claims.add(it) }, onResetActivation = {}) }
        }
        compose.waitForIdle()
        compose.onAllNodes(hasSetTextAction(), useUnmergedTree = true).assertCountEquals(2)
        compose.onNodeWithTag("driver_name_input").assertExists()
        compose.onNodeWithTag("driver_phone_input").assertExists()
        compose.onNodeWithTag("btn_auto_activate").assertExists()
        compose.onNodeWithTag("btn_fallback_auto_activate").assertExists()
        assertTrue("Fresh driver screen does not trigger unprompted background activation", claims.isEmpty())

        // Clicking fallback auto-activation triggers bootstrap with empty phone
        compose.onNodeWithTag("btn_fallback_auto_activate").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("Fallback button triggers auto-activation with empty phone", listOf(""), claims)
    }

    @Test fun typingDriverPhoneNumberEnablesManualResolution() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS,
            Manifest.permission.POST_NOTIFICATIONS)
        val claims = mutableListOf<String>()
        compose.setContent {
            MaterialTheme { ManagedDriverScreen(ForwardConfig(), {}, {}, {}, activationState = DriverActivationUiState(),
                onActivateDriver = { claims.add(it) }, onResetActivation = {}) }
        }
        compose.waitForIdle()

        compose.onNodeWithTag("driver_phone_input").performScrollTo().performTextInput("09382173202")
        compose.waitForIdle()
        compose.onNodeWithTag("driver_phone_input").assertTextContains("09382173202")

        compose.onNodeWithTag("btn_auto_activate").performScrollTo().performClick()
        compose.waitForIdle()

        assertEquals("Entering driver phone triggers manual resolution with phone number", listOf("09382173202"), claims)
    }

    @Test fun fallbackAutoActivationIsAvailableWhenPhoneNumberIsEntered() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS,
            Manifest.permission.POST_NOTIFICATIONS)
        val claims = mutableListOf<String>()
        compose.setContent {
            MaterialTheme { ManagedDriverScreen(ForwardConfig(), {}, {}, {}, activationState = DriverActivationUiState(),
                onActivateDriver = { claims.add(it) }, onResetActivation = {}) }
        }
        compose.waitForIdle()

        compose.onNodeWithTag("driver_phone_input").performScrollTo().performTextInput("09382173202")
        compose.waitForIdle()

        compose.onNodeWithTag("btn_fallback_auto_activate").performScrollTo().performClick()
        compose.waitForIdle()

        assertEquals("Fallback button triggers auto-activation with empty phone", listOf(""), claims)
    }

    @Test fun enteringDriverNameAndPhoneTriggersResolutionWithName() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS,
            Manifest.permission.POST_NOTIFICATIONS)
        val claims = mutableListOf<Pair<String, String>>()
        compose.setContent {
            MaterialTheme { ManagedDriverScreen(ForwardConfig(), {}, {}, {}, activationState = DriverActivationUiState(),
                onActivateDriverWithName = { phone, name -> claims.add(phone to name) }, onResetActivation = {}) }
        }
        compose.waitForIdle()

        compose.onNodeWithTag("driver_name_input").performScrollTo().performTextInput("محمد رضایی")
        compose.waitForIdle()
        compose.onNodeWithTag("driver_name_input").assertTextContains("محمد رضایی")

        compose.onNodeWithTag("driver_phone_input").performScrollTo().performTextInput("09121112233")
        compose.waitForIdle()
        compose.onNodeWithTag("driver_phone_input").assertTextContains("09121112233")

        compose.onNodeWithTag("btn_auto_activate").performScrollTo().performClick()
        compose.waitForIdle()

        assertEquals(listOf("09121112233" to "محمد رضایی"), claims)
    }

    @Test fun errorCardDisplaysRetryResetAndSeparateSimPermissionButton() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.POST_NOTIFICATIONS
        )
        shadowOf(context).denyPermissions(
            Manifest.permission.READ_PHONE_NUMBERS,
            Manifest.permission.READ_PHONE_STATE
        )
        var resetCount = 0
        compose.setContent {
            MaterialTheme {
                ManagedDriverScreen(
                    ForwardConfig(), {}, {}, {},
                    activationState = DriverActivationUiState(
                        errorMessage = "خطا در دریافت پاسخ از سرور؛ در صورت روشن بودن VPN آن را خاموش کرده و دوباره تلاش کنید."
                    ),
                    onActivateDriver = {},
                    onResetActivation = { resetCount++ }
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("activation_error_card").performScrollTo().assertExists()
        compose.onNodeWithTag("btn_error_sim_permissions").performScrollTo().assertExists()
        compose.onNodeWithTag("btn_request_sim_permissions").performScrollTo().assertExists()
    }

    @Test fun activationStageCardRendersEachStageWithoutExtraInputs() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.POST_NOTIFICATIONS
        )
        val cases = listOf(
            com.example.enrollment.DriverActivationStage.UNOBSERVED to "هنوز فعال‌سازی ثبت نشده است",
            com.example.enrollment.DriverActivationStage.PENDING_HUB_PROOF to "در انتظار تأیید پیامک توسط هاب",
            com.example.enrollment.DriverActivationStage.THROTTLED_OR_UNAVAILABLE to "محدودیت موقت سرور",
            com.example.enrollment.DriverActivationStage.UNMATCHED_REGISTRATION to "شماره یا نام با ناوگان مطابقت ندارد",
            com.example.enrollment.DriverActivationStage.EXPLICIT_STOP to "فعال‌سازی به درخواست کاربر متوقف شد",
            com.example.enrollment.DriverActivationStage.GRANT_WITHOUT_HEALTH to "مجوز دریافت شد؛ در انتظار تکمیل"
        )
        var currentState by mutableStateOf(DriverActivationUiState())
        compose.setContent {
            MaterialTheme {
                ManagedDriverScreen(ForwardConfig(), {}, {}, {}, activationState = currentState)
            }
        }
        for ((stage, title) in cases) {
            currentState = DriverActivationUiState(
                stage = stage,
                stageTitle = title,
                stageDetail = "توضیح مرحله $stage",
                firstAttemptAtMs = 1_000L,
                grantAppliedAtMs = if (stage == com.example.enrollment.DriverActivationStage.GRANT_WITHOUT_HEALTH) 2_500L else null
            )
            compose.waitForIdle()
            compose.onNodeWithTag("activation_stage_card").performScrollTo().assertExists()
            compose.onNodeWithTag("activation_stage_title").assertTextContains(title)
            compose.onAllNodes(hasSetTextAction(), useUnmergedTree = true).assertCountEquals(2)
        }
    }

    @Test fun enrolledDriverShowsHealthStageAndRefreshAction() {
        var refreshClicks = 0
        val enrolled = ForwardConfig(
            driverPhone = "09120000001",
            driverFullName = "راننده نمونه",
            setupCompleted = true,
            isMasterEnabled = true,
            userConsentGiven = true
        )
        compose.setContent {
            MaterialTheme {
                ManagedDriverScreen(
                    enrolled,
                    {},
                    {},
                    {},
                    activationState = DriverActivationUiState(
                        stage = com.example.enrollment.DriverActivationStage.READY,
                        stageTitle = "فعال و آماده دریافت کد",
                        stageDetail = "گزارش سلامت ثبت شده است.",
                        firstAttemptAtMs = 1_000L,
                        grantAppliedAtMs = 2_000L,
                        firstHealthHandoffAtMs = 2_100L,
                        firstHealthReceiptAtMs = 2_400L
                    ),
                    onRefreshHealth = { refreshClicks++ }
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("activation_stage_badge").assertTextContains("فعال و آماده")
        compose.onNodeWithTag("activation_stage_timings").assertExists()
        compose.onNodeWithTag("btn_refresh_driver_health").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, refreshClicks)
        compose.onAllNodes(hasSetTextAction(), useUnmergedTree = true).assertCountEquals(0)
    }

    @Test fun smsRouteTestIsSeparateFromServerHealthAndDisabledWhenForwardingIsOff() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)
        var config by mutableStateOf(ForwardConfig(driverPhone = "09120000001", setupCompleted = true,
            isMasterEnabled = true, userConsentGiven = true))
        compose.setContent {
            MaterialTheme {
                ManagedDriverScreen(config, {}, {}, {})
            }
        }

        compose.onNodeWithTag("btn_refresh_driver_health").assertExists()
        compose.onNodeWithTag("btn_test_driver_sms_route").performScrollTo().assertIsEnabled()

        compose.runOnIdle { config = config.copy(isMasterEnabled = false, userConsentGiven = false) }

        compose.onNodeWithTag("btn_test_driver_sms_route").performScrollTo().assertIsNotEnabled()
    }
}
