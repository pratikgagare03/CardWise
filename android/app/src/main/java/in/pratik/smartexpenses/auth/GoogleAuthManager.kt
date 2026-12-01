package `in`.pratik.smartexpenses.auth

import android.content.Context
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.Credential
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import `in`.pratik.smartexpenses.BuildConfig
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GoogleAuthManager @Inject constructor() {
    suspend fun signIn(context: Context): GoogleIdTokenCredential {
        // Consent is remembered after the first approval. Prefer the authorized account so
        // returning sign-ins can complete without reopening the chooser/consent activity.
        try {
            return getGoogleCredential(context, authorizedOnly = true)
        } catch (_: NoCredentialException) {
            Log.i(TAG, "No previously authorized Google account; opening the sign-in chooser")
        }

        // First-time consent or accounts that need reauthentication use the explicit button flow.
        val option = GetSignInWithGoogleOption.Builder(configuredWebClientId()).build()
        val response = CredentialManager.create(context).getCredential(
            context = context,
            request = GetCredentialRequest.Builder().addCredentialOption(option).build(),
        )
        return parseGoogleCredential(response.credential)
    }

    suspend fun freshIdToken(context: Context): String =
        getGoogleCredential(context, authorizedOnly = true).idToken

    suspend fun clearCredentialState(context: Context) {
        CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest())
    }

    private suspend fun getGoogleCredential(context: Context, authorizedOnly: Boolean): GoogleIdTokenCredential {
        val webClientId = configuredWebClientId()
        val option = GetGoogleIdOption.Builder()
            .setFilterByAuthorizedAccounts(authorizedOnly)
            .setServerClientId(webClientId)
            .setAutoSelectEnabled(authorizedOnly)
            .build()
        val response = CredentialManager.create(context).getCredential(
            context = context,
            request = GetCredentialRequest.Builder().addCredentialOption(option).build(),
        )
        return parseGoogleCredential(response.credential)
    }

    private fun configuredWebClientId(): String {
        val webClientId = BuildConfig.GOOGLE_WEB_CLIENT_ID.trim()
        val suffixValid = webClientId.endsWith(".apps.googleusercontent.com")
        Log.i(TAG, "OAuth client configuration check: present=${webClientId.isNotEmpty()}, length=${webClientId.length}, expectedSuffix=$suffixValid")
        require(suffixValid) {
            "Add the Web OAuth client ID to GOOGLE_WEB_CLIENT_ID before signing in."
        }
        return webClientId
    }

    private fun parseGoogleCredential(raw: Credential): GoogleIdTokenCredential {
        val credential = raw as? CustomCredential
            ?: throw IllegalStateException("Google returned an unsupported sign-in credential.")
        require(credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            "Google returned an unsupported sign-in credential."
        }
        return GoogleIdTokenCredential.createFrom(credential.data)
    }

    companion object { private const val TAG = "GoogleAuthManager" }
}
