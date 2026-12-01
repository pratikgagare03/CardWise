package `in`.pratik.smartexpenses.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthApiClientTest {
    @Test fun validationRequestPlacesIdTokenInJsonBody() {
        val body = AuthApiClient.validationBody("short-lived-token")
        assertEquals("short-lived-token", body.getString("idToken"))
        assertTrue(body.getBoolean("validateOnly"))
    }

    @Test fun syncRequestIncludesCursorAndIdTokenInJsonBody() {
        val body = AuthApiClient.feedBody("short-lived-token", 100L)
        assertEquals("short-lived-token", body.getString("idToken"))
        assertEquals(100L, body.getLong("after"))
        assertEquals(2, body.length())
    }

    @Test fun appsScriptJson401IsHandledEvenWhenHttpStatusIs200() {
        val error = runCatching {
            AuthApiClient.parseResponse(200, """{"error":"authentication_failed","statusCode":401}""")
        }.exceptionOrNull() as BackendException
        assertEquals(401, error.status)
    }

    @Test fun appsScriptJson403IdentifiesUnauthorizedAccount() {
        val error = runCatching {
            AuthApiClient.parseResponse(200, """{"error":"authentication_failed","statusCode":403}""")
        }.exceptionOrNull() as BackendException
        assertEquals(403, error.status)
    }

    @Test fun successfulEmptyFeedIsAccepted() {
        val response = AuthApiClient.parseResponse(200, """{"rows":[]}""")
        assertEquals(0, response.getJSONArray("rows").length())
    }
}
