package net.helcel.cowspent.util

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.helcel.cowspent.R
import java.net.Inet6Address
import java.net.InetAddress

/** Handles the Android 17 permission for servers that resolve to the local network. */
class LocalNetworkPermissionHelper(private val activity: AppCompatActivity) {
    private var onAllowed: (() -> Unit)? = null
    private var requestInProgress = false

    private val permissionLauncher = activity.registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        requestInProgress = false
        onAllowed?.takeIf { granted }?.invoke()
        onAllowed = null
        if (!granted) showDeniedMessage()
    }

    fun runWithAccess(serverUrls: Collection<String>, action: () -> Unit) {
        if (Build.VERSION.SDK_INT < ANDROID_17 || hasPermission()) {
            action()
            return
        }

        activity.lifecycleScope.launch {
            val isLocalServer = withContext(Dispatchers.IO) {
                serverUrls.any(::resolvesToLocalNetwork)
            }
            if (!isLocalServer || hasPermission()) {
                action()
            } else if (!requestInProgress) {
                onAllowed = action
                requestInProgress = true
                if (activity.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_LOCAL_NETWORK)) {
                    AlertDialog.Builder(activity)
                        .setTitle(R.string.local_network_permission_title)
                        .setMessage(R.string.local_network_permission_rationale)
                        .setPositiveButton(R.string.local_network_permission_continue) { _, _ ->
                            permissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                        }
                        .setNegativeButton(android.R.string.cancel) { _, _ -> cancelRequest() }
                        .setOnCancelListener { cancelRequest() }
                        .show()
                } else {
                    permissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                }
            }
        }
    }

    private fun cancelRequest() {
        requestInProgress = false
        onAllowed = null
        showDeniedMessage()
    }

    private fun hasPermission() = ContextCompat.checkSelfPermission(
        activity,
        Manifest.permission.ACCESS_LOCAL_NETWORK
    ) == PackageManager.PERMISSION_GRANTED

    private fun resolvesToLocalNetwork(url: String): Boolean {
        val host = Uri.parse(url).host?.trim('[', ']')?.lowercase() ?: return false
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local") ||
            host.endsWith(".lan") || host.endsWith(".home") || host.endsWith(".internal")
        ) return true

        return try {
            InetAddress.getAllByName(host).any { address ->
                address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
                    address.isSiteLocalAddress || (address is Inet6Address && (address.address[0].toInt() and 0xfe) == 0xfc)
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun showDeniedMessage() = Toast.makeText(
        activity,
        R.string.local_network_permission_denied,
        Toast.LENGTH_LONG
    ).show()

    private companion object {
        const val ANDROID_17 = 37
    }
}
