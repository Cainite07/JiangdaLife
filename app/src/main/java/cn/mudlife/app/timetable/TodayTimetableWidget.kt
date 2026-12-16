package cn.mudlife.app.timetable

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.compose.ui.graphics.toArgb
import cn.mudlife.app.ui.theme.AppColorSet
import cn.mudlife.app.ui.theme.ThemeMode
import cn.mudlife.app.utils.PrefsHelper
import cn.mudlife.app.widget.WIDGET_MIN_DETAIL_HEIGHT_DP
import cn.mudlife.app.widget.WIDGET_NARROW_WIDTH_DP
import cn.mudlife.app.widget.WIDGET_SHORT_HEIGHT_DP
import cn.mudlife.app.widget.responsiveWidgetViews
import cn.mudlife.app.R
import cn.mudlife.campuscard.SessionStore
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors

internal enum class LessonState(val label: String) {
    CURRENT("上课中"), UPCOMING("下一节"), UNKNOWN("待确认"), ENDED("已结束")
}

internal data class AgendaItem(
    val name: String,
    val periods: String,
    val detail: String,
    val room: String = "",
    val start: LocalTime? = null,
    val end: LocalTime? = null
) {
    fun state(now: LocalTime): LessonState = when {
        end != null && now >= end -> LessonState.ENDED
        start != null && now < start -> LessonState.UPCOMING
        start != null && end != null -> LessonState.CURRENT
        else -> LessonState.UNKNOWN
    }

    val timeLabel: String get() = start?.format(DateTimeFormatter.ofPattern("HH:mm")) ?: periods
}

internal data class TodayAgenda(val date: String, val message: String, val items: List<AgendaItem> = emptyList()) {
    fun remaining(now: LocalTime): List<AgendaItem> = items
        .filterNot { it.state(now) == LessonState.ENDED }
        .sortedWith(compareBy({ it.state(now) }, { it.start }))

    fun nextUpdate(now: ZonedDateTime): ZonedDateTime {
        val next = items.asSequence().flatMap { sequenceOf(it.start, it.end) }
            .filterNotNull().filter { it > now.toLocalTime() }.minOrNull()
        return next?.let { now.toLocalDate().atTime(it).atZone(now.zone) }
            ?: now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
    }

    companion object {
        private val shortDate = DateTimeFormatter.ofPattern("M月d日 E", Locale.SIMPLIFIED_CHINESE)
        private val clock = DateTimeFormatter.ofPattern("HH:mm")

        fun read(context: Context, date: LocalDate = LocalDate.now(campusZone)): TodayAgenda {
            val label = date.format(shortDate)
            return try {
                val session = SessionStore(context)
                val owner = session.timetableOwner ?: return TodayAgenda(label,
                    if (session.hasSession) "打开校园卡，确认当前校园账号" else "登录校园账号后查看今日课程")
                TimetableStore(context, owner).use { store ->
                    val term = store.terms().firstOrNull() ?: return TodayAgenda(label, "打开课表，导入或添加课程")
                    val settings = TimetableSettings(context, owner)
                    val courses = store.courses(term)
                    if (courses.isEmpty()) return TodayAgenda(label, "本学期还没有课程")
                    val first = settings.firstMonday(term, store.schoolTerm(term))
                        ?: return TodayAgenda(label, "请在课表中设置学期第一周的周一")
                    forDay(date, TeachingCalendar(first, settings.displayOptions(term).termWeeks), courses) { place -> settings.periods(date, place) }
                }
            } catch (_: Exception) {
                TodayAgenda(label, "暂时无法读取，点此打开课表")
            }
        }

        fun forDay(date: LocalDate, calendar: TeachingCalendar, rows: List<SavedCourse>, bells: (String) -> List<BellPeriod>): TodayAgenda {
            val week = calendar.weekOf(date)
            val label = date.format(shortDate)
            if (week !in 1..calendar.lastWeek) return TodayAgenda(label, if (week < 1) "所选学期尚未开始" else "所选学期已结束")
            val header = "$label · 第${week}周"
            val dayCourses = rows.map { it.course }.filter { it.weekday == date.dayOfWeek.value }
            val items = dayCourses.filter { TeachingWeeks.parse(it.weeks)?.contains(week) == true }
                .sortedWith(compareBy({ it.startPeriod }, { it.endPeriod }, { it.name })).map { course ->
                    val periods = if (course.startPeriod == course.endPeriod) "${course.startPeriod}节" else "${course.startPeriod}–${course.endPeriod}节"
                    val times = bells(course.place)
                    val start = times.find { it.number == course.startPeriod }?.start
                    val end = times.find { it.number == course.endPeriod }?.end
                    val time = when {
                        start != null && end != null -> "${start.format(clock)}–${end.format(clock)}"
                        start != null -> "${start.format(clock)} 上课"
                        end != null -> "${end.format(clock)} 下课"
                        else -> null
                    }
                    AgendaItem(course.name, periods, listOfNotNull(time, course.place.takeIf(String::isNotBlank))
                        .joinToString(" · "), course.place, start, end)
                }
            val message = if (dayCourses.any { TeachingWeeks.parse(it.weeks) == null })
                "有课程周次待确认，请打开课表" else ""
            return TodayAgenda(header, message, items)
        }
    }
}

