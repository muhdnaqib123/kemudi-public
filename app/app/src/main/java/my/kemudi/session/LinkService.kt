package my.kemudi.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import my.kemudi.R
import my.kemudi.ui.MainActivity
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.concurrent.thread

/** Keeps the cable session alive while the phone screen is off or the app is in the background. */
class LinkService : Service() {
    private var pfd: ParcelFileDescriptor? = null
    @Volatile private var session: CarSession? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Diag.log("disconnected by the user")
            shutdown()
            return START_NOT_STICKY
        }
        Diag.init(filesDir)
        // microphone is declared because Android Auto can ask for voice input mid-drive; a
        // foreground service without the type is refused the mic on Android 14 and later.
        // But the type is only allowed while RECORD_AUDIO is actually held: asking for it with the
        // permission denied throws SecurityException and would take the whole session down, so the
        // mic type is dropped rather than the connection.
        val micType = if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        startForeground(1, notification("Connecting to your car"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or micType)
        @Suppress("DEPRECATION")
        val acc: UsbAccessory? = intent?.getParcelableExtra(UsbManager.EXTRA_ACCESSORY)
        if (acc == null || session != null) return START_NOT_STICKY
        open(acc)
        return START_NOT_STICKY
    }

    private fun open(acc: UsbAccessory) {
        val usb = getSystemService(Context.USB_SERVICE) as UsbManager
        Diag.reset("${acc.manufacturer} / ${acc.model}")
        Diag.log("cable detected: ${acc.manufacturer}, ${acc.model}, version ${acc.version}")
        val fd = usb.openAccessory(acc)
        if (fd == null) {
            Diag.log("could not open the USB connection")
            Diag.update { it.copy(phase = Phase.ERROR, error = "USB connection refused. Unplug and replug the cable.") }
            shutdown()
            return
        }
        pfd = fd
        val s = CarSession(this, FileInputStream(fd.fileDescriptor), FileOutputStream(fd.fileDescriptor))
        session = s
        thread(name = "kemudi-link") {
            s.run()
            Diag.log("session ended")
            // After a quick replug a newer session may be running: do not close that one.
            if (session === s) shutdown()
        }
    }

    private fun shutdown() {
        session?.stop()
        session = null
        runCatching { pfd?.close() }
        pfd = null
        if (Diag.snap.phase !in setOf(Phase.ERROR, Phase.IDLE)) Diag.update { it.copy(phase = Phase.ENDED) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (session != null) Diag.log("system asked to free memory (level $level)")
    }

    override fun onDestroy() {
        if (session != null) Diag.log("service stopped by the system")
        shutdown()
        super.onDestroy()
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Car connection", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("Kemudi")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val ACTION_STOP = "my.kemudi.STOP"
        private const val CHANNEL = "link"

        fun start(ctx: Context, acc: UsbAccessory) {
            ctx.startForegroundService(Intent(ctx, LinkService::class.java).putExtra(UsbManager.EXTRA_ACCESSORY, acc))
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, LinkService::class.java).setAction(ACTION_STOP))
        }
    }
}
