package `in`.pratik.smartexpenses.auth

sealed interface AuthState {
    data object SignedOut : AuthState
    data object SigningIn : AuthState
    data class SignedIn(val email: String) : AuthState
    data class Error(val message: String) : AuthState
}
