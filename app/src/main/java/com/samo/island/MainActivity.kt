package com.samo.island

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/**
 * Settings, laid out like the phone's own: a main page of grouped cards, and a page for each feature.
 * Every page is this same activity, opened with [PAGE] naming which one to build.
 */
class MainActivity : Activity() {

    private val prefs by lazy { Prefs.get(this) }
    private lateinit var content: LinearLayout
    /** Things to update when coming back to the page (permission chips etc.). */
    private val refreshers = ArrayList<() -> Unit>()
    private val page by lazy { intent.getStringExtra(PAGE) ?: MAIN }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(if (isNight()) R.style.AppTheme_Night else R.style.AppTheme)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_page)
        content = findViewById(R.id.content)
        findViewById<View>(R.id.back).apply {
            visibility = if (page == MAIN) View.GONE else View.VISIBLE
            setOnClickListener { finish() }
        }
        when (page) {
            PERMS -> pagePerms()
            LOOK -> pageLook()
            GESTURES -> pageGestures()
            NOTIF -> pageNotif()
            CALLS -> pageCalls()
            BATTERY -> pageBattery()
            BUDS -> pageBuds()
            APPS -> pageApps()
            else -> pageMain()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshers.forEach { it() }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        refreshers.forEach { it() }
    }

    // ======================= pages =======================

    private fun pageMain() {
        header("الجزيرة الديناميكية", "إشعارات، موسيقى، مكالمات وخرائط حول الكاميرا")
        val hero = layoutInflater.inflate(R.layout.hero, content, false)
        content.addView(hero)
        refreshers += {
            val on = isAccessibilityOn()
            hero.findViewById<TextView>(R.id.heroText).text = if (on) "الجزيرة شغّالة" else "الجزيرة متوقفة"
            hero.findViewById<View>(R.id.heroDot).backgroundTintList = ColorStateList.valueOf(if (on) GREEN else RED)
            (hero.background?.mutate() as? GradientDrawable)?.setColor(prefs.getInt(Prefs.COLOR, Color.BLACK))
        }

        section("المظهر")
        segment(listOf(R.drawable.ic_auto to "تلقائي", R.drawable.ic_day to "نهاري", R.drawable.ic_night to "ليلي"),
            prefs.getInt(Prefs.THEME, 0)) { i ->
            prefs.edit().putInt(Prefs.THEME, i).apply()
            recreate()
        }

        section("التشغيل")
        card {
            val r = link(this, R.drawable.ic_shield, BLUE, "الأذونات", "الخدمة، الإشعارات، المكالمات، البطارية") { open(PERMS) }
            refreshers += {
                val missing = listOf(isAccessibilityOn(), isNotifAccessOn()).count { !it }
                chip(r.chip, missing == 0, "جاهزة", "ناقص $missing")
            }
        }

        section("الجزيرة")
        card {
            val look = link(this, R.drawable.ic_palette, PURPLE, "الشكل واللون", "اللون، الحجم والمكان") { open(LOOK) }
            refreshers += { look.value(Prefs.COLOR_NAMES[colorIndex()]) }
            link(this, R.drawable.ic_gesture, TEAL, "الحركات", "شو بيعمل الضغط والسحب") { open(GESTURES) }
        }

        section("شو بيطلع على الجزيرة")
        card {
            val n = link(this, R.drawable.ic_bell, RED, "الإشعارات", "الرد السريع، المدة، التطبيقات") { open(NOTIF) }
            refreshers += { n.value(onOff(Prefs.NOTIF)) }
            val c = link(this, R.drawable.ic_call, GREEN, "المكالمات", "رد أو رفض من الجزيرة") { open(CALLS) }
            refreshers += { c.value(onOff(Prefs.CALLS)) }
            link(this, R.drawable.ic_battery, ORANGE, "الشحن والبطارية", "حلقة الشحن، البطارية الضعيفة، اكتمال الشحن") { open(BATTERY) }
            val b = link(this, R.drawable.ic_headphones, BLUE, "السماعات", "لما توصل سماعات بلوتوث") { open(BUDS) }
            refreshers += { b.value(onOff(Prefs.BUDS)) }
        }
        card(top = 12f) {
            switch(this, R.drawable.ic_music, PINK, "الموسيقى", "الغلاف يدور والخطوط تتحرك", Prefs.MEDIA)
            switch(this, R.drawable.ic_nav_arrow, BLUE, "الخرائط", "السهم والمسافة ووقت الوصول", Prefs.NAV)
            switch(this, R.drawable.ic_timer, ORANGE, "المؤقت والساعة", "مؤقت، ساعة إيقاف، تسجيل", Prefs.TIMER)
            switch(this, R.drawable.ic_download, BLUE, "التحميلات والتقدّم", "تحميلات، رفع، طلبات توصيل", Prefs.PROGRESS)
            switch(this, R.drawable.ic_flashlight, GREY_TILE, "الكشاف", "إطفاء وتحكم بالإضاءة", Prefs.TORCH)
            switch(this, R.drawable.ic_vibrate, PURPLE, "وضع الرنين", "رنين، هزاز، صامت", Prefs.RINGER)
            switch(this, R.drawable.ic_camera, GREEN, "الكاميرا والمايك", "نقطة صغيرة لما تطبيق يستعملهم", Prefs.PRIVACY)
        }

        section("التطبيقات")
        card {
            val a = link(this, R.drawable.ic_apps, INDIGO, "اختيار التطبيقات", "مين بيطلع على الجزيرة") { open(APPS) }
            refreshers += {
                val n = prefs.getStringSet(Prefs.BLOCKED, emptySet())?.size ?: 0
                a.value(if (n == 0) "الكل" else "$n مخفي")
            }
        }

        section("سامسونج")
        card {
            link(this, R.drawable.ic_bell_off, GREY_TILE, "إيقاف جزيرة سامسونج", "حتى ما تطلع إشعاراتها فوق الجزيرة") {
                openSettings(Intent("android.settings.NOTIFICATION_SETTINGS"))
            }
        }
        note("بالصفحة اللي بتنفتح: أطفِ «الإشعارات المباشرة»، وخلّي نمط الإشعارات المنبثقة على «مختصر».")

        section("تجربة")
        card {
            link(this, R.drawable.ic_bell, INDIGO, "إشعار تجريبي", "رسالة وهمية لتشوف شكلها") { testNotif() }
            link(this, R.drawable.ic_bolt, GREEN, "شحن تجريبي", "حلقة الشحن بنسبة بطاريتك") { testCharge() }
        }

        footer()
    }

    private fun pagePerms() {
        header("الأذونات", "شو لازم تسمح للجزيرة لتشتغل")
        section("ضروري")
        card {
            val acc = link(this, R.drawable.ic_access, BLUE, "خدمة الجزيرة", "لترسم الجزيرة فوق الشاشة") {
                openSettings(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            val ntf = link(this, R.drawable.ic_bell, RED, "قراءة الإشعارات", "للرسائل والموسيقى والخرائط") {
                openSettings(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
            refreshers += {
                chip(acc.chip, isAccessibilityOn(), "مفعّلة", "متوقفة")
                chip(ntf.chip, isNotifAccessOn(), "مسموح", "غير مسموح")
            }
        }
        note("إذا كان التفعيل رمادياً: معلومات التطبيق ← ⋮ ← السماح بالإعدادات المقيّدة، ثم ارجع وفعّل.")
        section("إضافي")
        card {
            val calls = link(this, R.drawable.ic_call, GREEN, "الرد على المكالمات", "رد ورفض مباشرة من الجزيرة") { askCalls() }
            val bat = link(this, R.drawable.ic_battery, ORANGE, "البطارية", "منع النظام من إيقاف التطبيق") {
                openSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
            val bt = link(this, R.drawable.ic_headphones, BLUE, "البلوتوث", "اسم السماعات وبطاريتها") { askBluetooth() }
            refreshers += {
                chip(calls.chip, callsAllowed(), "مسموح", "غير مسموح")
                chip(bat.chip, batteryFree(), "بلا قيود", "مقيّدة")
                chip(bt.chip, bluetoothAllowed(), "مسموح", "غير مسموح")
            }
        }
    }

    private fun pageLook() {
        header("الشكل واللون", null)
        section("لون الجزيرة")
        card { swatches(this) }
        note("الكروت لما تكبر بتاخد نفس اللون، مع لمسة من لون التطبيق.")

        section("الشكل")
        card {
            switch(this, R.drawable.ic_island, PURPLE, "الجزيرة دائماً", "تبقى حول الكاميرا حتى لو ما في شي", Prefs.IDLE)
        }

        section("المكان والحجم")
        card {
            seek(this, "البعد عن أعلى الشاشة", Prefs.Y, Prefs.DEF_Y, 0, 60)
            seek(this, "يمين / يسار", Prefs.X, Prefs.DEF_X, -60, 60)
            seek(this, "العرض", Prefs.IW, Prefs.DEF_IW, 8, 200)
            seek(this, "الارتفاع", Prefs.IH, Prefs.DEF_IH, 8, 50)
            link(this, R.drawable.ic_tune, GREY_TILE, "رجّع الحجم والمكان الأصلي", null) {
                prefs.edit().remove(Prefs.Y).remove(Prefs.X).remove(Prefs.IW).remove(Prefs.IH).apply()
                recreate()
            }.noArrow()
        }
    }

    private fun pageGestures() {
        header("الحركات", "كيف تتعامل مع الجزيرة")
        section("وهي صغيرة")
        card {
            info(this, R.drawable.ic_gesture, BLUE, "ضغطة", "بتكبر الجزيرة وبتبيّن كل شي مفتوح كروت ورا بعض")
            info(this, R.drawable.ic_gesture, PURPLE, "ضغطة مطوّلة", "بتفتح التطبيق")
            info(this, R.drawable.ic_reply, TEAL, "سحب لليسار", "الشغلة الجاية، وإذا كانت مخفية بترجع")
            info(this, R.drawable.ic_reply, ORANGE, "سحب لليمين", "الشغلة اللي قبل، ومن أول وحدة بتخفي الجزيرة")
            info(this, R.drawable.ic_bell_off, RED, "سحب لفوق", "بيشيل الإشعار اللي قدّام")
            info(this, R.drawable.ic_apps, INDIGO, "الفقاعة جنب الجزيرة", "كبسة عليها بتبدّل للشغلة اللي فيها")
        }
        section("وهي كبيرة")
        card {
            info(this, R.drawable.ic_gesture, BLUE, "سحب لفوق ولتحت", "بتقلّب بين الكروت")
            info(this, R.drawable.ic_reply, GREEN, "زر «رد»", "بتكتب الرد من الجزيرة بدون ما تفتح التطبيق")
            info(this, R.drawable.ic_gesture, GREY_TILE, "ضغطة برّا الجزيرة", "بترجعها صغيرة")
        }
    }

    private fun pageNotif() {
        header("الإشعارات", null)
        master(Prefs.NOTIF)
        section("الرسائل")
        card {
            switch(this, R.drawable.ic_reply, GREEN, "الرد السريع", "زر «رد» على الرسائل وهي كبيرة", Prefs.REPLY)
            seek(this, "مدة ظهور الإشعار", Prefs.NOTIF_SECS, Prefs.DEF_NOTIF_SECS, 3, 10) { "$it ث" }
        }
        note("الرسائل الطويلة بتضل شوي أكتر لتلحق تقراها.")
        section("التطبيقات")
        card {
            link(this, R.drawable.ic_apps, INDIGO, "اختيار التطبيقات", "مين بيطلع على الجزيرة") { open(APPS) }
        }
    }

    private fun pageCalls() {
        header("المكالمات", null)
        master(Prefs.CALLS)
        card(top = 20f) {
            val r = link(this, R.drawable.ic_call, GREEN, "الرد من الجزيرة", "يسمح للجزيرة ترد وترفض المكالمة") { askCalls() }
            refreshers += { chip(r.chip, callsAllowed(), "مسموح", "غير مسموح") }
        }
        note("المكالمة بتطلع على الجزيرة بس لما تكون عم تستعمل الموبايل. إذا الشاشة مطفية أو مقفولة، بتطلع شاشة الاتصال العادية.")
    }

    private fun pageBattery() {
        header("الشحن والبطارية", null)
        section("الشحن")
        card {
            switch(this, R.drawable.ic_bolt, GREEN, "حلقة الشحن", "خط أخضر حوالين الجزيرة لما تحط الشاحن", Prefs.CHARGE)
        }
        section("البطارية الضعيفة")
        card {
            switch(this, R.drawable.ic_battery, RED, "تنبيه البطارية الضعيفة", null, Prefs.BATT_LOW)
            seek(this, "نبّهني عند", Prefs.BATT_LOW_AT, Prefs.DEF_LOW_AT, 5, 30) { "$it%" }
        }
        section("اكتمال الشحن")
        card {
            switch(this, R.drawable.ic_battery, GREEN, "تنبيه اكتمال الشحن", null, Prefs.BATT_FULL)
        }
        val levels = intArrayOf(80, 90, 100)
        segment(levels.map { null to "$it%" }, levels.indexOf(prefs.getInt(Prefs.BATT_FULL_AT, Prefs.DEF_FULL_AT)).coerceAtLeast(0),
            top = 10f) { i -> prefs.edit().putInt(Prefs.BATT_FULL_AT, levels[i]).apply() }
        note("اختار 80% إذا بتحب تحمي البطارية من الشحن الكامل.")
    }

    private fun pageBuds() {
        header("السماعات", null)
        master(Prefs.BUDS)
        card(top = 20f) {
            val r = link(this, R.drawable.ic_headphones, BLUE, "إذن البلوتوث", "لتعرف الجزيرة اسم السماعات وبطاريتها") { askBluetooth() }
            refreshers += { chip(r.chip, bluetoothAllowed(), "مسموح", "غير مسموح") }
        }
        note("نسبة البطارية بتطلع إذا السماعات بتبعتها للموبايل (أغلب سماعات سامسونج وآبل وغيرها).")
    }

    private fun pageApps() {
        header("اختيار التطبيقات", "اللي بتطفيه ما بيطلع شي منه على الجزيرة")
        val search = EditText(this).apply {
            hint = "ابحث عن تطبيق"
            textSize = 15f
            setTextColor(attr(R.attr.textMain))
            setHintTextColor(attr(R.attr.textSub))
            background = GradientDrawable().apply { setColor(attr(R.attr.segBg)); cornerRadius = dp(14f) }
            setPadding(dp(16f).toInt(), dp(12f).toInt(), dp(16f).toInt(), dp(12f).toInt())
            isSingleLine = true
        }
        content.addView(search, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(20f).toInt() })
        // Turn everything on / off in one go, then pick the few that differ.
        val bulk = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun bulkButton(label: String, color: Int) = TextView(this).apply {
            text = label
            textSize = 14f
            gravity = Gravity.CENTER
            paint.isFakeBoldText = true
            setTextColor(color)
            background = GradientDrawable().apply {
                cornerRadius = dp(14f)
                setColor(Color.argb(36, Color.red(color), Color.green(color), Color.blue(color)))
            }
            alpha = 0.4f   // until the list has loaded
        }
        val allOn = bulkButton("تفعيل الكل", BLUE)
        val allOff = bulkButton("إلغاء الكل", RED)
        bulk.addView(allOn, LinearLayout.LayoutParams(0, dp(44f).toInt(), 1f))
        bulk.addView(allOff, LinearLayout.LayoutParams(0, dp(44f).toInt(), 1f).apply { marginStart = dp(10f).toInt() })
        content.addView(bulk, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12f).toInt() })
        val count = section("")
        val list = card {}
        list.addView(TextView(this).apply {
            text = "عم يحمّل التطبيقات…"
            setTextColor(attr(R.attr.textSub))
            setPadding(dp(18f).toInt(), dp(18f).toInt(), dp(18f).toInt(), dp(18f).toInt())
        })

        Thread {
            val pm = packageManager
            val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.activityInfo.packageName }.distinct().filter { it != packageName }
                .mapNotNull { pkg ->
                    try {
                        val ai = pm.getApplicationInfo(pkg, 0)
                        Triple(pkg, pm.getApplicationLabel(ai).toString(), pm.getApplicationIcon(ai))
                    } catch (e: Exception) {
                        null
                    }
                }.sortedBy { it.second.lowercase() }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                fun show(filter: String) {
                    list.removeAllViews()
                    val shown = apps.filter { filter.isEmpty() || it.second.contains(filter, ignoreCase = true) }
                    count.text = "التطبيقات (${shown.size})"
                    shown.forEach { (pkg, label, icon) ->
                        val r = row(list)
                        r.tile.setImageDrawable(icon)
                        r.tile.background = null
                        r.tile.setPadding(0, 0, 0, 0)
                        r.title.text = label
                        r.chev.visibility = View.GONE
                        r.sw.visibility = View.VISIBLE
                        r.sw.isChecked = !Prefs.blocked(this, pkg)
                        r.sw.setOnCheckedChangeListener { _, on ->
                            val set = HashSet(prefs.getStringSet(Prefs.BLOCKED, emptySet()) ?: emptySet())
                            if (on) set.remove(pkg) else set.add(pkg)
                            prefs.edit().putStringSet(Prefs.BLOCKED, set).apply()
                        }
                        r.view.setOnClickListener { r.sw.toggle() }
                    }
                }
                show("")
                allOn.alpha = 1f; allOff.alpha = 1f
                allOn.setOnClickListener {
                    prefs.edit().putStringSet(Prefs.BLOCKED, emptySet()).apply()
                    show(search.text?.toString()?.trim().orEmpty())
                }
                allOff.setOnClickListener {
                    prefs.edit().putStringSet(Prefs.BLOCKED, apps.map { it.first }.toSet()).apply()
                    show(search.text?.toString()?.trim().orEmpty())
                }
                search.addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                    override fun afterTextChanged(s: Editable?) = show(s?.toString()?.trim().orEmpty())
                })
            }
        }.start()
    }

    // ======================= building blocks =======================

    private class Row(val view: View, val tile: ImageView, val title: TextView, val sub: TextView,
                      val chip: TextView, val valueView: TextView, val sw: Switch, val chev: ImageView) {
        fun value(t: String) { valueView.text = t; valueView.visibility = View.VISIBLE }
        fun noArrow() { chev.visibility = View.GONE }
    }

    private fun header(title: String, sub: String?) {
        findViewById<TextView>(R.id.pageTitle).text = title
        findViewById<TextView>(R.id.pageSub).apply {
            text = sub ?: ""
            visibility = if (sub == null) View.GONE else View.VISIBLE
        }
    }

    private fun section(title: String): TextView {
        val t = TextView(this, null, 0, R.style.Section).apply { text = title }
        content.addView(t, LinearLayout.LayoutParams(MATCH, WRAP).apply {
            topMargin = dp(28f).toInt(); bottomMargin = dp(8f).toInt()
        })
        return t
    }

    private fun note(text: String) {
        content.addView(TextView(this, null, 0, R.style.Note).apply { this.text = text },
            LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8f).toInt() })
    }

    private fun card(top: Float = 0f, build: LinearLayout.() -> Unit): LinearLayout {
        val c = LinearLayout(this, null, 0, R.style.Card).apply { orientation = LinearLayout.VERTICAL }
        content.addView(c, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(top).toInt() })
        c.build()
        return c
    }

    /** Adds [v] to the card, with a thin line between it and the one before. */
    private fun addToCard(card: LinearLayout, v: View, lineStart: Float = 62f) {
        if (card.childCount > 0) {
            card.addView(View(this).apply { setBackgroundColor(attr(R.attr.lineColor)) },
                LinearLayout.LayoutParams(MATCH, 1).apply { marginStart = dp(lineStart).toInt() })
        }
        card.addView(v)
    }

    private fun row(card: LinearLayout): Row {
        val v = layoutInflater.inflate(R.layout.row_link, card, false)
        styleSwitch(v.findViewById(R.id.sw))
        addToCard(card, v)
        return Row(v, v.findViewById(R.id.tile), v.findViewById(R.id.title), v.findViewById(R.id.sub),
            v.findViewById(R.id.chip), v.findViewById(R.id.value), v.findViewById(R.id.sw), v.findViewById(R.id.chev))
    }

    private fun Row.fill(icon: Int, color: Int, title: String, sub: String?) {
        tile.setImageResource(icon)
        tile.backgroundTintList = ColorStateList.valueOf(color)
        this.title.text = title
        if (sub != null) { this.sub.text = sub; this.sub.visibility = View.VISIBLE }
    }

    /** A line that opens something. */
    private fun link(card: LinearLayout, icon: Int, color: Int, title: String, sub: String?, click: () -> Unit): Row {
        val r = row(card)
        r.fill(icon, color, title, sub)
        r.view.setOnClickListener { click() }
        return r
    }

    /** A line that only explains something. */
    private fun info(card: LinearLayout, icon: Int, color: Int, title: String, sub: String) {
        val r = row(card)
        r.fill(icon, color, title, sub)
        r.chev.visibility = View.GONE
        r.view.isClickable = false
        r.view.background = null
    }

    /** A line with an on / off switch saved under [key]. */
    private fun switch(card: LinearLayout, icon: Int, color: Int, title: String, sub: String?, key: String) {
        val r = row(card)
        r.fill(icon, color, title, sub)
        r.chev.visibility = View.GONE
        r.sw.visibility = View.VISIBLE
        r.sw.isChecked = prefs.getBoolean(key, true)
        r.sw.setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(key, on).apply() }
        r.view.setOnClickListener { r.sw.toggle() }
    }

    /** Big on / off card at the top of a feature's page, like the phone's own settings. */
    private fun master(key: String) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20f).toInt(), 0, dp(16f).toInt(), 0)
            minimumHeight = dp(64f).toInt()
        }
        val label = TextView(this).apply { textSize = 17f; paint.isFakeBoldText = true }
        val sw = Switch(this)
        box.addView(label, LinearLayout.LayoutParams(0, WRAP, 1f))
        box.addView(sw)
        content.addView(box, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(22f).toInt() })
        fun paint(on: Boolean) {
            label.text = if (on) "مفعّل" else "متوقف"
            label.setTextColor(if (on) Color.WHITE else attr(R.attr.textMain))
            box.background = GradientDrawable().apply {
                cornerRadius = dp(22f)
                setColor(if (on) BLUE else attr(R.attr.cardBg))
            }
            // On the blue card the switch turns white with a blue knob, so it still stands out.
            styleSwitch(sw, onBlue = on)
        }
        sw.isChecked = prefs.getBoolean(key, true)
        paint(sw.isChecked)
        sw.setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean(key, on).apply(); paint(on) }
        box.setOnClickListener { sw.toggle() }
    }

    /**
     * Our own switch look, the same in day and night: blue track when on, grey when off, white knob.
     * (The phone's default dark-mode switch is grey both ways.)
     */
    private fun styleSwitch(sw: Switch, onBlue: Boolean = false) {
        val off = if (isNight()) Color.parseColor("#FF48484A") else Color.parseColor("#FFD1D1D6")
        fun pill(c: Int) = GradientDrawable().apply {
            setColor(c); cornerRadius = dp(15f); setSize(dp(52f).toInt(), dp(30f).toInt())
        }
        sw.trackDrawable = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_checked), pill(if (onBlue) Color.WHITE else BLUE))
            addState(intArrayOf(), pill(off))
        }
        val knob = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (onBlue) BLUE else Color.WHITE)
            setSize(dp(24f).toInt(), dp(24f).toInt())
        }
        sw.thumbDrawable = InsetDrawable(knob, dp(3f).toInt())
        sw.thumbTintList = null
        sw.trackTintList = null
        sw.switchMinWidth = dp(52f).toInt()
        sw.showText = false
    }

    private fun seek(card: LinearLayout, title: String, key: String, def: Int, min: Int, max: Int,
                     fmt: (Int) -> String = { it.toString() }) {
        val v = layoutInflater.inflate(R.layout.row_seek, card, false)
        addToCard(card, v, lineStart = 18f)
        v.findViewById<TextView>(R.id.title).text = title
        val value = v.findViewById<TextView>(R.id.value)
        val seek = v.findViewById<SeekBar>(R.id.seek)
        val cur = prefs.getInt(key, def).coerceIn(min, max)
        seek.max = max - min
        seek.progress = cur - min
        value.text = fmt(cur)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, progress: Int, fromUser: Boolean) {
                val x = progress + min
                value.text = fmt(x)
                if (fromUser) prefs.edit().putInt(key, x).apply()
            }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
    }

    /** Segmented control (pick one of a few). */
    private fun segment(options: List<Pair<Int?, String>>, selected: Int, top: Float = 0f, pick: (Int) -> Unit) {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundResource(R.drawable.seg_bg)
            val p = dp(4f).toInt()
            setPadding(p, p, p, p)
        }
        content.addView(bar, LinearLayout.LayoutParams(MATCH, dp(46f).toInt()).apply { topMargin = dp(top).toInt() })
        val size = dp(18f).toInt()
        val views = options.map { (icon, label) ->
            TextView(this).apply {
                text = label
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(attr(R.attr.textMain))
                if (icon != null) {
                    val d = getDrawable(icon)!!.mutate()
                    d.setTint(attr(R.attr.textMain))
                    d.setBounds(0, 0, size, size)
                    setCompoundDrawablesRelative(d, null, null, null)
                    compoundDrawablePadding = dp(6f).toInt()
                    // Keep icon + word together in the middle.
                    post {
                        val w = size + compoundDrawablePadding + paint.measureText(label).toInt()
                        gravity = Gravity.CENTER_VERTICAL or Gravity.START
                        setPaddingRelative(((width - w) / 2).coerceAtLeast(0), 0, 0, 0)
                    }
                }
                bar.addView(this, LinearLayout.LayoutParams(0, MATCH, 1f))
            }
        }
        fun mark(sel: Int) = views.forEachIndexed { i, t ->
            val on = i == sel
            t.setBackgroundResource(if (on) R.drawable.seg_sel else 0)
            t.elevation = if (on) dp(2f) else 0f
            t.alpha = if (on) 1f else 0.6f
            t.paint.isFakeBoldText = on
            t.invalidate()
        }
        mark(selected)
        views.forEachIndexed { i, t -> t.setOnClickListener { mark(i); pick(i) } }
    }

    /** Round colour samples for the island; the chosen one has a ring and a tick. */
    private fun swatches(card: LinearLayout) {
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f).toInt(), dp(16f).toInt(), dp(14f).toInt(), dp(12f).toInt())
        }
        card.addView(grid)
        val name = TextView(this).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(attr(R.attr.textSub))
        }
        val cells = ArrayList<FrameLayout>()
        fun mark(sel: Int) {
            cells.forEachIndexed { i, f ->
                f.getChildAt(1).visibility = if (i == sel) View.VISIBLE else View.GONE
                (f.getChildAt(0).background as GradientDrawable)
                    .setStroke(if (i == sel) dp(3f).toInt() else dp(1f).toInt(), if (i == sel) BLUE else attr(R.attr.lineColor))
            }
            name.text = Prefs.COLOR_NAMES[sel]
        }
        Prefs.COLORS.toList().chunked(4).forEachIndexed { r, chunk ->
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            grid.addView(line, LinearLayout.LayoutParams(MATCH, WRAP).apply { if (r > 0) topMargin = dp(12f).toInt() })
            chunk.forEachIndexed { j, color ->
                val idx = r * 4 + j
                val cell = FrameLayout(this)
                cell.addView(View(this).apply {
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
                }, FrameLayout.LayoutParams(dp(46f).toInt(), dp(46f).toInt(), Gravity.CENTER))
                cell.addView(ImageView(this).apply {
                    setImageResource(R.drawable.ic_check)
                    imageTintList = ColorStateList.valueOf(Color.WHITE)
                }, FrameLayout.LayoutParams(dp(22f).toInt(), dp(22f).toInt(), Gravity.CENTER))
                cell.setOnClickListener {
                    prefs.edit().putInt(Prefs.COLOR, color).apply()
                    mark(idx)
                }
                cells += cell
                line.addView(cell, LinearLayout.LayoutParams(0, dp(52f).toInt(), 1f))
            }
        }
        grid.addView(name, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12f).toInt() })
        mark(colorIndex())
    }

    private fun footer() {
        val v = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "" }
        content.addView(TextView(this, null, 0, R.style.Note).apply {
            text = "الجزيرة الديناميكية · الإصدار $v"
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(30f).toInt() })
    }

    /** Green / red status pill. */
    private fun chip(t: TextView, ok: Boolean, yes: String, no: String) {
        val c = if (ok) GREEN else RED
        t.visibility = View.VISIBLE
        t.text = if (ok) yes else no
        t.setTextColor(c)
        t.backgroundTintList = ColorStateList.valueOf(Color.argb(40, Color.red(c), Color.green(c), Color.blue(c)))
    }

    // ======================= actions =======================

    private fun open(p: String) = startActivity(Intent(this, MainActivity::class.java).putExtra(PAGE, p))

    private fun openSettings(i: Intent) {
        try {
            startActivity(i)
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun appInfo() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))

    private fun askCalls() {
        if (callsAllowed()) openSettings(appInfo())
        else requestPermissions(arrayOf(Manifest.permission.ANSWER_PHONE_CALLS), 1)
    }

    private fun askBluetooth() {
        if (bluetoothAllowed()) openSettings(appInfo())
        else if (Build.VERSION.SDK_INT >= 31) requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 2)
    }

    private fun testNotif() {
        if (!checkRunning()) return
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
    }

    private fun testCharge() {
        if (!checkRunning()) return
        val bm = getSystemService(BATTERY_SERVICE) as BatteryManager
        IslandBus.post(IslandEvent.Charging(bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY), true))
    }

    private fun checkRunning(): Boolean {
        if (!IslandBus.serviceRunning) {
            Toast.makeText(this, "فعّل خدمة الجزيرة أولاً", Toast.LENGTH_SHORT).show()
            return false
        }
        return true
    }

    // ======================= state =======================

    private fun isNight(): Boolean = when (prefs.getInt(Prefs.THEME, 0)) {
        1 -> false
        2 -> true
        else -> (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    private fun colorIndex() = Prefs.COLORS.indexOf(prefs.getInt(Prefs.COLOR, Color.BLACK)).coerceAtLeast(0)

    private fun onOff(key: String) = if (prefs.getBoolean(key, true)) "مفعّل" else "متوقف"

    private fun callsAllowed() =
        checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED

    private fun bluetoothAllowed() = Build.VERSION.SDK_INT < 31 ||
        checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun batteryFree() = (getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)

    private fun isAccessibilityOn(): Boolean {
        val list = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return list.split(':').any { it.startsWith("$packageName/") && it.endsWith("IslandService") }
    }

    private fun isNotifAccessOn(): Boolean {
        val list = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        return list.split(':').any { it.startsWith("$packageName/") }
    }

    private fun attr(id: Int): Int {
        val tv = TypedValue()
        theme.resolveAttribute(id, tv, true)
        return tv.data
    }

    private fun dp(v: Float) = v * resources.displayMetrics.density

    companion object {
        const val PAGE = "page"
        private const val MAIN = "main"
        private const val PERMS = "perms"
        private const val LOOK = "look"
        private const val GESTURES = "gestures"
        private const val NOTIF = "notif"
        private const val CALLS = "calls"
        private const val BATTERY = "battery"
        private const val BUDS = "buds"
        private const val APPS = "apps"

        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

        private val GREEN = Color.parseColor("#FF30D158")
        private val RED = Color.parseColor("#FFFF453A")
        private val BLUE = Color.parseColor("#FF0A84FF")
        private val ORANGE = Color.parseColor("#FFFF9F0A")
        private val PINK = Color.parseColor("#FFFF375F")
        private val PURPLE = Color.parseColor("#FFBF5AF2")
        private val INDIGO = Color.parseColor("#FF5E5CE6")
        private val TEAL = Color.parseColor("#FF30B0C7")
        private val GREY_TILE = Color.parseColor("#FF8E8E93")
    }
}
