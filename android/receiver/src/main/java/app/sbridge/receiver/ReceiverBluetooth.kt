package app.sbridge.receiver

import android.Manifest.permission
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build

internal object ReceiverBluetooth {
    fun needsLocation(sdk: Int = Build.VERSION.SDK_INT) = sdk < 31

    fun permissions(sdk: Int = Build.VERSION.SDK_INT) =
        if (needsLocation(sdk)) arrayOf(permission.ACCESS_FINE_LOCATION)
        else arrayOf(permission.BLUETOOTH_SCAN, permission.BLUETOOTH_CONNECT)

    fun hasPermission(context: Context) =
        permissions().all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    fun locationEnabled(context: Context) =
        !needsLocation() || context.getSystemService(LocationManager::class.java).isLocationEnabled

    fun canScan(context: Context) = hasPermission(context) && locationEnabled(context)
}
