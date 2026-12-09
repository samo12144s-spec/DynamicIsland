package com.samo.island

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.os.BatteryManager
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val prefs by lazy { Prefs.get(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(if (isNight()) R.style.AppTheme_Night else R.style.AppTheme)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindTheme()

        click(R.id.btnAcc) { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        click(R.id.btnNotif) { open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        click(R.id.btnCalls) {
            if (callsAllowed()) open(appInfo())
            else requestPermissions(arrayOf(Manifest.permission.ANSWER_PHONE_CALLS), 1)
        }
        click(R.id.btnBattery) { open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        // Samsung's notification page (pop-up style, Live notifications); general settings as a fallback.
        click(R.id.btnSamsung) { open(Intent("android.settings.NOTIFICATION_SETTINGS")) }

        bindSeek(R.id.seekY, R.id.valY, Prefs.Y, Prefs.DEF_Y, 0, 60)
        bindSeek(R.id.seekX, R.id.valX, Prefs.X, Prefs.DEF_X, -60, 60)
        bindSeek(R.id.seekW, R.id.valW, Prefs.IW, Prefs.DEF_IW, 8, 200)
        bindSeek(R.id.seekH, R.id.valH, Prefs.IH, Prefs.DEF_IH, 8, 50)

        bindSwitch(R.id.swIdle, Prefs.IDLE)
        bindSwitch(R.id.swNotif, Prefs.NOTIF)
        bindSwitch(R.id.swMedia, Prefs.MEDIA)
        bindSwitch(R.id.swCharge, Prefs.CHARGE)
        bindSwitch(R.id.swTorch, Prefs.TORCH)
        bindSwitch(R.id.swNav, Prefs.NAV)

        click(R.id.btnTestNotif) {
            if (!checkRunning()) return@click
            // A pretend message, straight to the island (no real notification is posted).
            val logo = applicationInfo.loadIcon(packageManager)
            IslandBus.post(
                IslandEvent.Notif(
                    title = "أحمد",
                    text = "وصلت؟ أنا ناطرك قدام الباب من ربع ساعة، انزل بسرعة 👋",
                    icon = logo, intent = null, pkg = packageName,
                    app = getString(R.string.app_name), appIcon = logo, color = Accent.fromIcon(logo),
                )
            )
            moveTaskToBack(true)   // go home so the island is easy to see
        }
        click(R.id.btnTestCharge) {
            if (!checkRunning()) return@click
            val bm = getSystemService(BATTERY_SERVICE) as BatteryManager
            IslandBus.post(IslandEvent.Charging(bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY), true))
            moveTaskToBack(true)
        }
    }

    // ---------- Day / night ----------

    private fun isNight(): Boolean = when (prefs.getInt(Prefs.THEME, 0)) {
        1 -> false
        2 -> true
        else -> (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    private fun bindTheme() {
        val ids = intArrayOf(R.id.themeAuto, R.id.themeDay, R.id.themeNight)
        val cur = prefs.getInt(Prefs.THEME, 0)
        val size = (18 * resources.displayMetrics.density).toInt()
        ids.forEachIndexed { i, id ->
            val t = findViewById<TextView>(id)
            // Small icon next to the word.
            t.compoundDrawablesRelative[0]?.let { d -> d.setBounds(0, 0, size, size); t.setCompoundDrawablesRelative(d, null, null, null) }
            // Keep icon + word together in the middle of the segment.
            t.post {
                val content = size + t.compoundDrawablePadding + t.paint.measureText(t.text.toString()).toInt()
                val side = ((t.width - content) / 2).coerceAtLeast(0)
                t.gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
                t.setPaddingRelative(side, 0, 0, 0)
            }
            val on = i == cur
            t.setBackgroundResource(if (on) R.drawable.seg_sel else 0)
            t.elevation = if (on) 2f * resources.displayMetrics.density else 0f
            t.alpha = if (on) 1f else 0.6f
            t.paint.isFakeBoldText = on
            t.setOnClickListener {
                if (i == prefs.getInt(Prefs.THEME, 0)) return@setOnClickListener
                prefs.edit().putInt(Prefs.THEME, i).apply()
                recreate()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val acc = isAccessibilityOn()
        chip(R.id.statusAcc, acc, "مفعّلة", "متوقفة")
        chip(R.id.statusNotif, isNotifAccessOn(), "مسموح", "غير مسموح")
        chip(R.id.statusBattery, batteryFree(), "بلا قيود", "مقيّدة")
        updateCallStatus()
        // The little island at the top tells at a glance whether it's working.
        findViewById<TextView>(R.id.heroText).text = if (acc) "الجزيرة شغّالة" else "الجزيرة متوقفة"
        findViewById<View>(R.id.heroDot).backgroundTintList = ColorStateList.valueOf(if (acc) GREEN else RED)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        updateCallStatus()
    }

    private fun updateCallStatus() = chip(R.id.statusCalls, callsAllowed(), "مسموح", "غير مسموح")

    private fun callsAllowed() =
        checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED

    private fun batteryFree() = (getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)

    private fun appInfo() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName"))

    /** Coloured status pill: green when on, red when off. */
    private fun chip(id: Int, ok: Boolean, yes: String, no: String) {
        val c = if (ok) GREEN else RED
        findViewById<TextView>(id).apply {
            text = if (ok) yes else no
            setTextColor(c)
            backgroundTintList = ColorStateList.valueOf(Color.argb(40, Color.red(c), Color.green(c), Color.blue(c)))
        }
    }

    private fun click(id: Int, action: () -> Unit) = findViewById<View>(id).setOnClickListener { action() }

    private fun checkRunning(): Boolean {
        if (!IslandBus.serviceRunning) {
            Toast.makeText(this, "فعّل خدمة الجزيرة أولاً", Toast.LENGTH_SHORT).show()
            return false
        }
        return true
    }

    private fun isAccessibilityOn(): Boolean {
        val list = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return list.split(':').any {
            it.startsWith("$packageName/") && it.endsWith("IslandService")
        }
    }

    private fun isNotifAccessOn(): Boolean {
        val list = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        return list.split(':').any { it.startsWith("$packageName/") }
    }

    private fun open(i: Intent) {
        try {
            startActivity(i)
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun bindSeek(seekId: Int, valueId: Int, key: String, def: Int, min: Int, max: Int) {
        val seek = findViewById<SeekBar>(seekId)
        val value = findViewById<TextView>(valueId)
        val cur = prefs.getInt(key, def).coerceIn(min, max)
        seek.max = max - min
        seek.progress = cur - min
        value.text = cur.toString()
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, progress: Int, fromUser: Boolean) {
                val v = progress + min
                value.text = v.toString()
                if (fromUser) prefs.edit().putInt(key, v).apply()
            }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
    }

    @Suppress("DEPRECATION")
    private fun bindSwitch(id: Int, key: String) {
        val sw = findViewById<Switch>(id)
        sw.isChecked = prefs.getBoolean(key, true)
        sw.setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean(key, checked).apply() }
    }

    private companion object {
        val GREEN = Color.parseColor("#FF30D158")
        val RED = Color.parseColor("#FFFF453A")
    }
}
