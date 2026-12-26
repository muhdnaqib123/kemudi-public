package my.kemudi.ui

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.app.AlertDialog
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.text.InputType
import android.view.WindowManager
import android.widget.EditText
import android.widget.Toast
import my.kemudi.BuildConfig
import my.kemudi.R
import my.kemudi.session.AaState
import my.kemudi.aa.AaMic
import my.kemudi.session.Diag
import my.kemudi.session.LinkService
import my.kemudi.session.Phase
import my.kemudi.session.Prefs
import my.kemudi.session.Snapshot

class MainActivity : Activity() {
    private lateinit var ui: Ui
    private lateinit var content: FrameLayout
    private val tabs = mutableListOf<Pair<ImageView, TextView>>()
    private var tab = TAB_HOME
    private val live = HashMap<String, TextView>()
    private var builtKey: String? = null
    private val handler = Handler(Looper.getMainLooper())
    private var pending = false
    private var detailsOpen = false

    /** Is Android Auto's head unit server listening right now? Null until the first check finishes. */
    @Volatile private var serverUp: Boolean? = null

    /** Updates arrive many times a second during video; coalesce them so taps are not lost. */
    private val listener: (Snapshot) -> Unit = { schedule() }

    private fun schedule() {
        if (pending) return
        pending = true
        handler.postDelayed({ pending = false; render() }, 400)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        Diag.init(filesDir)
        if (Diag.snap.phase == Phase.IDLE && savedInstanceState == null) Diag.log("app opened, version ${BuildConfig.VERSION_NAME}")
        val root = ui.column().apply { setBackgroundColor(ui.col(R.color.page)) }
        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(ui.divider())
        root.addView(navBar())
        setContentView(root)
        val wanted = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) wanted += Manifest.permission.POST_NOTIFICATIONS
        // Voice input: Android Auto cannot listen without this, and asking mid-drive is too late.
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            wanted += Manifest.permission.RECORD_AUDIO
        }
        if (wanted.isNotEmpty()) requestPermissions(wanted.toTypedArray(), 1)
        if (!Prefs.carSeen(this) && !Prefs.serverSeen(this)) tab = TAB_SETUP
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onStart() {
        super.onStart()
        Diag.listen(listener)
    }

    override fun onResume() {
        super.onResume()
        builtKey = null
        render()
        handler.post(probe)
        handler.postDelayed({ welcome() }, 600)
    }

    override fun onPause() {
        handler.removeCallbacks(probe)
        super.onPause()
    }

    override fun onStop() {
        Diag.unlisten(listener)
        super.onStop()
    }

    private fun handle(i: Intent?) {
        if (i?.getBooleanExtra("preview", false) == true) {
            i.removeExtra("preview")
            startActivity(Intent(this, PreviewActivity::class.java))
            return
        }
        if (i?.action != UsbManager.ACTION_USB_ACCESSORY_ATTACHED) return
        @Suppress("DEPRECATION")
        val acc: UsbAccessory = i.getParcelableExtra(UsbManager.EXTRA_ACCESSORY) ?: return
        tab = TAB_HOME
        LinkService.start(this, acc)
    }

    // ---- live checks ----

    /**
     * Checks every few seconds whether Android Auto's head unit server is listening, while the car is not
     * connected. A plain connect and close every 15 s; not while a car session is running.
     */
    /**
     * Do NOT connect to 127.0.0.1:5277 to check the server: Android Auto's head unit server takes one
     * connection at a time and a connect-and-close probe can leave it stuck or stopped (0.6.0 bug).
     * Server state now comes only from real car sessions.
     */
    private val probe = object : Runnable {
        override fun run() = Unit
    }

    private fun bluetoothNow(): String? {
        val am = getSystemService(AudioManager::class.java)
        val d = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
        if (d != null) Prefs.markCarBluetooth(this)
        return d?.productName?.toString()
    }

    private fun carLabel(s: Snapshot): String =
        listOf(s.carBrand, s.carModel).filter { it.isNotBlank() }.joinToString(" ").ifEmpty { s.carName.ifEmpty { "Your car" } }

    private fun screenLabel(s: Snapshot): String = s.capture.replace("x", " × ").ifEmpty { "-" }

    // ---- navigation ----

    private fun navBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(ui.col(R.color.card))
        }
        listOf(R.drawable.ic_home to "Home", R.drawable.ic_setup to "Setup", R.drawable.ic_help to "Help", R.drawable.ic_settings to "Settings")
            .forEachIndexed { i, (icon, label) ->
                val cell = ui.column().apply {
                    gravity = Gravity.CENTER
                    isClickable = true
                    contentDescription = label
                    setOnClickListener { tab = i; builtKey = null; render() }
                }
                val img = ImageView(this).apply { setImageResource(icon) }
                val txt = ui.text(label, 12f, R.color.muted, Ui.Weight.MEDIUM).apply { gravity = Gravity.CENTER; setPadding(0, ui.dp(4), 0, 0) }
                img.setPadding(ui.dp(18), ui.dp(5), ui.dp(18), ui.dp(5))
                cell.addView(img, LinearLayout.LayoutParams(ui.dp(58), ui.dp(32)).apply { gravity = Gravity.CENTER_HORIZONTAL })
                cell.addView(txt)
                tabs += img to txt
                bar.addView(cell, LinearLayout.LayoutParams(0, ui.dp(68), 1f))
            }
        return bar
    }

    private fun render() {
        tabs.forEachIndexed { i, (img, txt) ->
            val c = ui.col(if (i == tab) R.color.accent else R.color.muted)
            img.setColorFilter(c)
            txt.setTextColor(c)
        }
        val s = Diag.snap
        // Rebuild only when the layout itself changes; counters and the log are updated in place,
        // so the button under the user's finger stays the same view.
        val key = listOf(tab, s.phase, s.error, s.aaState, s.audioOut, s.carName, s.carBrand, s.carModel, s.capture,
            quality(s.carFps), serverUp, detailsOpen, Prefs.devModeSeen(this), Prefs.serverSeen(this), Prefs.carSeen(this), Prefs.carBluetoothSeen(this), Prefs.quality(this), Prefs.nightAuto(this)).joinToString("|")
        if (key != builtKey) {
            builtKey = key
            live.clear()
            val body = when (tab) {
                TAB_HOME -> home(s)
                TAB_SETUP -> setup()
                TAB_HELP -> help(s)
                else -> settings()
            }
            content.removeAllViews()
            content.addView(ScrollView(this).apply { isFillViewport = true; addView(body); isVerticalScrollBarEnabled = false })
        }
        live["log"]?.text = Diag.recent(60).joinToString("\n").ifEmpty { "No log yet. Plug in the cable to start." }
        live["frames"]?.text = "${s.framesSent}"
    }

    private fun page(): LinearLayout = ui.column(24, 8)

    // ---- Home ----

    private data class Hero(val icon: Int, val look: Circle, val title: String, val sub: String, val note: String = "")

    /** One status mark, one sentence, one button at the bottom. Everything else lives in Help. */
    private fun home(s: Snapshot): LinearLayout {
        val v = page()
        val connected = s.phase == Phase.VIDEO && s.aaState == AaState.VIDEO
        val aaProblem = s.phase == Phase.VIDEO && (s.aaState == AaState.OFF || s.aaState == AaState.LOST || s.aaState == AaState.STUCK)
        fun problem(title: String, sub: String) = Hero(R.drawable.ic_alert, Circle.PROBLEM, title, sub)
        fun busy(sub: String) = Hero(R.drawable.ic_loading, Circle.BUSY, "Connecting", sub)

        val h = when {
            connected -> Hero(R.drawable.ic_tick, Circle.SOLID, "Connected", "Android Auto is on your car screen.",
                if (s.audioOut == "Phone speaker") "Sound plays on the phone. Connect your car's Bluetooth."
                else "${carLabel(s)} · ${screenLabel(s)}")
            s.phase == Phase.VIDEO && s.aaState == AaState.STUCK -> problem("Android Auto is stuck",
                "Force stop Android Auto (App info > Force stop), open it, tap Start head unit server, then replug the cable.")
            aaProblem -> problem("Android Auto is off", "Start the head unit server, then replug the cable.")
            s.phase == Phase.VIDEO -> busy(aaStepText(s.aaState))
            s.phase == Phase.CABLE || s.phase == Phase.HANDSHAKE || s.phase == Phase.CAR_INFO -> busy(stepText(s.phase))
            s.phase == Phase.ERROR -> problem("Cannot connect", s.error)
            s.phase == Phase.ENDED && s.error.isNotEmpty() -> Hero(R.drawable.ic_plug, Circle.RING, "Disconnected", "Plug the cable in again to reconnect.")
            else -> Hero(R.drawable.ic_plug, Circle.RING, "Ready", "Plug your phone into the car, then choose Kemudi.",
                "Phone restarted? Start the head unit server first.")
        }
        fun line(t: String, size: Float, color: Int, weight: Ui.Weight, top: Int) = v.addView(ui.text(t, size, color, weight).apply {
            gravity = Gravity.CENTER; setPadding(ui.dp(8), ui.dp(top), ui.dp(8), 0)
        })
        line("Kemudi", 17f, R.color.accent, Ui.Weight.SEMIBOLD, 18)
        v.addView(ui.statusCircle(h.icon, h.look))
        line(h.title, 32f, R.color.text, Ui.Weight.SEMIBOLD, 0)
        line(h.sub, 16f, R.color.muted, Ui.Weight.REGULAR, 10)
        if (h.note.isNotEmpty()) line(h.note, 14f, R.color.muted, Ui.Weight.REGULAR, 20)
        // Pushes the button to the bottom; the scroll view stretches this page to the full screen.
        v.addView(View(this), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = ui.dp(16) })

        when {
            connected -> v.addView(ui.button("Disconnect", primary = false) { LinkService.stop(this) })
            aaProblem -> {
                v.addView(ui.button("Open Android Auto", primary = true) { openAndroidAuto() })
                v.addView(ui.button("Help", primary = false) { tab = TAB_HELP; builtKey = null; render() })
            }
            s.phase == Phase.ENDED || s.phase == Phase.ERROR -> v.addView(ui.button("Try again", primary = true) { reconnect() })
            s.phase == Phase.IDLE -> v.addView(ui.button("Open Android Auto", primary = true) { openAndroidAuto() })
        }
        v.addView(View(this), LinearLayout.LayoutParams(MATCH_PARENT, ui.dp(12)))
        return v
    }

    private fun aaStepText(st: String) = when (st) {
        AaState.CONNECTING, AaState.HANDSHAKE -> "Starting Android Auto (step 1 of 3)."
        AaState.OPENING -> "Android Auto found your phone (step 2 of 3)."
        else -> "Car screen ready. Starting Android Auto."
    }

    private fun stepText(p: Phase) = when (p) {
        Phase.CABLE -> "Cable detected. Waiting for the car."
        Phase.HANDSHAKE -> "The car answered. Opening channels."
        else -> "Car recognised. Waiting for its screen."
    }

    /** Head unit speed in plain words. It asks for frames as fast as it can decode them. */
    private fun quality(fps: Int) = when {
        fps <= 0 -> "Checking"
        fps >= 25 -> "Smooth"
        fps >= 15 -> "Fair"
        else -> "Slow"
    }

    // ---- Setup ----

    private data class Step(
        val title: String,
        val body: String,
        val done: Boolean,
        val action: Pair<String, () -> Unit>? = null,
        /** Long form, shown in a dialog when the row is tapped. Written for someone who has never
         *  done this before, because a buyer will not have anyone on the phone. */
        val guide: String = "",
    )

    private fun setup(): LinearLayout {
        val v = page()
        val serverOk = serverUp == true || Prefs.serverSeen(this)
        val devOk = serverOk || Prefs.devModeSeen(this)
        val aaInstalled = runCatching { packageManager.getPackageInfo(AA_PACKAGE, 0); true }.getOrDefault(false)
        val steps = listOf(
            Step("Turn on Android Auto developer mode",
                if (!aaInstalled) "Install or update Android Auto from the Play Store first."
                else "Open Android Auto settings, scroll down and tap Version ten times, then tap OK.",
                serverOk, "Open Android Auto" to { openAndroidAuto() },
                guide = "1. Open Android Auto on the phone.\n" +
                    "2. Tap the three lines or three dots, then Settings.\n" +
                    "3. Scroll to the very bottom. Tap the line that says Version ten times fast.\n" +
                    "4. A message appears: you are now a developer. Tap OK.\n\n" +
                    "This does not root the phone and changes nothing else. It only adds the menu " +
                    "that lets a head unit app like Kemudi talk to Android Auto.\n\n" +
                    "If Android Auto has no icon in your app drawer, search for it in Settings instead."),
            Step("Start head unit server",
                "In Android Auto, tap the three dots at the top right, then tap Start head unit server. Do this again after the phone restarts.",
                serverUp == true || (serverOk && Prefs.carSeen(this)) || Prefs.stepDone(this, 1), "Open Android Auto" to { openAndroidAuto() },
                guide = "1. Open Android Auto.\n" +
                    "2. Tap the three dots at the top right of the screen.\n" +
                    "3. Tap Start head unit server.\n" +
                    "4. A notification appears. Leave it there, do not swipe it away.\n\n" +
                    "Do this again after every phone restart. That is a limit of Android Auto, not of " +
                    "Kemudi: Android Auto only offers this switch while it is open."),
            Step("Pair your car's Bluetooth",
                "For music and calls. Pair the phone with the car once, from the car's Bluetooth menu.",
                Prefs.carBluetoothSeen(this) || bluetoothNow() != null || Prefs.stepDone(this, 2), "Bluetooth settings" to { open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
                guide = "1. Turn the car radio on and open its Bluetooth menu.\n" +
                    "2. On the phone, open Bluetooth settings and tap your car's name.\n" +
                    "3. Confirm the code on both screens.\n\n" +
                    "Without this, the picture still appears on the car screen but music and calls " +
                    "play from the phone's own speaker."),
            Step("Allow the microphone",
                "Android Auto voice input, for Hey Google and replying to messages. One tap.",
                AaMic.allowed(this) || Prefs.stepDone(this, 3), "Allow" to {
                    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
                    }
                },
                guide = "Android Auto sends your voice to the phone for Hey Google, dictating a reply, " +
                    "and phone calls on the car screen.\n\n" +
                    "Tap Allow when Android asks. If it does not ask, open Settings, Apps, Kemudi, " +
                    "Permissions, Microphone, and choose Allow.\n\n" +
                    "Kemudi only opens the microphone while Android Auto is listening, and Android " +
                    "shows the green mic dot on the status bar when it does."),
            Step("Plug in the cable",
                "Use a data cable. When your phone asks which app to open, choose Kemudi.",
                Prefs.carSeen(this) || Prefs.stepDone(this, 4),
                guide = "1. Use a cable that carries data. A charge-only cable charges the phone and " +
                    "nothing else, and it gives no error message.\n" +
                    "2. Plug it into the car's USB port.\n" +
                    "3. The phone asks which app to open. Choose Kemudi, then Just once.\n" +
                    "4. The car screen shows the Android Auto map within about five seconds.\n\n" +
                    "If another app opens instead, Android Auto or the car's own mirroring app, clear " +
                    "its Open by default setting in App info and plug in again."),
        )
        val current = steps.indexOfFirst { !it.done }
        val doneCount = steps.count { it.done }
        v.addView(ui.title("Setup", ui.text(if (current < 0) "Done" else "${current + 1} of ${steps.size}", 14f, R.color.muted)))
        v.addView(ui.text(
            if (current < 0) "Everything is set. Plug in the cable whenever you drive."
            else "${steps.size} one-time steps. Kemudi checks each one for you.",
            15f, R.color.muted).apply { setPadding(0, ui.dp(4), 0, 0) })

        v.addView(ui.progress(doneCount, steps.size))
        val list = ui.section()
        steps.forEachIndexed { i, st ->
            if (i > 0) list.addView(ui.divider())
            val row = ui.rowLayout().apply { gravity = Gravity.TOP; setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16)) }
            val mark: View = when {
                st.done -> ui.icon(R.drawable.ic_check, R.color.ok, 24)
                i == current -> ui.text("${i + 1}", 14f, R.color.on_accent, Ui.Weight.SEMIBOLD).apply {
                    gravity = Gravity.CENTER; background = ui.rounded(ui.col(R.color.accent), 14)
                    layoutParams = LinearLayout.LayoutParams(ui.dp(28), ui.dp(28))
                }
                else -> ui.text("${i + 1}", 14f, R.color.muted, Ui.Weight.SEMIBOLD).apply {
                    gravity = Gravity.CENTER; background = ui.rounded(ui.col(R.color.soft), 14)
                    layoutParams = LinearLayout.LayoutParams(ui.dp(28), ui.dp(28))
                }
            }
            row.addView(FrameLayout(this).apply { addView(mark) }, LinearLayout.LayoutParams(ui.dp(28), ui.dp(28)).apply { marginEnd = ui.dp(14) })
            val col = ui.column()
            col.addView(ui.text(st.title, 15f, if (i == current) R.color.text else R.color.muted,
                if (i == current) Ui.Weight.SEMIBOLD else Ui.Weight.MEDIUM))
            if (i == current) {
                col.addView(ui.text(st.body, 14f, R.color.muted).apply { setPadding(0, ui.dp(4), 0, 0) })
                st.action?.let { (label, go) ->
                    col.addView(ui.button(label, primary = true) { go() }.apply {
                        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, ui.dp(44)).apply { topMargin = ui.dp(12) }
                        setPadding(ui.dp(16), 0, ui.dp(16), 0)
                    })
                }
            } else if (st.done) {
                col.addView(ui.text("Done", 14f, R.color.muted).apply { setPadding(0, ui.dp(2), 0, 0) })
            }
            if (!st.done) col.addView(ui.text("I've done this", 13f, R.color.accent, Ui.Weight.SEMIBOLD).apply {
                setPadding(0, ui.dp(8), 0, 0)
                setOnClickListener {
                    Prefs.markStepDone(this@MainActivity, i)
                    Diag.log("setup: step ${i + 1} marked done by the user")
                    builtKey = null; render()
                }
            })
            row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            if (st.guide.isNotEmpty()) {
                row.isClickable = true
                row.setOnClickListener { showGuide(st.title, st.guide) }
                row.addView(ui.icon(R.drawable.ic_chevron, R.color.muted, 18).apply {
                    (layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_VERTICAL
                })
            }
            list.addView(row)
        }
        v.addView(list)
        if (doneCount >= 2) v.addView(ui.button("Test Android Auto on this phone", primary = false, iconRes = R.drawable.ic_phone) {
            startActivity(Intent(this, PreviewActivity::class.java))
        })
        return v
    }

    private fun showGuide(title: String, text: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(text)
            .setPositiveButton("Got it", null)
            .show()
    }

    /** Shown once, so a buyer knows what to do before the first drive. */
    private fun welcome() {
        if (Prefs.welcomeSeen(this)) return
        Prefs.markWelcome(this)
        AlertDialog.Builder(this)
            .setTitle("Welcome to Kemudi")
            .setMessage(
                "Kemudi puts Android Auto on your car screen over a USB cable.\n\n" +
                    "Three things to do once:\n" +
                    "1. Turn on Android Auto developer mode.\n" +
                    "2. Start the head unit server.\n" +
                    "3. Pair the car's Bluetooth.\n\n" +
                    "The Setup tab walks you through each one and ticks them off. Tap any step for " +
                    "the full instructions.\n\n" +
                    "After a phone restart, open Android Auto and start the head unit server again."
            )
            .setPositiveButton("Open Setup") { _, _ -> tab = TAB_SETUP; builtKey = null; render() }
            .setNegativeButton("Later", null)
            .show()
    }

    // ---- Help ----

    private fun help(s: Snapshot): LinearLayout {
        val v = page()
        v.addView(ui.title("Help"))

        val problem: Pair<String, String>? = when {
            s.aaState == AaState.OFF -> "Android Auto is not running" to
                "Your phone may have restarted. Start the head unit server again, then replug the cable."
            s.aaState == AaState.STUCK -> "Android Auto is stuck" to "Force stop Android Auto, open it, tap Start head unit server, then replug the cable."
            s.aaState == AaState.LOST -> "Android Auto stopped" to "Start the head unit server again, then replug the cable."
            s.phase == Phase.ERROR -> "Connection problem" to s.error
            s.phase == Phase.ENDED && s.error.isNotEmpty() -> "Connection ended" to "Plug the cable in again. If it keeps happening, try another cable."
            s.phase == Phase.IDLE && serverUp == false -> "Android Auto is not running" to "Open Android Auto and tap Start head unit server."
            else -> null
        }
        if (problem != null) {
            val alert = ui.rowLayout().apply {
                gravity = Gravity.TOP
                background = ui.rounded(ui.col(R.color.bad_soft), 12)
                setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16))
                layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.dp(12) }
            }
            alert.addView(ui.icon(R.drawable.ic_alert, R.color.bad, 22).apply { (layoutParams as LinearLayout.LayoutParams).marginEnd = ui.dp(12) })
            val col = ui.column()
            col.addView(ui.text(problem.first, 15f, R.color.bad, Ui.Weight.SEMIBOLD))
            col.addView(ui.text(problem.second, 14f, R.color.bad_text).apply { setPadding(0, ui.dp(2), 0, 0) })
            alert.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            v.addView(alert)
        }

        val idle = s.phase == Phase.IDLE
        fun st(ok: Boolean, bad: Boolean) = when { ok -> Check.OK; bad -> Check.BAD; else -> Check.WAIT }
        val ended = s.phase == Phase.ENDED || s.phase == Phase.ERROR
        val sec = ui.section("Connection check")
        val rows = listOf(
            ui.check(st(s.accessory.isNotEmpty(), ended && s.accessory.isEmpty()), "Cable",
                if (s.accessory.isNotEmpty()) "Car detected" else if (idle) "Not plugged in" else ""),
            ui.check(st(s.carName.isNotEmpty() || s.carBrand.isNotEmpty(), ended && s.hostId.isEmpty() && s.accessory.isNotEmpty()), "Car",
                if (s.carName.isNotEmpty() || s.carBrand.isNotEmpty()) "${carLabel(s)}, ${screenLabel(s)}" else ""),
            ui.check(st(s.aaState == AaState.VIDEO || (idle && serverUp == true), s.aaState == AaState.OFF || s.aaState == AaState.LOST || s.aaState == AaState.STUCK || (idle && serverUp == false)),
                "Android Auto", when {
                    s.aaState == AaState.VIDEO -> "Running"
                    s.aaState == AaState.OFF -> "Head unit server stopped"
                    s.aaState == AaState.STUCK -> "Stuck, force stop needed"
                    s.aaState == AaState.LOST -> "Disconnected"
                    idle && serverUp == true -> "Head unit server running"
                    idle && serverUp == false -> "Head unit server stopped"
                    s.aaState.isNotEmpty() -> s.aaState.replaceFirstChar { it.uppercase() }
                    else -> ""
                }),
            ui.check(st(s.framesSent > 0 && s.aaState == AaState.VIDEO, false), "Video",
                if (s.framesSent > 0 && s.aaState == AaState.VIDEO) "${screenLabel(s)}, ${quality(s.carFps).lowercase()}" else ""),
            ui.check(st(s.audioOut == "Car Bluetooth", s.audioOut == "Phone speaker"), "Audio",
                when (s.audioOut) { "Car Bluetooth" -> "Car Bluetooth"; "Phone speaker" -> "Playing on the phone, car Bluetooth not connected"; else -> "" }),
            ui.check(
                st(s.micState == "open" || (idle && AaMic.allowed(this)), !AaMic.allowed(this) || s.micState == "could not open"),
                "Microphone",
                when {
                    s.micState == "open" -> "Listening, level ${s.micLevel}%"
                    s.micState == "permission denied" -> "Permission is off, voice input will not work"
                    s.micState == "could not open" -> "Android Auto asked but the phone refused the mic"
                    !AaMic.allowed(this) -> "Permission is off, voice input will not work"
                    else -> "Ready when Android Auto asks"
                }),
        )
        rows.forEachIndexed { i, r -> if (i > 0) sec.addView(ui.divider()); sec.addView(r) }
        v.addView(sec)

        v.addView(ui.button("Send report", primary = true, iconRes = R.drawable.ic_send) { share() }.apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(20)
        })
        v.addView(ui.button("Copy report", primary = false, iconRes = R.drawable.ic_copy) { copy() })
        v.addView(ui.button("Test Android Auto on this phone", primary = false, iconRes = R.drawable.ic_phone) {
            startActivity(Intent(this, PreviewActivity::class.java))
        })

        val toggle = ui.rowLayout().apply {
            setPadding(0, ui.dp(20), 0, ui.dp(8))
            isClickable = true
            setOnClickListener { detailsOpen = !detailsOpen; builtKey = null; render() }
        }
        toggle.addView(ui.text("Technical details", 14f, R.color.muted, Ui.Weight.MEDIUM), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        toggle.addView(ui.icon(R.drawable.ic_chevron, R.color.muted, 18).apply { rotation = if (detailsOpen) 90f else 0f })
        v.addView(toggle)
        if (detailsOpen) {
            val info = ui.section()
            listOf(
                "Phone" to "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}",
                "Head unit" to s.carName.ifEmpty { "-" },
                "Video" to if (s.capture.isEmpty()) "-" else "${s.capture} -> ${s.videoSize}",
                "Car speed" to if (s.carFps > 0) "${s.carFps} frames/s" else "-",
                "Frames sent" to "${s.framesSent}",
                "Encoder restarts" to "${s.encoderRestarts}",
            ).forEachIndexed { i, (k, value) ->
                if (i > 0) info.addView(ui.divider())
                info.addView(ui.keyValue(k, value).also { if (k == "Frames sent") live["frames"] = it.getChildAt(1) as TextView })
            }
            v.addView(info)
            val log = ui.section().apply { setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(12)) }
            log.addView(ui.mono("").also { live["log"] = it })
            v.addView(log)
        }
        return v
    }

    private fun report(): String {
        val s = Diag.snap
        return buildString {
            appendLine("Kemudi report ${BuildConfig.VERSION_NAME}")
            appendLine("Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Car: ${s.accessory} | ${s.carBrand} ${s.carModel} ${s.carName}")
            appendLine("State: ${s.phase} | screen ${s.capture} -> ${s.videoSize} | frames ${s.framesSent}/${s.frameRequests} (empty ${s.emptyReplies}) | car ${s.carFps}/s")
            appendLine("Android Auto: ${s.aaState.ifEmpty { "-" }} | audio: ${s.audioOut.ifEmpty { "-" }} | mic: ${s.micState.ifEmpty { "-" }} | server: ${serverUp ?: "-"}")
            appendLine("Settings: quality ${Prefs.quality(this@MainActivity)}, night auto ${Prefs.nightAuto(this@MainActivity)}")
            appendLine("Touches: ${s.touches}, last ${s.lastTouch.ifEmpty { "-" }} | encoder restarts: ${s.encoderRestarts}")
            if (s.error.isNotEmpty()) appendLine("Error: ${s.error}")
            appendLine()
            append(Diag.logText())
        }
    }

    private fun share() {
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Kemudi report")
            putExtra(Intent.EXTRA_TEXT, report())
        }, "Send report"))
    }

    private fun copy() {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Kemudi report", report()))
        toast("Report copied")
    }

    // ---- Settings ----

    private fun settings(): LinearLayout {
        val v = page()
        v.addView(ui.title("Settings"))

        val video = ui.section("Video quality")
        val q = Prefs.quality(this)
        video.addView(ui.segmented(listOf("Auto", "Sharp", "Smooth"), q.ordinal) { i ->
            Prefs.setQuality(this, Prefs.Quality.values()[i]); builtKey = null; render()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                marginStart = ui.dp(16); marginEnd = ui.dp(16); topMargin = ui.dp(6)
            }
        })
        video.addView(ui.text(when (q) {
            Prefs.Quality.AUTO -> "Matches what your car can handle. Recommended."
            Prefs.Quality.SHARP -> "Highest picture quality. May lag on slower head units."
            Prefs.Quality.SMOOTH -> "Lower picture quality, less lag on slower head units."
        }, 13f, R.color.muted).apply { setPadding(ui.dp(16), ui.dp(10), ui.dp(16), ui.dp(14)) })
        v.addView(video)

        val display = ui.section("Display")
        display.addView(ui.toggleRow("Night mode", "Dark map from 7 pm to 7 am", Prefs.nightAuto(this)) {
            Prefs.setNightAuto(this, it); builtKey = null; render()
        })
        v.addView(display)
        v.addView(ui.text("Changes apply the next time you plug in the cable.", 13f, R.color.muted).apply {
            setPadding(0, ui.dp(8), 0, 0)
        })

        val support = ui.section("Support")
        support.addView(ui.keyValue("Status", "Free for everyone", R.color.ok))
        support.addView(ui.divider())
        support.addView(ui.text("Like the app? Support the development for future updates. Any amount.",
            14f, R.color.muted).apply { setPadding(ui.dp(16), ui.dp(12), ui.dp(16), ui.dp(4)) })
        support.addView(ui.button("Support development", primary = true) { showSupportQr() }.apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, ui.dp(52)).apply {
                marginStart = ui.dp(16); marginEnd = ui.dp(16); topMargin = ui.dp(8); bottomMargin = ui.dp(14)
            }
        })
        support.isClickable = true
        support.setOnClickListener {
            Diag.log("support card tapped, showing QR")
            showSupportQr()
        }
        v.addView(support)

        val about = ui.section("About")
        about.addView(ui.keyValue("Version", BuildConfig.VERSION_NAME))
        about.addView(ui.divider())
        about.addView(ui.keyValue("Developer", getString(R.string.developer), R.color.text))
        about.addView(ui.divider())
        about.addView(ui.link("Threads", getString(R.string.threads_handle)) { openUrl(getString(R.string.threads_url)) })
        about.addView(ui.divider())
        about.addView(ui.link("Telegram", getString(R.string.telegram_handle)) { openUrl(getString(R.string.telegram_url)) })
        v.addView(about)

        v.addView(ui.text("Icons by Lucide (ISC). Switzer typeface by Indian Type Foundry. " +
            "Android Auto is a trademark of Google LLC. Kemudi is not affiliated with Google.",
            12f, R.color.muted).apply { setPadding(0, ui.dp(16), 0, ui.dp(24)) })
        return v
    }

    // ---- actions ----

    /** Support card: the supporter types any amount and gets a fresh DuitNow QR (Bayarcash). */
    private fun showSupportQr() {
        Diag.log("support: donate dialog opened")
        try {
            val amountIn = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                hint = "Amount in RM"
                setSingleLine()
            }
            val col = ui.column().apply { setPadding(ui.dp(20), ui.dp(4), ui.dp(20), 0) }
            col.addView(ui.text("Any amount, no minimum. It goes straight to the developer.", 14f, R.color.muted))
            col.addView(amountIn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ui.dp(12) })
            val dlg = AlertDialog.Builder(this)
                .setTitle("Support Kemudi")
                .setView(col)
                .setPositiveButton("Show QR") { _, _ ->
                    val amt = Donate.parseAmount(amountIn.text.toString())
                    if (amt == null) toast("Enter an amount between RM1 and RM500.")
                    else showDonateQr(amt)
                }
                .setNegativeButton("Cancel", null)
                .create()
            dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
            dlg.show()
        } catch (e: Exception) {
            Diag.log("support: donate dialog failed, ${e.javaClass.simpleName}: ${e.message}")
            toast("Cannot open support: ${e.message}")
        }
    }

    private fun showDonateQr(amount: Double) {
        Diag.log("support: requesting QR for RM$amount")
        val col = ui.column().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(4))
        }
        col.addView(ui.text("RM ${"%.2f".format(amount)}", 28f, R.color.text, Ui.Weight.SEMIBOLD).apply { gravity = Gravity.CENTER })
        val status = ui.text("Getting a QR code...", 14f, R.color.muted).apply {
            gravity = Gravity.CENTER; setPadding(0, ui.dp(8), 0, ui.dp(8))
        }
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            visibility = View.GONE
        }
        col.addView(image, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        col.addView(status)
        val dlg = AlertDialog.Builder(this)
            .setTitle("Scan with any bank app")
            .setView(col)
            .setPositiveButton("Close", null)
            .create()
        dlg.show()
        var order: String? = null
        var ended = false
        val handlerRef = handler
        val tick = object : Runnable {
            override fun run() {
                val o = order ?: return
                Donate.check(o) { st ->
                    if (ended || !dlg.isShowing) return@check
                    when (st) {
                        "paid" -> {
                            ended = true
                            status.text = "Thank you. Payment received."
                            status.setTextColor(ui.col(R.color.ok))
                        }
                        else -> handlerRef.postDelayed(this, 3000)
                    }
                }
            }
        }
        Donate.request(amount) { r ->
            if (!dlg.isShowing) return@request
            r.onSuccess { qr ->
                order = qr.order
                image.setImageBitmap(qr.bitmap)
                image.visibility = View.VISIBLE
                status.text = "Valid for 5 minutes. This screen updates by itself once the payment goes through."
                dlg.setOnDismissListener {
                    ended = true
                    handlerRef.removeCallbacks(tick)
                }
                handlerRef.postDelayed(tick, 3000)
                handlerRef.postDelayed({
                    if (!ended) { status.text = "This QR has expired. Tap Support again for a new one." }
                }, Donate.QR_TTL * 1000L)
            }.onFailure { e ->
                status.text = "Could not get a QR code. Check your internet connection. (${e.message})"
                status.setTextColor(ui.col(R.color.bad))
            }
        }
    }

    /** Android Auto has no launcher icon on Android 10+, so fall back to its app info page. */
    private fun openAndroidAuto() {
        val launch = packageManager.getLaunchIntentForPackage(AA_PACKAGE)
        if (launch != null && open(launch)) return
        if (open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$AA_PACKAGE")))) {
            toast("Tap \"Additional settings in the app\" to open Android Auto")
            return
        }
        openUrl("https://play.google.com/store/apps/details?id=$AA_PACKAGE")
    }

    private fun openUrl(url: String) {
        if (!open(Intent(Intent.ACTION_VIEW, Uri.parse(url)))) toast("No app can open this link")
    }

    private fun open(i: Intent): Boolean = try {
        startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: ActivityNotFoundException) {
        false
    }

    /** The cable is already in but the session ended: reconnect without replugging, if Android allows it. */
    private fun reconnect() {
        val usb = getSystemService(USB_SERVICE) as UsbManager
        val acc = usb.accessoryList?.firstOrNull()
        when {
            acc == null -> toast("No cable detected. Plug the phone into the car.")
            !usb.hasPermission(acc) -> toast("Unplug and replug the cable, then choose Kemudi.")
            else -> LinkService.start(this, acc)
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private companion object {
        const val TAB_HOME = 0
        const val TAB_SETUP = 1
        const val TAB_HELP = 2
        const val TAB_SETTINGS = 3
        const val AA_PACKAGE = "com.google.android.projection.gearhead"
    }
}
