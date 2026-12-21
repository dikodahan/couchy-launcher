package com.conreo.couchytv.data

import android.content.Context
import android.net.ConnectivityManager
import android.provider.Settings
import com.conreo.couchytv.R
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext

internal object EncryptedDns {
    const val MODE = "private_dns_mode"
    const val PROVIDER = "private_dns_specifier"
    private const val HOSTNAME = "one.one.one.one"
    private const val TLS_PORT = 853
    private val resolverAddresses = listOf("1.1.1.1", "2606:4700:4700::1111", "1.0.0.1", "2606:4700:4700::1001")

    private data class State(val mode: String?, val provider: String?) {
        val cloudflareEnabled: Boolean
            get() = mode == "hostname" && provider.equals(HOSTNAME, ignoreCase = true)
    }

    private fun read(context: Context) = State(
        Settings.Global.getString(context.contentResolver, MODE),
        Settings.Global.getString(context.contentResolver, PROVIDER),
    )

    fun isEnabled(context: Context): Boolean = read(context).cloudflareEnabled

    /** Returns a message resource on failure. The device, rather than a launcher preference, owns the setting. */
    suspend fun setEnabled(context: Context, enabled: Boolean): Int? = withContext(Dispatchers.IO) {
        if (!LocalAdb.isNetworkDebuggingAvailable()) return@withContext R.string.adb_enable_required
        if (enabled && !canReachResolver(context)) return@withContext R.string.encrypted_dns_unreachable

        val previous = read(context)
        val adb = LocalAdb(context)
        val commands = if (enabled) {
            listOf(write(PROVIDER, HOSTNAME), write(MODE, "hostname"))
        } else {
            listOf(write(MODE, "off"))
        }
        var applied = false
        var rollbackFailed = false
        val error = try {
            val results = adb.shellSequence(commands)
            val current = read(context)
            applied = results.size == commands.size && results.all { it.exitCode == 0 } &&
                if (enabled) current.cloudflareEnabled else current.mode == "off"
            if (applied) null else R.string.encrypted_dns_failed
        } catch (_: TimeoutCancellationException) {
            R.string.home_connection_timeout
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: SocketTimeoutException) {
            R.string.home_connection_timeout
        } catch (_: ConnectException) {
            R.string.adb_enable_required
        } catch (_: IOException) {
            R.string.encrypted_dns_failed
        } finally {
            if (!applied && read(context) != previous) withContext(NonCancellable) {
                rollbackFailed = runCatching {
                    adb.shellSequence(listOf(write(PROVIDER, previous.provider), write(MODE, previous.mode)))
                    read(context) != previous
                }.getOrDefault(true)
            }
        }
        if (rollbackFailed) R.string.encrypted_dns_restore_failed else error
    }

    // Check the authenticated DoT endpoint before switching Android to strict mode.
    private fun canReachResolver(context: Context): Boolean {
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivity.activeNetwork ?: return false
        val tlsFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
        return resolverAddresses.any { address ->
            try {
                network.socketFactory.createSocket().use { connection ->
                    connection.connect(InetSocketAddress(address, TLS_PORT), 2_000)
                    (tlsFactory.createSocket(connection, HOSTNAME, TLS_PORT, true) as SSLSocket).use { tls ->
                        tls.soTimeout = 2_500
                        tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                        tls.startHandshake()
                    }
                }
                connectivity.activeNetwork == network
            } catch (_: IOException) {
                false
            }
        }
    }

    private fun write(key: String, value: String?): String = if (value == null) {
        "settings delete global $key"
    } else {
        "settings put global $key '${value.replace("'", "'\\''")}'"
    }
}
