package app.redrive.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.rounded.Code
import app.redrive.BuildConfig
import app.redrive.storage.GitHubAuth
import app.redrive.storage.SecureStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private sealed interface Step {
    data object Idle : Step
    data class Code(val dc: GitHubAuth.DeviceCode) : Step
    data class Install(val token: String) : Step
    data class Pick(val token: String, val repos: List<GitHubAuth.Repo>) : Step
    data class Failed(val msg: String) : Step
}

@Composable
fun SetupScreen(store: SecureStore, onBack: () -> Unit, onConnected: (owner: String, repo: String, branch: String, token: String) -> Unit) {
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var step by remember {
        mutableStateOf<Step>(
            // Coming back from the browser can recreate the app: pick the pending login up again.
            GitHubAuth.pending(store)?.let { Step.Code(it) }
                ?: store.get("gh_token_pending")?.let { Step.Install(it) }
                ?: Step.Idle,
        )
    }
    var manual by remember { mutableStateOf(false) }
    // The user's own GitHub App Client ID (public identifier, not a secret); build-time value is only a developer default.
    var clientIdInput by remember { mutableStateOf(store.get("gh_client_id") ?: BuildConfig.GITHUB_CLIENT_ID) }
    val clientId = clientIdInput.trim()

    (step as? Step.Code)?.let { code ->
        LaunchedEffect(code.dc) {
            step = try {
                val token = GitHubAuth.poll(clientId, code.dc)
                // One tap: use (or create) "<you>-Konula" so there is nothing to pick.
                GitHubAuth.clearPending(store)
                val repo = GitHubAuth.ensureDriveRepo(token)
                if (repo != null) {
                    store.remove("gh_token_pending")
                    onConnected(repo.owner, repo.name, repo.branch, token)
                    return@LaunchedEffect
                }
                val repos = GitHubAuth.repos(token)
                if (repos.isEmpty()) {
                    store.put("gh_token_pending", token)
                    Step.Install(token)
                } else { store.remove("gh_token_pending"); Step.Pick(token, repos) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Step.Failed(e.message ?: "Login failed")
            }
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        HeroIcon(androidx.compose.material.icons.Icons.Rounded.Code, MaterialTheme.colorScheme.onSurface, 72.dp)
        Text("Connect GitHub", style = MaterialTheme.typography.headlineSmall)

        when (val s = step) {
            Step.Idle, is Step.Failed -> {
                if (s is Step.Failed) Text(s.msg, color = MaterialTheme.colorScheme.error)
                val builtIn = BuildConfig.GITHUB_CLIENT_ID.isNotBlank() && store.get("gh_client_id").isNullOrBlank()
                if (builtIn) {
                    Text("Keeps your small files and the search index in a private repo of yours. Log in and Konula makes a private repo called <your-name>-Konula for you.")
                } else {
                    Text("Create your own GitHub App (Device Flow on, token expiry off, permission Contents: read & write), install it on your private repo, then paste its Client ID.")
                    TextButton({
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/settings/apps/new")))
                    }) { Text("Open GitHub App settings") }
                    OutlinedTextField(
                        clientIdInput, { clientIdInput = it }, label = { Text("GitHub App Client ID") },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                    )
                }
                Button({
                    if (!builtIn) store.put("gh_client_id", clientId)
                    scope.launch {
                        step = try {
                            val dc = GitHubAuth.start(clientId)
                            GitHubAuth.savePending(store, dc)
                            clipboard.setText(AnnotatedString(dc.userCode))
                            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(dc.verificationUri)))
                            Step.Code(dc)
                        } catch (e: Exception) {
                            Step.Failed(e.message ?: "Could not start login")
                        }
                    }
                }, enabled = clientId.isNotBlank()) { Text("Login with GitHub") }
                if (builtIn && BuildConfig.GITHUB_APP_SLUG.isNotBlank()) {
                    TextButton({
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/apps/${BuildConfig.GITHUB_APP_SLUG}/installations/new")))
                    }) { Text("Choose which repository Konula can use") }
                }
            }
            is Step.Install -> {
                Text("You're logged in. One more step: allow Konula on GitHub for your repository (choose “All repositories” and Konula makes <your-name>-Konula for you, or pick one private repo).")
                Button({
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/apps/${BuildConfig.GITHUB_APP_SLUG}/installations/new")))
                }) { Text("Open GitHub to allow a repository") }
                Button({
                    scope.launch {
                        step = try {
                            val repo = GitHubAuth.ensureDriveRepo(s.token)
                            if (repo != null) {
                                store.remove("gh_token_pending")
                                onConnected(repo.owner, repo.name, repo.branch, s.token)
                                s
                            } else {
                                val repos = GitHubAuth.repos(s.token)
                                if (repos.isEmpty()) Step.Failed("Konula isn't allowed on any repository yet. Open GitHub, allow one, then tap Continue.")
                                else { store.remove("gh_token_pending"); Step.Pick(s.token, repos) }
                            }
                        } catch (e: Exception) { Step.Failed(e.message ?: "Could not reach GitHub") }
                    }
                }) { Text("I've allowed it, continue") }
                TextButton({ store.remove("gh_token_pending"); step = Step.Idle }) { Text("Start over") }
            }
            is Step.Code -> {
                Text("Enter this code on GitHub (already copied):")
                Text(s.dc.userCode, style = MaterialTheme.typography.displaySmall)
                Text("Waiting for approval…")
                TextButton({ GitHubAuth.clearPending(store); step = Step.Idle }) { Text("Cancel") }
            }
            is Step.Pick -> {
                Text("Choose the repository to use as your drive:")
                s.repos.forEach { r ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onConnected(r.owner, r.name, r.branch, s.token) }
                            .padding(vertical = 12.dp),
                    ) { Text("${r.owner}/${r.name}" + if (r.isPrivate) "  🔒" else "") }
                }
            }
        }

        TextButton({ manual = !manual }) { Text(if (manual) "Hide access token option" else "Use an access token instead") }
        if (manual) ManualTokenForm(onConnected)
        TextButton(onBack) { Text("Back") }
    }
}

/** Fallback: fine-grained token limited to one private repo with Contents: read & write. */
@Composable
private fun ManualTokenForm(onConnected: (String, String, String, String) -> Unit) {
    var owner by remember { mutableStateOf("") }
    var repo by remember { mutableStateOf("") }
    var branch by remember { mutableStateOf("main") }
    var token by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(owner, { owner = it }, label = { Text("Owner") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(repo, { repo = it }, label = { Text("Repository") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(branch, { branch = it }, label = { Text("Branch") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(
            token, { token = it }, label = { Text("Access token") },
            modifier = Modifier.fillMaxWidth(), singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
        )
        Button(
            onClick = { onConnected(owner.trim(), repo.trim(), branch.trim().ifEmpty { "main" }, token.trim()) },
            enabled = owner.isNotBlank() && repo.isNotBlank() && token.isNotBlank(),
        ) { Text("Save & connect") }
    }
}
