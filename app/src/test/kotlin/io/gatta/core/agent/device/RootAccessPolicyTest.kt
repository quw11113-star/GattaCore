package io.gatta.core.agent.device

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RootAccessPolicyTest {
    @Test fun firstDetectionRequestsAndExistingAuthorizationIsRechecked() {
        assertTrue(shouldRequestRoot(explicit = false, attempted = false, wasGranted = false))
        assertTrue(shouldRequestRoot(explicit = false, attempted = true, wasGranted = true))
    }

    @Test fun denialStaysQuietUntilUserRequestsAgain() {
        assertFalse(shouldRequestRoot(explicit = false, attempted = true, wasGranted = false))
        assertTrue(shouldRequestRoot(explicit = true, attempted = true, wasGranted = false))
    }

    /**
     * 缺陷 1 的回归护栏。
     *
     * 旧版 shouldRequestRoot 没有时间维度：用户拒一次之后 attempted=true、wasGranted=false，
     * 函数恒为 false，refresh() 直接 return，状态永久停在 DENIED。
     * 面具事后把授权放回来也救不回来，只有手点「重新探测」或重启进程才恢复。
     *
     * 加了 cooledDown 之后，冷却期满就必须允许再探一次。
     */
    @Test fun cooldownAllowsRetryAfterRejection() {
        assertTrue(
            shouldRequestRoot(
                explicit = false,
                attempted = true,
                wasGranted = false,
                cooledDown = true,
            )
        )
        assertFalse(
            shouldRequestRoot(
                explicit = false,
                attempted = true,
                wasGranted = false,
                cooledDown = false,
            )
        )
    }

    /** 冷却不该越过显式请求，也不该让还没拒绝过的设备白等。 */
    @Test fun cooldownDoesNotBlockExplicitOrFirstProbe() {
        assertTrue(
            shouldRequestRoot(
                explicit = true,
                attempted = true,
                wasGranted = false,
                cooledDown = false,
            )
        )
        assertTrue(
            shouldRequestRoot(
                explicit = false,
                attempted = false,
                wasGranted = false,
                cooledDown = false,
            )
        )
        assertTrue(
            shouldRequestRoot(
                explicit = false,
                attempted = true,
                wasGranted = true,
                cooledDown = false,
            )
        )
    }

    @Test fun availabilityDoesNotGrantRootWhileWaiting() {
        assertFalse(RootAccessState(suPresent = true, isChecking = true).isGranted)
        assertFalse(RootAccessState(RootAccessStatus.TIMED_OUT, suPresent = true).isGranted)
        assertTrue(RootAccessState(RootAccessStatus.GRANTED, suPresent = true).isGranted)
    }
}
