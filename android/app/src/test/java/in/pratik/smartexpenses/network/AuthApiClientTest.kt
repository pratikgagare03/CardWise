package `in`.pratik.smartexpenses.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.json.JSONObject
import org.junit.Test

class AuthApiClientTest {
    @Test fun validationRequestPlacesIdTokenInJsonBody() {
        val body = AuthApiClient.validationBody("short-lived-token")
        assertEquals("short-lived-token", body.getString("idToken"))
        assertTrue(body.getBoolean("validateOnly"))
    }

    @Test fun createSessionRequestIncludesIdTokenAndCreateFlag() {
        val body = AuthApiClient.createSessionBody("short-lived-token")
        assertEquals("short-lived-token", body.getString("idToken"))
        assertTrue(body.getBoolean("createSession"))
    }

    @Test fun authorizedSessionResponseRequiresEmailAndSessionToken() {
        val session = AuthApiClient.parseAuthorizedSession(
            JSONObject("""{"email":"user@example.com","sessionToken":"device-session-token"}"""),
        )
        assertEquals("user@example.com", session.email)
        assertEquals("device-session-token", session.sessionToken)
    }

    @Test fun authorizedSessionResponseRejectsMissingToken() {
        val error = runCatching {
            AuthApiClient.parseAuthorizedSession(JSONObject("""{"email":"user@example.com"}"""))
        }.exceptionOrNull() as BackendException
        assertEquals(500, error.status)
    }

    @Test fun syncRequestIncludesCursorAndSessionTokenInJsonBody() {
        val body = AuthApiClient.feedBody("device-session-token", 100L)
        assertEquals("device-session-token", body.getString("sessionToken"))
        assertEquals(100L, body.getLong("after"))
        assertEquals(2, body.length())
    }

    @Test fun revokeRequestIncludesOnlyTheSessionTokenAndAction() {
        val body = AuthApiClient.revokeSessionBody("device-session-token")
        assertEquals("device-session-token", body.getString("sessionToken"))
        assertTrue(body.getBoolean("revokeSession"))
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
