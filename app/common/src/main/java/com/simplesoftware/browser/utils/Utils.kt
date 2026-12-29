package com.simplesoftware.browser.utils

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Parcel
import android.widget.Toast
import java.io.File
import java.math.BigInteger
import java.net.InetAddress
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.*
import androidx.core.net.toUri


object Utils {

    /**
     * Shows a (long) toast
     */
    fun showToast(context: Context, msg: String) {
        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
    }

    /**
     * Shows a (long) toast.
     */
    fun showToast(context: Context, resourceId: Int) {
        Toast.makeText(context, context.getString(resourceId), Toast.LENGTH_LONG).show()
    }

    fun D2P(ctx: Context, dp: Float): Float {
        val density = ctx.resources.displayMetrics.density
        return dp * density
    }

    fun hashMD5(bytes: ByteArray): String? {
        try {
            val m = MessageDigest.getInstance("MD5")
            m.update(bytes, 0, bytes.size)
            return BigInteger(1, m.digest()).toString(16)
        } catch (e: NoSuchAlgorithmException) {
            e.printStackTrace()
        }

        return null
    }

    fun isNetworkConnected(context: Context): Boolean {
        val appContext = context.applicationContext ?: context
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun createTempFile(context: Context, fileName: String): File {
        val externalCacheDir = context.externalCacheDir
        val internalCacheDir = context.cacheDir
        val cacheDir: File
        if (externalCacheDir == null && internalCacheDir == null) {
            throw Exception("No cache directory available")
        }
        if (externalCacheDir == null) {
            cacheDir = internalCacheDir
        } else if (internalCacheDir == null) {
            cacheDir = externalCacheDir
        } else {
            cacheDir = if (externalCacheDir.freeSpace > internalCacheDir.freeSpace)
                externalCacheDir
            else
                internalCacheDir
        }
        return File(cacheDir, fileName)
    }

    fun isTV(context: Context): Boolean {
        val appContext = context.applicationContext ?: context
        val uiModeManager = appContext.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
        return uiModeManager.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
    }

    @Volatile
    private var cachedIsFireTV: Boolean? = null

    fun isFireTV(context: Context): Boolean {
        cachedIsFireTV?.let { return it }
        val appContext = context.applicationContext ?: context
        return appContext.packageManager.hasSystemFeature("amazon.hardware.fire_tv").also {
            cachedIsFireTV = it
        }
    }

    fun isInstalledByAPK(context: Context): Boolean {
        val installer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getInstallerPackageName(context.packageName)
        }
        return installer == null || "com.google.android.packageinstaller".equals(installer)
    }

    fun bundleToBytes(bundle: Bundle): ByteArray? {
        val parcel = Parcel.obtain()
        parcel.writeBundle(bundle)
        val bytes = parcel.marshall()
        parcel.recycle()
        return bytes
    }

    fun bytesToBundle(bytes: ByteArray): Bundle? {
        return try {
            val parcel = Parcel.obtain()
            parcel.unmarshall(bytes, 0, bytes.size)
            parcel.setDataPosition(0)
            val bundle = parcel.readBundle(Utils::class.java.classLoader)
            parcel.recycle()
            bundle!!
        } catch (e: Exception) {
            null
        }
    }

    fun isLocalNetworkUrl(urlString: String): Boolean {
        val uri = try { urlString.toUri() } catch (_: Exception) { null } ?: return false
        val rawHost = uri.host ?: return false
        val host = rawHost.trim().trim('[', ']').trimEnd('.').lowercase()
        if (host.isEmpty()) return false
        if (host == "localhost" || host.endsWith(".localhost") || host == "local" || host.endsWith(".local")) {
            return true
        }
        // Non-literal local names on http/https: single-label hosts (http://router/) and the suffixes
        // reserved for local networks. Names are never resolved here (no DNS lookup on the main thread).
        val scheme = uri.scheme?.lowercase()
        if ((scheme == "http" || scheme == "https") && isLocalNetworkHostname(host)) {
            return true
        }
        val cleanIpv6 = host.substringBefore('%')
        val isIpv6 = host.contains(':') && cleanIpv6.isNotEmpty() &&
            cleanIpv6.all { it in '0'..'9' || it in 'a'..'f' || it == ':' || it == '.' }
        val isIpv4 = !host.contains(':') && host.all { it.isDigit() || it == '.' }
        if (!isIpv6 && !isIpv4) return false

        return try {
            val address = if (isIpv4) {
                val parts = host.split('.')
                if (parts.size != 4) return false
                val bytes = ByteArray(4) { i ->
                    val part = parts[i]
                    if (part.isEmpty() || part.length > 3) return false
                    val value = part.toIntOrNull() ?: return false
                    if (value !in 0..255) return false
                    value.toByte()
                }
                InetAddress.getByAddress(bytes)
            } else {
                InetAddress.getByName("[$cleanIpv6]")
            }
            val addrBytes = address.address
            val isUniqueLocalIpv6 = addrBytes.size == 16 && (addrBytes[0].toInt() and 0xFE) == 0xFC
            address.isSiteLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress || isUniqueLocalIpv6
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Whether [host] (already lowercased, without brackets or trailing dot) is a name that only exists on the
     * local network: a single-label name, or a name under [LOCAL_NETWORK_SUFFIXES]. Literal addresses return false.
     */
    private fun isLocalNetworkHostname(host: String): Boolean {
        if (host.contains(':')) return false
        if (!host.contains('.')) return true
        if (host.all { it.isDigit() || it == '.' }) return false
        return LOCAL_NETWORK_SUFFIXES.any { host == it || host.endsWith(".$it") }
    }

    private val LOCAL_NETWORK_SUFFIXES = listOf("lan", "home.arpa", "internal")
}
