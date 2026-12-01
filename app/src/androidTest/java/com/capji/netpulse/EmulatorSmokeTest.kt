package com.capji.netpulse

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import androidx.test.rule.GrantPermissionRule
import org.junit.Rule
import org.junit.rules.RuleChain
import org.junit.Test
import java.io.File

/** Runs on a real Android emulator in CI: login screen -> demo router -> tabs -> site & app blocker. Saves screenshots. */
class EmulatorSmokeTest {
    // The app asks for notification permission at launch; that system dialog would pause the activity, so grant it up front.
    private val perm = GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)
    private val compose = createAndroidComposeRule<MainActivity>()
    @get:Rule val chain: RuleChain = RuleChain.outerRule(perm).around(compose)
    private val rule get() = compose

    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private fun s(id: Int) = ctx.getString(id)

    private fun shot(name: String) {
        val dir = ctx.getExternalFilesDir(null) ?: return
        UiDevice.getInstance(inst).takeScreenshot(File(dir, "$name.png"))
    }

    private fun waitText(text: String, seconds: Long = 20) =
        rule.waitUntil(seconds * 1000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    @Test fun fullFlowOnDemoRouter() {
        waitText(s(R.string.try_demo))
        shot("1_login")
        rule.onNodeWithText(s(R.string.try_demo)).performScrollTo().performClick()

        waitText(s(R.string.nav_devices), 30)
        shot("2_home")

        rule.onAllNodesWithText(s(R.string.nav_devices)).onFirst().performClick()
        rule.waitForIdle(); Thread.sleep(1500)
        shot("3_devices")

        rule.onAllNodesWithText(s(R.string.nav_router)).onFirst().performClick()
        waitText(s(R.string.site_title))
        shot("4_router")

        rule.onAllNodesWithText(s(R.string.site_title)).onFirst().performScrollTo().performClick()
        waitText(s(R.string.site_mode_router))
        shot("5_site_blocker")

        rule.onNodeWithText(s(R.string.site_domain_hint)).performTextInput("example.com")
        rule.onNodeWithText(s(R.string.site_block_btn)).performClick()
        waitText("example.com")   // appears in the blocked-websites list once the (demo) router accepted it
        shot("6_site_blocked")

        rule.onAllNodesWithText("TikTok").onFirst().assertExists()
    }
}
