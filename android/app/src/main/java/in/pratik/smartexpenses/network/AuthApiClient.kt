package `in`.pratik.smartexpenses.network

import org.json.JSONArray
import org.json.JSONObject
import android.util.Log
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

data class FeedResponse(val rows: JSONArray, val authenticatedEmail: String? = null)
data class AuthorizedEmailSession(val email: String, val sessionToken: String)

class BackendException(val status: Int, message: String) : Exception(message)

@Singleton
class AuthApiClient @Inject constructor() {
    fun validate(endpoint: String, idToken: String): String {
        val response = post(endpoint, validationBody(idToken))
        return response.optString("email").takeIf { it.isNotBlank() }
            ?: throw BackendException(500, "The server did not confirm the signed-in account.")
    }

    fun createSession(endpoint: String, idToken: String): AuthorizedEmailSession {
        return parseAuthorizedSession(post(endpoint, createSessionBody(idToken)))
    }

    fun revokeSession(endpoint: String, sessionToken: String) {
        val response = post(endpoint, revokeSessionBody(sessionToken))
        if (!response.optBoolean("ok")) {
            throw BackendException(500, "The server did not revoke the Gmail sync session.")
        }
    }

    fun fetch(endpoint: String, sessionToken: String, after: Long): FeedResponse {
        val response = post(endpoint, feedBody(sessionToken, after))
        val rows = response.optJSONArray("rows")
            ?: throw BackendException(500, "The server response did not contain transaction rows.")
        return FeedResponse(rows)
    }

    private fun post(endpoint: String, body: JSONObject): JSONObject {
        val parsedEndpoint = URL(endpoint)
        require(parsedEndpoint.protocol == "https" && parsedEndpoint.host.equals("script.google.com", ignoreCase = true)) {
            "Use the HTTPS URL from your Google Apps Script web app deployment."
        }
        val connection = parsedEndpoint.openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 20_000
            connection.readTimeout = 25_000
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = true
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept", "application/json")
            connection.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(body.toString()) }

            val httpCode = connection.responseCode
            val stream = if (httpCode in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val parsed = runCatching { JSONObject(text) }.getOrNull()
            Log.i(TAG, "Apps Script response: http=$httpCode app=${parsed?.optInt("statusCode", httpCode)} error=${parsed?.optString("error")?.take(40) ?: "non-json"} contentType=${connection.contentType?.substringBefore(';') ?: "unknown"}")
            return parseResponse(httpCode, text)
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val TAG = "AuthApiClient"

        internal fun validationBody(idToken: String): JSONObject =
            JSONObject().put("idToken", idToken).put("validateOnly", true)

        internal fun createSessionBody(idToken: String): JSONObject =
            JSONObject().put("idToken", idToken).put("createSession", true)

        internal fun parseAuthorizedSession(response: JSONObject): AuthorizedEmailSession {
            val email = response.optString("email").takeIf { it.isNotBlank() }
                ?: throw BackendException(500, "The server did not confirm the signed-in account.")
            val sessionToken = response.optString("sessionToken").takeIf { it.isNotBlank() }
                ?: throw BackendException(500, "The server did not create a Gmail sync session.")
            return AuthorizedEmailSession(email, sessionToken)
        }

        internal fun revokeSessionBody(sessionToken: String): JSONObject =
            JSONObject().put("sessionToken", sessionToken).put("revokeSession", true)

        internal fun feedBody(sessionToken: String, after: Long): JSONObject =
            JSONObject().put("sessionToken", sessionToken).put("after", after)

        internal fun parseResponse(httpCode: Int, text: String): JSONObject {
            val json = runCatching { JSONObject(text) }.getOrElse {
                throw BackendException(httpCode.takeIf { it !in 200..299 } ?: 500, "The server returned an unreadable response.")
            }
            val appCode = json.optInt("statusCode", httpCode)
            if (httpCode !in 200..299 || json.has("error")) {
                val message = when (appCode) {
                    400 -> "The sync request was invalid."
                    401 -> "Google sign-in expired. Sign in again."
                    403 -> "This Google account is not allowed to access the transaction feed."
                    500 -> "Apps Script failed internally. Check the latest execution in Apps Script for the error."
                    503 -> "Apps Script could not reach Google to verify sign-in. Reauthorize the script's external request permission, then deploy a new version."
                    else -> "The transaction server is unavailable. Try again later."
                }
                throw BackendException(appCode, message)
            }
            return json
        }
    }
}
