package `in`.pratik.smartexpenses.ui

import `in`.pratik.smartexpenses.auth.AuthState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
fun SignInScreen(
    authState: AuthState,
    savedEndpoint: String,
    onSignIn: (String) -> Unit,
) {
    var endpoint by remember(savedEndpoint) { mutableStateOf(savedEndpoint) }
    val loading = authState is AuthState.SigningIn

    CyberBackdrop {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            SectionCard(accentColor = NeonCyan, modifier = Modifier.fillMaxWidth()) {
                Text("Smart Expenses", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("Sign in with your Google account to securely access your transaction data.", color = TextMuted)
                OutlinedTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it.trim() },
                    label = { Text("Apps Script web app URL") },
                    placeholder = { Text("https://script.google.com/macros/s/…/exec") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (authState is AuthState.Error) {
                    Text(authState.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Button(
                    onClick = { onSignIn(endpoint) },
                    enabled = !loading && endpoint.startsWith("https://"),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                ) {
                    if (loading) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("Signing in…")
                    } else {
                        Text("Continue with Google", fontWeight = FontWeight.SemiBold)
                    }
                }
                Text(
                    "The app verifies your account with the server. Google ID tokens are not saved on this device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMuted,
                )
            }
        }
    }
}
