package co.adityarajput.notifilter.views.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import co.adityarajput.notifilter.R
import co.adityarajput.notifilter.data.models.Action
import co.adityarajput.notifilter.data.models.SmsDeleteMode
import co.adityarajput.notifilter.services.Preferences
import co.adityarajput.notifilter.services.SmsDeleteAccessibility
import co.adityarajput.notifilter.utils.Permission
import co.adityarajput.notifilter.utils.RootSms
import co.adityarajput.notifilter.utils.ShizukuSms
import co.adityarajput.notifilter.utils.request
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

/**
 * NotiFilter SMS: options shown under the "Delete the SMS" action.
 */
@Composable
fun DeleteSmsOptions(action: Action.DELETE_SMS, onChange: (Action.DELETE_SMS) -> Unit) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var rootStatus by remember { mutableIntStateOf(Preferences.rootStatus) }
    var checkingRoot by remember { mutableStateOf(false) }
    var serviceRunning by remember { mutableStateOf(SmsDeleteAccessibility.isRunning) }
    var labels by remember { mutableStateOf(Preferences.smsDeleteLabels) }
    var shizukuStatus by remember { mutableStateOf(ShizukuSms.Status.NOT_RUNNING) }

    fun checkRoot() {
        if (checkingRoot) return
        checkingRoot = true
        coroutineScope.launch {
            rootStatus = withContext(Dispatchers.IO) {
                if (RootSms.checkRoot()) RootSms.STATUS_GRANTED else RootSms.STATUS_UNAVAILABLE
            }
            checkingRoot = false
        }
    }

    // INFO: Detect root once, the first time root mode is shown
    LaunchedEffect(action.mode) {
        if (action.mode == SmsDeleteMode.ROOT && rootStatus == RootSms.STATUS_UNKNOWN) checkRoot()
    }

    // INFO: Ask for Shizuku permission when Shizuku mode is picked, then refresh the status
    // only while this form is visible in Shizuku mode
    LaunchedEffect(action.mode) {
        if (action.mode != SmsDeleteMode.SHIZUKU) return@LaunchedEffect
        if (ShizukuSms.status() == ShizukuSms.Status.NOT_GRANTED) ShizukuSms.requestPermission()
        while (true) {
            shizukuStatus = ShizukuSms.status()
            delay(1000)
        }
    }
    DisposableEffect(Unit) {
        val listener = Shizuku.OnRequestPermissionResultListener { _, _ -> shizukuStatus = ShizukuSms.status() }
        try {
            Shizuku.addRequestPermissionResultListener(listener)
        } catch (_: Throwable) {
        }
        onDispose {
            try {
                Shizuku.removeRequestPermissionResultListener(listener)
            } catch (_: Throwable) {
            }
        }
    }

    // INFO: Refresh the service status only while this form is visible in Accessibility mode
    LaunchedEffect(action.mode) {
        while (action.mode == SmsDeleteMode.ACCESSIBILITY) {
            serviceRunning = SmsDeleteAccessibility.isRunning
            delay(1000)
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = dimensionResource(R.dimen.padding_medium)),
        Arrangement.spacedBy(dimensionResource(R.dimen.padding_small)),
    ) {
        listOf(
            SmsDeleteMode.ACCESSIBILITY to R.string.delete_sms_mode_accessibility_long,
            SmsDeleteMode.SHIZUKU to R.string.delete_sms_mode_shizuku_long,
            SmsDeleteMode.ROOT to R.string.delete_sms_mode_root_long,
        ).forEach { (mode, label) ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .selectable(action.mode == mode) { onChange(Action.DELETE_SMS(mode)) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(
                    action.mode == mode,
                    null,
                    Modifier.padding(horizontal = dimensionResource(R.dimen.padding_small)),
                )
                Text(
                    stringResource(label),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Normal,
                )
            }
        }

        when (action.mode) {
            SmsDeleteMode.ROOT -> {
                when (rootStatus) {
                    RootSms.STATUS_GRANTED -> SupportText(stringResource(R.string.delete_sms_root_granted))
                    RootSms.STATUS_UNAVAILABLE -> ErrorText(R.string.delete_sms_root_unavailable)
                    else -> SupportText(stringResource(R.string.delete_sms_root_unknown))
                }
                Button(
                    { checkRoot() },
                    Modifier.align(Alignment.CenterHorizontally),
                    enabled = !checkingRoot,
                    colors = ButtonDefaults.buttonColors(contentColor = MaterialTheme.colorScheme.onPrimaryContainer),
                ) {
                    Text(
                        stringResource(R.string.delete_sms_check_root),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Normal,
                    )
                }
                SupportText(stringResource(R.string.delete_sms_root_note))
            }

            SmsDeleteMode.SHIZUKU -> {
                when (shizukuStatus) {
                    ShizukuSms.Status.GRANTED -> SupportText(stringResource(R.string.delete_sms_shizuku_granted))
                    ShizukuSms.Status.NOT_RUNNING -> ErrorText(R.string.delete_sms_shizuku_not_running)
                    ShizukuSms.Status.UNSUPPORTED -> ErrorText(R.string.delete_sms_shizuku_unsupported)
                    ShizukuSms.Status.DENIED -> ErrorText(R.string.delete_sms_shizuku_denied)
                    ShizukuSms.Status.NOT_GRANTED -> {
                        ErrorText(R.string.delete_sms_shizuku_not_granted)
                        Button(
                            { ShizukuSms.requestPermission() },
                            Modifier.align(Alignment.CenterHorizontally),
                            colors = ButtonDefaults.buttonColors(contentColor = MaterialTheme.colorScheme.onPrimaryContainer),
                        ) {
                            Text(
                                stringResource(R.string.delete_sms_shizuku_grant),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Normal,
                            )
                        }
                    }
                }
                SupportText(stringResource(R.string.delete_sms_shizuku_note))
                SupportText(stringResource(R.string.delete_sms_root_note))
            }

            SmsDeleteMode.ACCESSIBILITY -> {
                if (serviceRunning) {
                    SupportText(stringResource(R.string.delete_sms_service_enabled))
                } else {
                    ErrorText(R.string.delete_sms_service_disabled)
                    Button(
                        { context.request(Permission.ACCESSIBILITY_SERVICE) },
                        Modifier.align(Alignment.CenterHorizontally),
                        colors = ButtonDefaults.buttonColors(contentColor = MaterialTheme.colorScheme.onPrimaryContainer),
                    ) {
                        Text(
                            stringResource(R.string.enable_service),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Normal,
                        )
                    }
                }
                OutlinedTextField(
                    labels,
                    { value ->
                        labels = value
                        Preferences.smsDeleteLabels = value
                    },
                    Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.delete_sms_labels)) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                        unfocusedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                        disabledContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                    ),
                )
                SupportText(stringResource(R.string.delete_sms_accessibility_note))
            }
        }
    }
}

@Composable
private fun SupportText(text: String) = Text(
    text,
    style = MaterialTheme.typography.labelLarge,
    fontWeight = FontWeight.Normal,
)
