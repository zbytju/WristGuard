package com.wristguard.app.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.wristguard.app.BuildConfig
import com.wristguard.app.data.ShizukuStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

/**
 * Crash-safe controller for Shizuku UID-2000 Bluetooth stack inspection.
 * Gracefully reports status even when Shizuku is not installed or not started.
 */
class ShizukuBluetoothManager(
    private val context: Context,
    private val onStatusChanged: (ShizukuStatus) -> Unit
) {
    @Volatile
    private var remoteService: IShizukuBluetoothService? = null

    @Volatile
    private var binding: Boolean = false

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(context.packageName, ShizukuBluetoothUserService::class.java.name))
            .daemon(false)
            .processNameSuffix("shizuku_bt")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            binding = false
            remoteService = if (binder != null && binder.pingBinder()) {
                IShizukuBluetoothService.Stub.asInterface(binder)
            } else null
            onStatusChanged(currentStatus())
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            binding = false
            remoteService = null
            onStatusChanged(currentStatus())
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        val status = currentStatus()
        if (status == ShizukuStatus.AUTHORIZED) {
            bindIfAuthorized()
        }
        onStatusChanged(currentStatus())
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        binding = false
        remoteService = null
        onStatusChanged(currentStatus())
    }

    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == SHIZUKU_PERMISSION_REQ_CODE) {
            if (grantResult == PackageManager.PERMISSION_GRANTED) {
                bindIfAuthorized()
            }
            onStatusChanged(currentStatus())
        }
    }

    fun registerListeners() {
        runCatching {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
            Shizuku.addBinderDeadListener(binderDeadListener)
            Shizuku.addRequestPermissionResultListener(permissionResultListener)
        }
        onStatusChanged(currentStatus())
    }

    fun unregisterAndUnbind() {
        runCatching {
            Shizuku.removeBinderReceivedListener(binderReceivedListener)
            Shizuku.removeBinderDeadListener(binderDeadListener)
            Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        }
        unbind()
    }

    fun currentStatus(): ShizukuStatus {
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!binderAlive) {
            return if (isShizukuInstalled()) ShizukuStatus.NOT_RUNNING else ShizukuStatus.NOT_INSTALLED
        }
        if (runCatching { Shizuku.isPreV11() }.getOrDefault(false)) {
            return ShizukuStatus.NOT_RUNNING
        }
        val granted = runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!granted) return ShizukuStatus.UNAUTHORIZED
        val serviceAlive = runCatching { remoteService?.asBinder()?.isBinderAlive == true }.getOrDefault(false)
        if (!serviceAlive && remoteService != null) {
            remoteService = null
        }
        return if (serviceAlive) ShizukuStatus.BOUND else ShizukuStatus.AUTHORIZED
    }

    fun requestPermission(): Boolean {
        return runCatching {
            if (!Shizuku.pingBinder()) return false
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                bindIfAuthorized()
                return true
            }
            if (Shizuku.shouldShowRequestPermissionRationale()) {
                return false
            }
            Shizuku.requestPermission(SHIZUKU_PERMISSION_REQ_CODE)
            true
        }.getOrDefault(false)
    }

    fun bindIfAuthorized() {
        val status = currentStatus()
        if (status == ShizukuStatus.BOUND) return
        if (status != ShizukuStatus.AUTHORIZED || binding) return
        binding = true
        runCatching {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        }.onFailure {
            binding = false
        }
    }

    fun unbind() {
        binding = false
        if (remoteService != null) {
            runCatching {
                Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
            }
            remoteService = null
        }
        onStatusChanged(currentStatus())
    }

    suspend fun analyzeTargets(
        targets: Map<String, String>,
        minBqrEventMs: Map<String, Long> = emptyMap()
    ): ShizukuBluetoothDumpAnalysis? {
        val svc = remoteService?.takeIf { runCatching { it.asBinder().isBinderAlive }.getOrDefault(false) } ?: run {
            remoteService = null
            bindIfAuthorized()
            return null
        }
        return withContext(Dispatchers.IO) {
            runCatching {
                val dump = svc.dumpBluetoothManager()
                BluetoothDumpParser.analyze(
                    dumpText = dump,
                    targets = targets,
                    bqrFreshWindowMs = 12_000L,
                    minBqrEventMs = minBqrEventMs
                )
            }.getOrNull()
        }
    }

    fun isShizukuInstalled(): Boolean {
        return runCatching {
            context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            true
        }.getOrDefault(false)
    }

    companion object {
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        const val SHIZUKU_PERMISSION_REQ_CODE = 9104
    }
}
