package com.zomdroid;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

/** Small connectivity helper for the "unmetered/Wi-Fi only downloads" preference. */
public final class NetworkUtils {
    private NetworkUtils() {
    }

    public static boolean isUnmetered(Context context) {
        ConnectivityManager cm =
                (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return true;
        Network network = cm.getActiveNetwork();
        if (network == null) return false;
        NetworkCapabilities caps = cm.getNetworkCapabilities(network);
        if (caps == null) return false;
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
    }

    public static boolean isWifiOnlyEnabled() {
        LauncherPreferences prefs = LauncherPreferences.getSingleton();
        return prefs != null && prefs.isWifiOnlyDownloads();
    }
}
