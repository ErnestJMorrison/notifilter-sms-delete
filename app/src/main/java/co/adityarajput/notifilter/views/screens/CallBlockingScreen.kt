package co.adityarajput.notifilter.views.screens

import android.app.role.RoleManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import co.adityarajput.notifilter.R
import co.adityarajput.notifilter.utils.CallBlock
import co.adityarajput.notifilter.views.components.AppBar

/** NotiFilter SMS: master switch + list of number prefixes whose incoming calls are rejected. */
@Composable
fun CallBlockingScreen(goBack: () -> Unit = {}) {
    val context = LocalContext.current
    val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
    val roleManager = remember {
        if (supported) context.getSystemService(RoleManager::class.java) else null
    }

    fun roleAvailable() = supported && roleManager?.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) == true
    fun roleHeld() = supported && roleManager?.isRoleHeld(RoleManager.ROLE_CALL_SCREENING) == true

    var held by remember { mutableStateOf(roleHeld()) }
    var enabled by remember { mutableStateOf(CallBlock.isEnabled(context)) }
    val prefixes = remember { mutableStateListOf(*CallBlock.prefixes(context).toTypedArray()) }
    var input by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    val count = remember { CallBlock.blockedCount(context) }

    val roleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { held = roleHeld() }

    fun add() {
        val p = CallBlock.normalize(input)
        if (!CallBlock.isValidPrefix(p)) {
            invalid = true
            return
        }
        if (p !in prefixes) {
            prefixes.add(p)
            CallBlock.setPrefixes(context, prefixes.toList())
        }
        input = ""
        invalid = false
    }

    Scaffold(
        topBar = { AppBar(stringResource(R.string.call_blocking), true, goBack) },
    ) { paddingValues ->
        val pad = dimensionResource(R.dimen.padding_medium)
        Column(
            Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(pad),
            Arrangement.spacedBy(pad),
        ) {
            if (!supported) {
                Text(stringResource(R.string.call_blocking_unavailable))
                return@Column
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.call_blocking_switch),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                )
                Switch(enabled, {
                    enabled = it
                    CallBlock.setEnabled(context, it)
                })
            }
            Text(
                stringResource(R.string.call_blocking_explain),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                stringResource(
                    when {
                        held -> R.string.call_blocking_role_held
                        roleAvailable() -> R.string.call_blocking_role_missing
                        else -> R.string.call_blocking_role_unavailable
                    },
                ),
                color = if (held) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            if (!held && roleAvailable()) {
                Button({
                    roleManager?.let {
                        roleLauncher.launch(it.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING))
                    }
                }) { Text(stringResource(R.string.call_blocking_role_request)) }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    input,
                    {
                        input = it
                        invalid = false
                    },
                    Modifier.weight(1f),
                    placeholder = { Text(stringResource(R.string.call_blocking_prefix_hint)) },
                    singleLine = true,
                    isError = invalid,
                    supportingText = {
                        if (invalid) Text(stringResource(R.string.call_blocking_invalid))
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Phone,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { add() }),
                )
                TextButton(::add) { Text(stringResource(R.string.call_blocking_add)) }
            }
            if (prefixes.isEmpty()) {
                Text(
                    stringResource(R.string.call_blocking_empty),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            LazyColumn(Modifier.weight(1f)) {
                items(prefixes.toList(), key = { it }) { p ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(p, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        IconButton({
                            prefixes.remove(p)
                            CallBlock.setPrefixes(context, prefixes.toList())
                        }) {
                            Icon(
                                painterResource(R.drawable.delete),
                                stringResource(R.string.call_blocking_remove),
                            )
                        }
                    }
                }
            }
            if (count > 0) {
                Text(
                    stringResource(R.string.call_blocking_count, count),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