private enum class RowStyle(val layout: Int) {
    DETAIL(R.layout.today_timetable_row), NARROW(R.layout.today_timetable_narrow),
    WIDE(R.layout.today_timetable_wide), COMPACT(R.layout.today_timetable_compact), FOCUS(R.layout.today_timetable_focus)
}

private fun itemView(context: Context, item: AgendaItem, status: String, light: AppColorSet, dark: AppColorSet) =
    RemoteViews(context.packageName, R.layout.today_timetable_row).apply {
        setTextViewText(R.id.tt_widget_course, item.name)
        setTextViewText(R.id.tt_widget_room, item.room)
        setViewVisibility(R.id.tt_widget_room, if (item.room.isBlank()) View.GONE else View.VISIBLE)
        val time = when {
            item.start != null && item.end != null -> "${item.timeLabel}–${item.end.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))}"
            item.start != null -> item.timeLabel
            item.end != null -> item.end.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")) + " 下课"
            else -> item.periods
        }
        setTextViewText(R.id.tt_widget_time, "$time · $status")
        setOnClickFillInIntent(R.id.tt_widget_row, Intent())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setColorInt(R.id.tt_widget_course, "setTextColor", light.TextPrimary.toArgb(), dark.TextPrimary.toArgb())
            setColorInt(R.id.tt_widget_room, "setTextColor", light.TextSecondary.toArgb(), dark.TextSecondary.toArgb())
            setColorInt(R.id.tt_widget_time, "setTextColor", light.Accent.toArgb(), dark.Accent.toArgb())
        }
    }

private fun compactAgendaCard(
    context: Context, item: AgendaItem?, message: String, status: String, style: RowStyle,
    open: PendingIntent?, light: AppColorSet, dark: AppColorSet
): RemoteViews = RemoteViews(context.packageName, style.layout).apply {
    val narrow = style == RowStyle.NARROW || style == RowStyle.COMPACT
    val short = style == RowStyle.WIDE || style == RowStyle.COMPACT
    val title = item?.name ?: message
    val caption = when {
        item == null -> "今日课表"
        narrow && !short -> status
        narrow -> item.timeLabel
        else -> "$status · ${item.timeLabel}"
    }
    val wide = short && !narrow
    setTextViewText(R.id.tt_compact_caption, caption)
    if (wide) setViewVisibility(R.id.tt_compact_caption, View.GONE)
    setTextViewText(R.id.tt_compact_course, title)
    setTextViewText(R.id.tt_compact_room, item?.room.orEmpty())
    setViewVisibility(R.id.tt_compact_room, if ((!short || wide) && !item?.room.isNullOrBlank()) View.VISIBLE else View.GONE)
    if (narrow && !short || wide) {
        val ending = item?.end?.format(DateTimeFormatter.ofPattern("HH:mm"))
        val separator = if (wide) "–" else "–\n"
        val times = when {
            item == null -> ""
            item.start != null && ending != null -> "${item.timeLabel}$separator$ending"
            item.start != null -> "${item.timeLabel} 上课"
            ending != null -> "$ending 下课"
            else -> item.periods
        }
        setTextViewText(R.id.tt_widget_time, if (wide && item != null) "$times · $status" else times)
        setViewVisibility(R.id.tt_widget_time, if (item == null) View.GONE else View.VISIBLE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            setColorInt(R.id.tt_widget_time, "setTextColor", light.Accent.toArgb(), dark.Accent.toArgb())
        }
    }
    if (open == null) setOnClickFillInIntent(R.id.tt_widget_root, Intent())
    else setOnClickPendingIntent(R.id.tt_widget_root, open)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        setColorStateList(R.id.tt_widget_root, "setBackgroundTintList", ColorStateList.valueOf(light.Card.toArgb()),
            ColorStateList.valueOf(dark.Card.toArgb()))
        setColorInt(R.id.tt_compact_caption, "setTextColor", light.Accent.toArgb(), dark.Accent.toArgb())
        setColorInt(R.id.tt_compact_course, "setTextColor", light.TextPrimary.toArgb(), dark.TextPrimary.toArgb())
        setColorInt(R.id.tt_compact_room, "setTextColor", light.TextSecondary.toArgb(), dark.TextSecondary.toArgb())
    }
}

