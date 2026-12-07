package com.example.dateswitcher

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo as Node
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

class DateService : AccessibilityService() {
    companion object { var instance: DateService? = null; private set }
    private val h = Handler(Looper.getMainLooper())
    private var panel: LinearLayout? = null
    private var info: TextView? = null
    private var next: Button? = null
    private var pkg = ""
    private var delay = 1000L
    private var target = LocalDate.of(2015,1,1)
    private var original = LocalDate.now()
    private var auto = true
    private var mode = 0 // 0 stopped, 1 changing, 2 first app, 3 waiting, 4 restoring
    private var attempts = 0
    private var restoringAuto = false
    private val ticker = Runnable { tick() }
    override fun onServiceConnected() { instance = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() { h.removeCallbacksAndMessages(null); mode = 0; removePanel() }
    override fun onDestroy() { onInterrupt(); instance = null; super.onDestroy() }
    fun begin(app: String, seconds: Int) {
        if (mode != 0) return
        pkg = app; delay = seconds * 1000L; original = LocalDate.now()
        auto = Settings.Global.getInt(contentResolver, Settings.Global.AUTO_TIME, 1) == 1
        showPanel(); change(LocalDate.of(2015,1,1))
    }
    private fun showPanel() {
        if(panel != null) return
        val p = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xE6222222.toInt()); setPadding(8,4,8,4) }
        info = TextView(this).apply { setTextColor(-1); textSize = 12f }; p.addView(info)
        next = Button(this).apply { text = "Продолжить"; isEnabled = false; setOnClickListener { if(mode == 3) change(LocalDate.of(2015,1,1)) } }; p.addView(next)
        p.addView(Button(this).apply { text = "Стоп"; setOnClickListener { stopCycle() } })
        val params = WindowManager.LayoutParams(-2,-2,WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.END }
        getSystemService(WindowManager::class.java).addView(p,params); panel = p
    }
    private fun removePanel() { panel?.let { runCatching { getSystemService(WindowManager::class.java).removeView(it) } }; panel = null; info = null; next = null }
    private fun status(s:String) { info?.text = s }
    private fun schedule(ms:Long = 350) { h.removeCallbacks(ticker); h.postDelayed(ticker,ms) }
    private fun openSettings() {
        startActivity(Intent(Settings.ACTION_DATE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    private fun change(date:LocalDate) {
        target = date; mode = 1; attempts = 0; next?.isEnabled = false
        status("Дата: $date"); openSettings(); schedule(850)
    }
    fun stopCycle() {
        if(mode == 0) return
        h.removeCallbacksAndMessages(null); mode = 4; attempts = 0; restoringAuto = auto; target = original
        next?.isEnabled = false; status("Восстановление даты"); openSettings(); schedule(850)
    }
    private fun finish() { mode = 0; h.removeCallbacksAndMessages(null); removePanel(); startActivity(Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    private fun launch() {
        val intent = packageManager.getLaunchIntentForPackage(pkg)
        if(intent == null) { status("Приложение недоступно"); stopCycle(); return }
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        if(target.year == 2015) { mode = 2; status("2015"); schedule(delay) }
        else { mode = 3; status("2037: нажми Продолжить"); next?.isEnabled = true }
    }
    private fun nodes(root:Node):List<Node> {
        val out = ArrayList<Node>(); val q = ArrayDeque<Node>(); q.add(root)
        while(q.isNotEmpty() && out.size < 1800) { val n=q.removeFirst(); out.add(n); for(i in 0 until n.childCount) n.getChild(i)?.let { q.add(it) } }
        return out
    }
    private fun txt(n:Node) = (n.text?.toString() ?: "").trim()
    private fun desc(n:Node) = (n.contentDescription?.toString() ?: "").trim()
    private fun id(n:Node) = n.viewIdResourceName?.substringAfterLast('/') ?: ""
    private fun click(n:Node):Boolean {
        var p:Node? = n
        repeat(5) { val x=p ?: return@repeat; if(x.isClickable && x.isEnabled && x.performAction(Node.ACTION_CLICK)) return true; p=x.parent }
        val r=Rect(); n.getBoundsInScreen(r); if(r.isEmpty || !n.isVisibleToUser) return false
        val path=Path().apply { moveTo(r.exactCenterX(),r.exactCenterY()) }
        return dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path,0,60)).build(),null,null)
    }
    private fun same(n:Node,vararg labels:String) = labels.any { txt(n).equals(it,true) || desc(n).equals(it,true) }
    private fun tick() {
        if(mode==2) { change(LocalDate.of(2037,12,31)); return }
        if(mode!=1 && mode!=4) return
        val automatic = Settings.Global.getInt(contentResolver,Settings.Global.AUTO_TIME,1)==1
        if(mode==4 && restoringAuto && automatic) { finish(); return }
        if(!automatic && !restoringAuto && LocalDate.now()==target) { if(mode==4) finish() else launch(); return }
        val root=rootInActiveWindow
        if(root==null || root.packageName?.toString()!="com.android.settings") { schedule(800); return }
        val ns=nodes(root).filter { it.isVisibleToUser && it.isEnabled }
        val autoRow=ns.firstOrNull { same(it,"Automatic date and time","Automatic date & time","Автоматическая дата и время","Автоматическая установка даты и времени","Автонастройка даты и времени","Automaatne kuupäev ja kellaaeg") || id(it)=="auto_time" }
        if((mode==4 && restoringAuto && !automatic) || (mode==1 && automatic)) {
            if(autoRow!=null && attempts<100) click(autoRow)
            else status("Переключи автоматическую дату вручную")
            attempts++; schedule(700); return
        }
        if(attempts++ > 100) { status("Выбери $target вручную и нажми Готово"); schedule(1000); return }
        val setDate=ns.firstOrNull { same(it,"Set date","Установить дату","Установка даты","Дата","Määra kuupäev") || id(it)=="date" }
        val done=ns.firstOrNull { id(it)=="button1" || same(it,"Done","Готово","OK","ОК","Valmis") }
        val years=ns.filter { txt(it).matches(Regex("(19|20)[0-9]{2}")) }
        val desiredYear=years.firstOrNull { txt(it)==target.year.toString() }
        val monthNames=(1..12).associateWith { m -> listOf(Locale.getDefault(),Locale.ENGLISH,Locale.forLanguageTag("ru"),Locale.forLanguageTag("et")).flatMap { l -> listOf(TextStyle.FULL,TextStyle.FULL_STANDALONE,TextStyle.SHORT,TextStyle.SHORT_STANDALONE).map { s -> java.time.Month.of(m).getDisplayName(s,l).lowercase().trimEnd('.') } }.distinct() }
        fun monthOf(s:String):Int? { val words=s.lowercase().split(Regex("[^\\p{L}]+")); return monthNames.entries.firstOrNull { (_,names) -> names.any { it in words } }?.key }
        val header=ns.firstOrNull { val s=txt(it)+" "+desc(it); monthOf(s)!=null && Regex("(19|20)[0-9]{2}").containsMatchIn(s) && !Regex("(^|\\s)[0-9]{1,2}(\\s|$)").containsMatchIn(txt(it)) }
        val visibleYear=header?.let { Regex("(19|20)[0-9]{2}").find(txt(it)+" "+desc(it))?.value?.toIntOrNull() }
        val visibleMonth=header?.let { monthOf(txt(it)+" "+desc(it)) }
        val yearList=years.size>=3
        val dayNodes=ns.filter { txt(it)==target.dayOfMonth.toString() || desc(it).startsWith(target.dayOfMonth.toString()+" ") }
        val prev=ns.firstOrNull { id(it) in listOf("prev","previous","previous_month","prev_month","sem_datepicker_prev") || same(it,"Previous month","Previous","Предыдущий месяц","Eelmine kuu") }
        val forward=ns.firstOrNull { id(it) in listOf("next","next_month","sem_datepicker_next") || same(it,"Next month","Next","Следующий месяц","Järgmine kuu") }
        val yearHeader=ns.firstOrNull { id(it) in listOf("date_picker_header_year","year","header_year") && txt(it).matches(Regex("(19|20)[0-9]{2}")) }
        val edit=ns.filter { it.isEditable }
        if(done!=null && edit.size>=3) {
            for(n in edit) {
                val key=id(n); val old=txt(n)
                val value=when { key.contains("year") || old.length==4 -> target.year.toString(); key.contains("month") -> target.monthValue.toString(); key.contains("day") -> target.dayOfMonth.toString(); else -> null }
                if(value!=null && old!=value) { val b=Bundle().apply { putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,value) }; if(n.performAction(Node.ACTION_SET_TEXT,b)) { schedule(400); return } }
            }
        }
        when {
            yearList && desiredYear!=null -> click(desiredYear)
            yearList -> {
                val y=years.mapNotNull { txt(it).toIntOrNull() }
                val scroll=ns.firstOrNull { it.isScrollable && (id(it).contains("year") || it.className?.toString()?.contains("List") == true) }
                if(scroll!=null && y.isNotEmpty()) scroll.performAction(if(target.year<y.minOrNull()!!) Node.ACTION_SCROLL_BACKWARD else Node.ACTION_SCROLL_FORWARD)
                else status("Выбери год "+target.year)
            }
            visibleYear!=null && visibleYear!=target.year && yearHeader!=null -> click(yearHeader)
            visibleYear!=null && visibleYear!=target.year && header!=null && attempts<12 -> click(header)
            visibleYear!=null && visibleMonth!=null && (visibleYear!=target.year || visibleMonth!=target.monthValue) -> {
                val diff=(target.year-visibleYear)*12+target.monthValue-visibleMonth
                val arrow=if(diff<0) prev else forward
                if(arrow!=null) click(arrow) else status("Выбери месяц и год $target")
            }
            visibleYear==target.year && visibleMonth==target.monthValue && dayNodes.isNotEmpty() -> {
                val n=dayNodes.firstOrNull { monthOf(desc(it))==target.monthValue } ?: dayNodes.first()
                if(n.isSelected || n.isChecked || attempts%4==0) { if(done!=null) click(done) else click(n) } else click(n)
            }
            yearHeader!=null && txt(yearHeader)!=target.year.toString() -> click(yearHeader)
            done==null && setDate!=null -> click(setDate)
            else -> status("Если дата не меняется: выбери $target и нажми Готово")
        }
        schedule(400)
    }
}
