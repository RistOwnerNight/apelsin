package ru.mesh.expressive.data.remote

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OAuthAndCdzParserTest {

    @Test
    fun isRedirectStateMismatchAllowsMissingReturnedStateForRegionalFgisFlow() {
        assertFalse(
            OAuthManager.isRedirectStateMismatch(
                savedState = "uuid-123",
                returnedState = null
            )
        )
        assertFalse(
            OAuthManager.isRedirectStateMismatch(
                savedState = "uuid-123",
                returnedState = "uuid-123"
            )
        )
        assertTrue(
            OAuthManager.isRedirectStateMismatch(
                savedState = "uuid-123",
                returnedState = "wrong"
            )
        )
    }
}
