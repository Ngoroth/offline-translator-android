package io.github.ngoroth.offlinetranslator.runtime

import android.net.ConnectivityManager

internal inline fun ConnectivityManager.requireNoNetworks(failure: () -> Throwable) {
    // An initially empty callback stream cannot prove that there are no networks.
    val networks = @Suppress("DEPRECATION") allNetworks
    if (networks.isNotEmpty()) throw failure()
}