private class AgendaRows(val context: Context, val agenda: TodayAgenda, val now: LocalTime) {
    val items = agenda.remaining(now)
    private val appearance = PrefsHelper.appearance(context)
    val light = appearance.palette.colors(appearance.mode == ThemeMode.DARK)
    val dark = appearance.palette.colors(appearance.mode != ThemeMode.LIGHT)

    fun row(style: RowStyle, index: Int): RemoteViews {
        val item = items[index]
        val state = item.state(now)
        val status = if (index > 0 && state == LessonState.UPCOMING) "稍后" else state.label
        if (style == RowStyle.DETAIL) return itemView(context, item, status, light, dark)
        return compactAgendaCard(context, item, "", status, style, null, light, dark)
    }

    private fun freeDay(style: RowStyle, open: PendingIntent) =
        RemoteViews(context.packageName, R.layout.today_timetable_free).apply {
            setOnClickPendingIntent(R.id.tt_widget_root, open)
            setTextViewText(R.id.tt_widget_date, agenda.date.substringBefore(" · "))
            setTextViewText(R.id.tt_widget_week, agenda.date.substringAfter(" · ", ""))
            if (style != RowStyle.DETAIL) {
                setViewVisibility(R.id.tt_widget_header, View.GONE)
                setViewPadding(R.id.tt_widget_root, 0, 0, 0, 0)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setColorStateList(R.id.tt_widget_root, "setBackgroundTintList", ColorStateList.valueOf(light.Card.toArgb()),
                    ColorStateList.valueOf(dark.Card.toArgb()))
                setColorInt(R.id.tt_widget_week, "setTextColor", light.TextPrimary.toArgb(), dark.TextPrimary.toArgb())
                setColorInt(R.id.tt_widget_date, "setTextColor", light.TextSecondary.toArgb(), dark.TextSecondary.toArgb())
                setColorInt(R.id.tt_widget_empty, "setTextColor", light.TextSecondary.toArgb(), dark.TextSecondary.toArgb())
            }
        }

