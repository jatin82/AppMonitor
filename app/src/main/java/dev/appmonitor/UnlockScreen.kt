package dev.appmonitor

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
internal fun UnlockScreen(onSubmit: suspend (String) -> Boolean) {
    var password by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var rejected by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun submit() {
        if (checking || password.isEmpty()) return
        val entry = password
        password = ""
        checking = true
        rejected = false
        scope.launch {
            rejected = !onSubmit(entry)
            checking = false
        }
    }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.unlock_title), style = MaterialTheme.typography.headlineMedium)
            OutlinedTextField(
                value = password, onValueChange = { password = it; rejected = false },
                label = { Text(stringResource(R.string.password)) }, enabled = !checking, singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                isError = rejected,
                supportingText = if (rejected) ({ Text(stringResource(R.string.incorrect_password)) }) else null,
            )
            Button(onClick = ::submit, enabled = !checking && password.isNotEmpty()) {
                Text(stringResource(if (checking) R.string.unlocking else R.string.unlock))
            }
        }
    }
}
