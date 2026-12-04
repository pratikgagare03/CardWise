package `in`.pratik.smartexpenses.auth

import android.content.Context
import android.util.Log
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import dagger.hilt.android.qualifiers.ApplicationContext
import `in`.pratik.smartexpenses.data.ConfigStore
import `in`.pratik.smartexpenses.network.AuthApiClient
import `in`.pratik.smartexpenses.network.BackendException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AuthRepository @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val authManager: GoogleAuthManager,
    private val configStore: ConfigStore,
    private val api: AuthApiClient,
    private val sessionStore: EmailSyncSessionStore,
) {
    private val preferences = appContext.getSharedPreferences("google_auth_state", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow<AuthState>(
        preferences.getString(KEY_EMAIL, null)?.let(AuthState::SignedIn) ?: AuthState.SignedOut,
    )
    val state: StateFlow<AuthState> = _state.asStateFlow()

    suspend fun signIn(context: Context, endpoint: String) {
        _state.value = AuthState.SigningIn
        try {
            require(endpoint.startsWith("https://")) { "Enter the HTTPS Apps Script web app URL first." }
            configStore.updateConfig { it.copy(emailSyncUrl = endpoint.trim()) }
            val token = authManager.signIn(context).idToken
            val session = withContext(Dispatchers.IO) {
                api.createSession(endpoint.trim(), token)
            }
            sessionStore.save(endpoint.trim(), session.sessionToken)
            preferences.edit().putString(KEY_EMAIL, session.email).apply()
            _state.value = AuthState.SignedIn(session.email)
        } catch (e: Exception) {
            if (e is GetCredentialException) {
                val safeReason = e.message.orEmpty()
                    .replace(Regex("[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}", RegexOption.IGNORE_CASE), "<email>")
                    .replace(Regex("[0-9]+-[A-Za-z0-9_-]+\\.apps\\.googleusercontent\\.com"), "<oauth-client-id>")
                    .replace(Regex("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+"), "<token>")
                    .take(180)
                Log.w(TAG, "Credential Manager sign-in failed: ${e.javaClass.simpleName}; reason=$safeReason")
            }
            val message = when (e) {
                is BackendException -> e.message ?: "Sign-in was rejected."
                is NoCredentialException -> "Google did not return an account. Check that your Google account is active on this phone, then retry."
                is GetCredentialCancellationException -> "Google did not authorize this app. Check the Android OAuth client package and SHA-1, and add this account as a test user if OAuth consent is in Testing mode."
                is GetCredentialException -> "Google sign-in could not complete. Check the Android OAuth client configuration and try again."
                else -> e.message?.takeIf { it.isNotBlank() } ?: "Could not sign in. Check your network and try again."
            }
            _state.value = AuthState.Error(message)
            throw e
        }
    }

    suspend fun ensureSyncSession(context: Context, endpoint: String) {
        val configuredEndpoint = endpoint.trim()
        require(configuredEndpoint.startsWith("https://")) { "Enter the HTTPS Apps Script web app URL first." }
        sessionStore.read()
            ?.takeIf { it.endpoint == configuredEndpoint }
            ?.let { return }

        val idToken = authManager.signIn(context).idToken
        val session = withContext(Dispatchers.IO) {
            api.createSession(configuredEndpoint, idToken)
        }
        sessionStore.save(configuredEndpoint, session.sessionToken)
        preferences.edit().putString(KEY_EMAIL, session.email).apply()
        _state.value = AuthState.SignedIn(session.email)
    }

    fun sessionTokenFor(endpoint: String): String? =
        sessionStore.read()?.takeIf { it.endpoint == endpoint }?.token

    suspend fun signOut(context: Context) {
        val session = runCatching { sessionStore.read() }.getOrNull()
        if (session != null) {
            runCatching {
                withContext(Dispatchers.IO) { api.revokeSession(session.endpoint, session.token) }
            }.onFailure { error ->
                Log.w(TAG, "Remote Gmail session revocation failed (${error.javaClass.simpleName})")
            }
        }
        runCatching { authManager.clearCredentialState(context) }
        sessionStore.clear()
        clearLocalSession()
    }

    suspend fun invalidateSession() {
        sessionStore.clear()
        clearLocalSession()
    }

    private fun clearLocalSession() {
        preferences.edit().remove(KEY_EMAIL).apply()
        _state.value = AuthState.SignedOut
    }

    suspend fun syncEndpoint(): String = configStore.config().emailSyncUrl.trim()

    companion object {
        private const val KEY_EMAIL = "verified_email"
        private const val TAG = "AuthRepository"
    }
}