    @Suppress("DEPRECATION")
    private fun card(style: RowStyle, open: PendingIntent, availablePx: Int, rowPx: Int): RemoteViews {
        val compact = style != RowStyle.DETAIL
        val first = items.firstOrNull()
        if (first == null && agenda.message.isEmpty()) return freeDay(style, open)
        if (compact && items.size <= 1) {
            return compactAgendaCard(context, first, agenda.message, first?.state(now)?.label.orEmpty(), style, open, light, dark)
        }
        return RemoteViews(context.packageName, R.layout.today_timetable_widget).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setColorStateList(R.id.tt_widget_root, "setBackgroundTintList", ColorStateList.valueOf(light.Card.toArgb()),
                    ColorStateList.valueOf(dark.Card.toArgb()))
                setColorStateList(R.id.tt_widget_status, "setBackgroundTintList", ColorStateList.valueOf(light.ActiveBg.toArgb()),
                    ColorStateList.valueOf(dark.ActiveBg.toArgb()))
                setColorInt(R.id.tt_widget_status, "setTextColor", light.Accent.toArgb(), dark.Accent.toArgb())
                setColorInt(R.id.tt_widget_date, "setTextColor", light.TextSecondary.toArgb(), dark.TextSecondary.toArgb())
                setColorInt(R.id.tt_widget_empty, "setTextColor", light.TextSecondary.toArgb(), dark.TextSecondary.toArgb())
            }
            val res = context.resources
            val x = if (compact) 0 else res.getDimensionPixelSize(R.dimen.tt_widget_horizontal_padding)
            var y = if (compact) 0 else res.getDimensionPixelSize(R.dimen.tt_widget_vertical_padding)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                // Keep both ends aligned to whole courses. Reset the height when a host reuses the view.
                val listPx = if (!compact && items.size * rowPx > availablePx) {
                    y += (availablePx % rowPx) / 2
                    availablePx / rowPx * rowPx
                } else ViewGroup.LayoutParams.WRAP_CONTENT
                setViewLayoutHeight(R.id.tt_widget_rows, listPx.toFloat(), TypedValue.COMPLEX_UNIT_PX)
            }
            setViewPadding(R.id.tt_widget_root, x, y, x, y)
            setViewVisibility(R.id.tt_widget_header, if (compact) View.GONE else View.VISIBLE)
            setTextViewText(R.id.tt_widget_date, agenda.date.substringBefore(" · "))
            setTextViewText(R.id.tt_widget_empty, agenda.message)
            setViewVisibility(R.id.tt_widget_empty, if (first == null) View.VISIBLE else View.GONE)
            setTextViewText(R.id.tt_widget_status, "余${items.size}门")
            setViewVisibility(R.id.tt_widget_status, if (first == null) View.GONE else View.VISIBLE)
            setViewVisibility(R.id.tt_widget_rows, if (first == null) View.GONE else View.VISIBLE)
            setOnClickPendingIntent(R.id.tt_widget_root, open)
            if (first != null) {
                setPendingIntentTemplate(R.id.tt_widget_rows, open)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val collection = RemoteViews.RemoteCollectionItems.Builder()
                    items.indices.forEach { collection.addItem(it.toLong(), row(style, it)) }
                    setRemoteAdapter(R.id.tt_widget_rows, collection.build())
                } else {
                    setRemoteAdapter(R.id.tt_widget_rows, Intent(context, TimetableRowsService::class.java).setAction(style.name))
                }
                setScrollPosition(R.id.tt_widget_rows, 0)
            }
        }
    }

    fun sizedCard(open: PendingIntent, options: Bundle): RemoteViews {
        val res = context.resources
        val fixedPx = 2 * res.getDimensionPixelSize(R.dimen.tt_widget_vertical_padding) +
            res.getDimensionPixelSize(R.dimen.tt_widget_header_height)
        val rowPx = res.getDimensionPixelSize(R.dimen.tt_widget_row_height)
        return responsiveWidgetViews(options, SizeF(150f, 180f)) { width, height ->
            val narrow = width < WIDGET_NARROW_WIDTH_DP || height < WIDGET_MIN_DETAIL_HEIGHT_DP
            val short = height < WIDGET_SHORT_HEIGHT_DP
            val availablePx = (height * res.displayMetrics.density).toInt() - fixedPx
            val style = when {
                narrow && !short -> RowStyle.NARROW
                short && !narrow -> RowStyle.WIDE
                short -> RowStyle.COMPACT
                availablePx < rowPx -> RowStyle.FOCUS
                else -> RowStyle.DETAIL
            }
            card(style, open, availablePx, rowPx)
        }
    }
}

