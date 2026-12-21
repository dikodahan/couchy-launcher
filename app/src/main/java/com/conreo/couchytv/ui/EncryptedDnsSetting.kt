package com.conreo.couchytv.ui

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.conreo.couchytv.Actions
import com.conreo.couchytv.R
import com.conreo.couchytv.data.EncryptedDns
import kotlinx.coroutines.launch

@Composable
internal fun EncryptedDnsSetting() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by remember(context) { mutableStateOf(EncryptedDns.isEnabled(context)) }
    var applying by remember { mutableStateOf(false) }
    DisposableEffect(context) {
        val resolver = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                enabled = EncryptedDns.isEnabled(context)
            }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(EncryptedDns.MODE), false, observer)
        resolver.registerContentObserver(Settings.Global.getUriFor(EncryptedDns.PROVIDER), false, observer)
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    SettingsItem(
        onClick = {
            if (!applying) {
                applying = true
                scope.launch {
                    try {
                        val error = EncryptedDns.setEnabled(context, !EncryptedDns.isEnabled(context))
                        if (error != null) Actions.toast(context, context.getString(error))
                    } finally {
                        enabled = EncryptedDns.isEnabled(context)
                        applying = false
                    }
                }
            }
        },
        headlineContent = {
            Text(stringResource(if (enabled) R.string.encrypted_dns_disable else R.string.encrypted_dns_enable))
        },
        supportingContent = {
            Text(stringResource(if (applying) R.string.encrypted_dns_applying else R.string.encrypted_dns_description))
        },
        leadingContent = {
            Icon(if (enabled) AppIcons.Lock else AppIcons.LockOpen, contentDescription = null)
        },
    )
}
