package io.github.romanvrable.localskydive.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionSafetyPolicyTest {
    @Test
    fun restrictsPaymentRelatedTapWhenScreenContainsPaymentLabel() {
        assertTrue(
            ActionSafetyPolicy.isRestricted(
                AgentAction.Tap(500, 500),
                listOf("Checkout", "Continue shopping"),
            ),
        )
    }

    @Test
    fun doesNotBlockNavigationWhenScreenHasNoPaymentLabel() {
        assertFalse(
            ActionSafetyPolicy.isRestricted(
                AgentAction.Back,
                listOf("Settings", "Display"),
            ),
        )
    }

    @Test
    fun paymentGuardIsCaseInsensitive() {
        assertTrue(
            ActionSafetyPolicy.isRestricted(
                AgentAction.TypeText("continue"),
                listOf("PAY NOW"),
            ),
        )
    }
}