// Android 8–11 launchers fetch list items through a service instead of RemoteCollectionItems.
class TimetableRowsService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = object : RemoteViewsFactory {
        private val style = RowStyle.valueOf(requireNotNull(intent.action))
        private var rows: AgendaRows? = null
        override fun onCreate() = Unit
        override fun onDataSetChanged() {
            val now = ZonedDateTime.now(campusZone)
            rows = AgendaRows(applicationContext, TodayAgenda.read(applicationContext, now.toLocalDate()), now.toLocalTime())
        }
        override fun onDestroy() { rows = null }
        override fun getCount() = rows?.items?.size ?: 0
        override fun getViewAt(position: Int) = rows?.let { if (position in it.items.indices) it.row(style, position) else null }
        override fun getLoadingView(): RemoteViews? = null
        override fun getViewTypeCount() = 1
        override fun getItemId(position: Int) = position.toLong()
        override fun hasStableIds() = false
    }
}

class TodayTimetableWidget : AppWidgetProvider() {
    companion object {
        const val OPEN_TODAY = "cn.mudlife.app.timetable.OPEN_TODAY"
        private const val REFRESH = "cn.mudlife.app.timetable.REFRESH_WIDGET"
        private const val ACCOUNT_CHANGED = "cn.mudlife.app.TIMETABLE_ACCOUNT_CHANGED"
        private val worker = Executors.newSingleThreadExecutor()

        private fun component(context: Context) = ComponentName(context, TodayTimetableWidget::class.java)
        private fun refreshIntent(context: Context) = Intent(REFRESH).setComponent(component(context))

        fun refresh(context: Context) = context.sendBroadcast(refreshIntent(context))

        fun supportsPin(context: Context): Boolean = runCatching {
            AppWidgetManager.getInstance(context).isRequestPinAppWidgetSupported
        }.getOrDefault(false)

        fun requestPin(context: Context): Boolean = runCatching {
            AppWidgetManager.getInstance(context).requestPinAppWidget(component(context), null, null)
        }.getOrDefault(false)

        private fun boundaryAlarm(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context, 0, refreshIntent(context), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            REFRESH, ACCOUNT_CHANGED, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_DATE_CHANGED,
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_MY_PACKAGE_REPLACED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED ->
                update(context, AppWidgetManager.getInstance(context).getAppWidgetIds(component(context)))
            else -> super.onReceive(context, intent)
        }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = update(context, ids)

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, newOptions: Bundle) {
        update(context, intArrayOf(id), newOptions)
    }

    override fun onDisabled(context: Context) {
        context.getSystemService(AlarmManager::class.java).cancel(boundaryAlarm(context))
    }

    private fun update(context: Context, ids: IntArray, newOptions: Bundle? = null) {
        if (ids.isEmpty()) return
        val result = goAsync()
        worker.execute {
            try {
                val manager = AppWidgetManager.getInstance(context)
                val now = ZonedDateTime.now(campusZone)
                val today = now.toLocalDate()
                val model = TodayAgenda.read(context, today)
                val rows = AgendaRows(context, model, now.toLocalTime())
                // Enter through the opaque forwarding activity so launchers don't animate a stale Home frame.
                val open = Intent(context, TimetableActivity::class.java)
                    .setAction(OPEN_TODAY)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                val click = PendingIntent.getActivity(context, 1, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                for (id in ids) {
                    manager.updateAppWidget(id, rows.sizedCard(click, newOptions ?: manager.getAppWidgetOptions(id)))
                }
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                    @Suppress("DEPRECATION")
                    manager.notifyAppWidgetViewDataChanged(ids, R.id.tt_widget_rows)
                }
                val nextUpdate = model.nextUpdate(now)
                val alarms = context.getSystemService(AlarmManager::class.java)
                val at = nextUpdate.toInstant().toEpochMilli()
                val alarm = boundaryAlarm(context)
                val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()
                if (exact) {
                    try {
                        alarms.setExactAndAllowWhileIdle(AlarmManager.RTC, at, alarm)
                    } catch (_: SecurityException) {
                        alarms.setAndAllowWhileIdle(AlarmManager.RTC, at, alarm)
                    }
                } else {
                    alarms.setAndAllowWhileIdle(AlarmManager.RTC, at, alarm)
                }
            } finally {
                result.finish()
            }
        }
    }
}
