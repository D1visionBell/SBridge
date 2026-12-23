package app.sbridge.android

import app.sbridge.android.CallAudio.Setup.Method
import app.sbridge.android.AudioSetupDiagnostics.ShizukuIssue
import org.junit.Assert.assertEquals
import org.junit.Test

class SetupRecommendationTest {
    @Test fun distinguishesServiceAvailabilityFromPermissionOnEveryPhone() {
        assertEquals(R.string.s_shizuku_check, shizukuSetupDetail(ShizukuIssue.INACTIVE))
        assertEquals(R.string.s_audio_shizuku_unsupported, shizukuSetupDetail(ShizukuIssue.UNSUPPORTED))
        assertEquals(R.string.s_shizuku_allow, shizukuSetupDetail(ShizukuIssue.DENIED))
        assertEquals(R.string.s_shizuku_ready, shizukuSetupDetail(null))
    }

    @Test fun lostHelperRetriesAreBoundedAndNeverRetryPermissionFailures() {
        val recovery = ShizukuRecovery()
        assertEquals(null, recovery.nextDelay(0, ShizukuIssue.DENIED))
        assertEquals(null, recovery.nextDelay(0, ShizukuIssue.INACTIVE))
        assertEquals(2_000L, recovery.nextDelay(0, null))
        assertEquals(8_000L, recovery.nextDelay(2500, ShizukuIssue.BIND_TIMEOUT))
        assertEquals(null, recovery.nextDelay(12_000, ShizukuIssue.COMPONENT_NOT_READY))
        assertEquals(2_000L, recovery.nextDelay(60_000, null))
    }

    @Test fun guideStartsAtTheFirstMissingRequirement() {
        assertEquals(MainActivity.Step.LINK, recommendedGuideStep(false, true, true, true, true))
        assertEquals(MainActivity.Step.SHARING, recommendedGuideStep(true, true, true, false, true))
        assertEquals(MainActivity.Step.SHARING, recommendedGuideStep(true, false, true, true, true))
        assertEquals(MainActivity.Step.SHARING, recommendedGuideStep(true, true, false, true, false))
        assertEquals(MainActivity.Step.AUDIO, recommendedGuideStep(true, true, true, true, false))
        assertEquals(MainActivity.Step.CALL_TEST, recommendedGuideStep(true, true, true, true, true))
    }

    @Test fun keepsAvailableChoices() {
        for (method in Method.entries) {
            assertEquals(method, recommendedSetupMethod(method, true, true, true))
        }
    }

    @Test fun neverSuggestsRootWithoutAnExistingChoice() {
        assertEquals(Method.SHIZUKU, recommendedSetupMethod(null, true, true, true))
        assertEquals(Method.WIRELESS, recommendedSetupMethod(null, true, true, false))
        assertEquals(Method.USB, recommendedSetupMethod(null, false, true, false))
    }

    @Test fun fallsBackWhenSavedMethodIsUnavailable() {
        assertEquals(Method.USB, recommendedSetupMethod(Method.WIRELESS, false, false, false))
        assertEquals(Method.WIRELESS, recommendedSetupMethod(Method.ROOT, true, false, false))
        assertEquals(Method.WIRELESS, recommendedSetupMethod(Method.SHIZUKU, true, false, false))
    }
}
