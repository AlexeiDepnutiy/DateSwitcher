package com.example.dateswitcher

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import android.content.pm.PackageManager
import android.content.Intent
import android.graphics.Typeface
import android.view.ViewGroup
import rikka.shizuku.Shizuku
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var appButton: Button
    private lateinit var secondsA: EditText
    private lateinit var secondsB: EditText
    private lateinit var repeats: EditText
    private var selectedPackage: String? = null
    private var selectedLabel: String = "Не выбрано"
    private val running = AtomicBoolean(false)
    private var worker: Thread? = null

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        runOnUiThread { status.text = if (grantResult == PackageManager.PERMISSION_GRANTED)
            "Shizuku разрешён. Можно запускать цикл." else "Доступ Shizuku не предоставлен." }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Shizuku.addRequestPermissionResultListener(permissionListener)
        buildUi()
        refreshShizuku()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 28, 24, 24)
        }
        fun label(s: String, bold: Boolean = false) = TextView(this).apply {
            text = s; textSize = if (bold) 21f else 15f
            if (bold) setTypeface(null, Typeface.BOLD)
            setPadding(0, 8, 0, 8)
        }
        root.addView(label("DateSwitcher", true))
        root.addView(label("Автоматическое переключение системной даты"))
        status = label("Проверка Shizuku…")
        root.addView(status)

        val shizuku = Button(this).apply {
            text = "Проверить / выдать доступ Shizuku"
            setOnClickListener {
                if (!Shizuku.pingBinder()) status.text = "Сначала запусти Shizuku и активируй его через беспроводную отладку."
                else if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED)
                    status.text = "Shizuku уже разрешён."
                else Shizuku.requestPermission(1001)
            }
        }
        root.addView(shizuku)

        appButton = Button(this).apply {
            text = "Выбрать приложение: $selectedLabel"
            setOnClickListener { chooseApp() }
        }
        root.addView(appButton)
        root.addView(label("Время на дате 01.01.2015 (секунды)"))
        secondsA = EditText(this).apply { setText("30"); inputType = 2 }
        root.addView(secondsA)
        root.addView(label("Время на дате 31.12.2037 (секунды)"))
        secondsB = EditText(this).apply { setText("30"); inputType = 2 }
        root.addView(secondsB)
        root.addView(label("Количество циклов (0 = бесконечно)"))
        repeats = EditText(this).apply { setText("0"); inputType = 2 }
        root.addView(repeats)

        root.addView(Button(this).apply {
            text = "СТАРТ"
            setOnClickListener { startCycle() }
        })
        root.addView(Button(this).apply {
            text = "СТОП и вернуть текущую дату"
            setOnClickListener { stopCycle(restore = true) }
        })
        root.addView(label("Важно: во время работы отключи «Автоматические дата и время» в настройках Android. При остановке приложение вернёт дату, сохранённую перед запуском."))
        val scroll = ScrollView(this).apply { addView(root) }
        setContentView(scroll)
    }

    private fun refreshShizuku() {
        status.text = when {
            !Shizuku.pingBinder() -> "Shizuku не запущен."
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> "Shizuku подключён и разрешён."
            else -> "Shizuku подключён, но ещё не выдано разрешение."
        }
    }

    private fun chooseApp() {
        val pm = packageManager
        val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            .filter { pm.getLaunchIntentForPackage(it.packageName) != null && it.packageName != packageName }
            .sortedBy { pm.getApplicationLabel(it).toString().lowercase() }
        val labels = apps.map { pm.getApplicationLabel(it).toString() }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Выбери приложение")
            .setItems(labels) { _, which ->
                selectedPackage = apps[which].packageName
                selectedLabel = labels[which]
                appButton.text = "Приложение: $selectedLabel"
            }.setNegativeButton("Отмена", null).show()
    }

    private fun sh(command: String): String {
        check(Shizuku.pingBinder()) { "Shizuku не запущен" }
        check(Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) { "Нет разрешения Shizuku" }
        val p = Shizuku.newProcess(arrayOf("sh", "-c", command), null, null)
        val out = p.inputStream.bufferedReader().readText()
        val err = p.errorStream.bufferedReader().readText()
        val code = p.waitFor()
        check(code == 0) { "Команда завершилась с кодом $code: $err $out" }
        return out
    }

    private fun setDate(date: LocalDate) {
        val zone = ZoneId.systemDefault()
        val instant = date.atStartOfDay(zone).toInstant().toEpochMilli()
        sh("cmd alarm set-time $instant")
    }

    private fun launchSelected() {
        val pkg = selectedPackage ?: error("Сначала выбери приложение")
        sh("monkey -p '$pkg' -c android.intent.category.LAUNCHER 1")
    }

    private fun startCycle() {
        if (running.get()) return
        val pkg = selectedPackage
        if (pkg == null) { status.text = "Сначала выбери приложение."; return }
        if (!Shizuku.pingBinder() || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            status.text = "Сначала запусти Shizuku и выдай разрешение."; return
        }
        val a = secondsA.text.toString().toLongOrNull()?.coerceAtLeast(1) ?: 30
        val b = secondsB.text.toString().toLongOrNull()?.coerceAtLeast(1) ?: 30
        val count = repeats.text.toString().toIntOrNull()?.coerceAtLeast(0) ?: 0
        val original = System.currentTimeMillis()
        running.set(true)
        worker = Thread {
            try {
                var i = 0
                while (running.get() && (count == 0 || i < count)) {
                    setDate(LocalDate.of(2015, 1, 1))
                    launchSelected()
                    sleepInterruptibly(a)
                    if (!running.get()) break
                    setDate(LocalDate.of(2037, 12, 31))
                    launchSelected()
                    sleepInterruptibly(b)
                    i++
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Ошибка: ${e.message}" }
            } finally {
                try { sh("cmd alarm set-time $original") } catch (_: Exception) {}
                running.set(false)
                runOnUiThread { status.text = "Цикл завершён. Исходная дата восстановлена." }
            }
        }.apply { start() }
        status.text = "Цикл запущен."
    }

    private fun sleepInterruptibly(seconds: Long) {
        var leftMillis = seconds * 1000L
        while (leftMillis > 0 && running.get()) {
            val slice = minOf(leftMillis, 250L)
            Thread.sleep(slice)
            leftMillis -= slice
        }
    }

    private fun stopCycle(restore: Boolean) {
        running.set(false)
        worker?.interrupt()
        status.text = "Остановка…"
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permissionListener)
        super.onDestroy()
    }
}
