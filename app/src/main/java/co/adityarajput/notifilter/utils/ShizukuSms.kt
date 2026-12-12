package co.adityarajput.notifilter.utils

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import co.adityarajput.notifilter.BuildConfig
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.exitProcess

/**
 * NotiFilter SMS: Shizuku mode (no root).
 *
 * For each deletion a tiny Shizuku "user service" ([ShizukuShellService]) is started in a separate
 * process running as the shell user, the SMS is found and deleted with the `content` command
 * (same matching as root mode), and the service is stopped again. Nothing stays resident.
 */
object ShizukuSms {
    private const val TAG = "ShizukuSms"
    const val REQUEST_CODE = 4917

    enum class Status { NOT_RUNNING, UNSUPPORTED, NOT_GRANTED, DENIED, GRANTED }

    fun status(): Status = try {
        when {
            !Shizuku.pingBinder() -> Status.NOT_RUNNING
            Shizuku.isPreV11() || Shizuku.getVersion() < 10 -> Status.UNSUPPORTED
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> Status.GRANTED
            Shizuku.shouldShowRequestPermissionRationale() -> Status.DENIED
            else -> Status.NOT_GRANTED
        }
    } catch (e: Throwable) {
        Status.NOT_RUNNING
    }

    /** Shows Shizuku's permission dialog. No-op if Shizuku isn't running or the user denied it permanently. */
    fun requestPermission() {
        if (status() != Status.NOT_GRANTED) return
        try {
            Shizuku.requestPermission(REQUEST_CODE)
        } catch (e: Throwable) {
            Logger.e(TAG, "Couldn't request Shizuku permission", e)
        }
    }

    /**
     * Finds the SMS that matches the notification and deletes it via Shizuku.
     * Skips (returns false) if Shizuku isn't running or permission isn't granted. Call off the main thread.
     */
    fun delete(context: Context, title: String, text: String, postTime: Long): Boolean {
        // INFO: The Shizuku binder can arrive a moment after our process starts
        var waited = 0
        while (!Shizuku.pingBinder() && waited < 3000) {
            Thread.sleep(500)
            waited += 500
        }
        val status = status()
        if (status != Status.GRANTED) {
            Logger.e(TAG, "Shizuku not ready ($status); SMS not deleted")
            return false
        }

        val args = Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShizukuShellService::class.java.name),
        )
            .daemon(false)
            .processNameSuffix("sms")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)

        val service = AtomicReference<IBinder?>()
        val connected = CountDownLatch(1)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder != null && binder.pingBinder()) service.set(binder)
                connected.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                service.set(null)
            }
        }

        fun stop() = try {
            Shizuku.unbindUserService(args, connection, true)
        } catch (_: Throwable) {
        }

        try {
            Shizuku.bindUserService(args, connection)
        } catch (e: Throwable) {
            Logger.e(TAG, "Couldn't start Shizuku service", e)
            return false
        }

        // INFO: Watchdog: stopping the service makes any pending call fail, so nothing can hang
        val watchdog = Thread {
            try {
                Thread.sleep(30_000)
                Logger.e(TAG, "Timed out; stopping Shizuku service")
                stop()
            } catch (_: InterruptedException) {
            }
        }.apply { isDaemon = true; start() }

        try {
            if (!connected.await(15, TimeUnit.SECONDS) || service.get() == null) {
                Logger.e(TAG, "Shizuku service didn't start")
                return false
            }

            fun exec(command: String): List<String>? =
                service.get()?.let { ShizukuShellService.exec(it, command) }?.lines()

            // INFO: The shell user may read/write SMS only after these app ops are allowed.
            // They are left allowed (setting them again for each deletion is cheap).
            val appops = exec(
                "cmd appops set com.android.shell READ_SMS allow; " +
                        "cmd appops set com.android.shell WRITE_SMS allow",
            ) ?: run {
                Logger.e(TAG, "Shizuku service died")
                return false
            }
            if (appops.any { it.isNotBlank() }) Logger.i(TAG, "appops: ${appops.joinToString(" ").trim()}")

            return SmsDb.deleteMatching(
                TAG, title, text, postTime,
                onShellDead = { Logger.e(TAG, "Shizuku service died") },
                exec = ::exec,
            )
        } catch (e: Exception) {
            Logger.e(TAG, "Shizuku delete failed", e)
            return false
        } finally {
            watchdog.interrupt()
            stop()
        }
    }
}

/**
 * Runs inside Shizuku's process for this app, as the shell user (uid 2000), and runs one shell
 * command per call. Implemented as a raw [Binder] to avoid AIDL. Started and stopped by [ShizukuSms].
 */
class ShizukuShellService : Binder() {
    init {
        attachInterface(null, DESCRIPTOR)
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        when (code) {
            TRANSACTION_EXEC -> {
                data.enforceInterface(DESCRIPTOR)
                val output = run(data.readString().orEmpty())
                reply?.writeNoException()
                reply?.writeString(output)
                return true
            }

            // INFO: Sent by Shizuku when the service is unbound with remove = true
            TRANSACTION_DESTROY -> exitProcess(0)
        }
        return super.onTransact(code, data, reply, flags)
    }

    private fun run(command: String): String = try {
        val process = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        process.waitFor()
        output
    } catch (e: Exception) {
        "error: ${e.message}"
    }

    companion object {
        private const val DESCRIPTOR = "co.adityarajput.notifilter.smsdelete.ShellService"
        private const val TRANSACTION_EXEC = IBinder.FIRST_CALL_TRANSACTION
        private const val TRANSACTION_DESTROY = 16777115

        /** @return the command's output (stdout + stderr), or null if the service is gone */
        fun exec(binder: IBinder, command: String): String? {
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            return try {
                data.writeInterfaceToken(DESCRIPTOR)
                data.writeString(command)
                if (!binder.transact(TRANSACTION_EXEC, data, reply, 0)) return null
                reply.readException()
                reply.readString()
            } catch (e: Exception) {
                null
            } finally {
                data.recycle()
                reply.recycle()
            }
        }
    }
}
