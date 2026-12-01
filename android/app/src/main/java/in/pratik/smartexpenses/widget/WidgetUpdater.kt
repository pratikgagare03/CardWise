package `in`.pratik.smartexpenses.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import dagger.hilt.android.qualifiers.ApplicationContext
import `in`.pratik.smartexpenses.R
import `in`.pratik.smartexpenses.data.ConfigStore
import `in`.pratik.smartexpenses.data.TransactionDao
import `in`.pratik.smartexpenses.engine.*
import `in`.pratik.smartexpenses.ui.MainActivity
import `in`.pratik.smartexpenses.ui.formatRewardPoints
import `in`.pratik.smartexpenses.ui.inr0
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class WidgetUpdater @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val dao: TransactionDao,
    private val configStore: ConfigStore,
) {
    companion object {
        const val ACTION_WIDGET_REFRESH = "in.pratik.smartexpenses.WIDGET_REFRESH"
        const val EXTRA_DEST_TAB = "dest_tab"
    }

    suspend fun refreshAll(widgetIds: IntArray? = null) {
        val manager = AppWidgetManager.getInstance(ctx)
        val ids = widgetIds ?: manager.getAppWidgetIds(ComponentName(ctx, CashbackWidgetProvider::class.java))
        if (ids.isEmpty()) return

        val txs = dao.all().map { it.toDomain() }
        val alerts = dao.pendingAlertsList().map { it.toDomain() }
        val config = configStore.config()
        val snapshot = buildCycleSnapshot(txs, alerts, LocalDate.now(), config)
        val kotak = snapshot.customSummaries.firstOrNull {
            it.def.id == "CUSTOM_6845" || (it.def.isDebit && it.def.name.contains("Kotak", true) && it.def.name.contains("811", true))
        }
        val totalCashback = snapshot.hsbc.cashback + snapshot.airtel.cashback + snapshot.supermoney.cashback +
            snapshot.customSummaries.filterNot { it.def.rewardsArePoints }.sumOf { it.cashback }
        val views = RemoteViews(ctx.packageName, R.layout.widget_cashback_summary).apply {
            setTextViewText(R.id.widget_total_cashback, inr0(totalCashback))
            setTextViewText(R.id.widget_updated_time, "Updated ${LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))}")
            setTextViewText(R.id.widget_hsbc_name, "HSBC Live+ · ${daysLabel(snapshot.hsbc.daysLeft)}")
            setTextViewText(R.id.widget_hsbc_cashback, inr0(snapshot.hsbc.cashback))
            setProgressBar(R.id.widget_hsbc_progress, 1000, progress(snapshot.hsbc.earned, snapshot.hsbc.capAmount), false)
            setTextViewText(R.id.widget_hsbc_usage, "${inr0(snapshot.hsbc.earned)} / ${inr0(snapshot.hsbc.capAmount)} (10%)")
            setTextViewText(R.id.widget_hsbc_detail, "${inr0(snapshot.hsbc.spendLeft)} left @10%")
            setTextViewText(R.id.widget_airtel_name, "Airtel Axis · ${daysLabel(snapshot.airtel.daysLeft)}")
            setTextViewText(R.id.widget_airtel_cashback, inr0(snapshot.airtel.cashback))
            setProgressBar(
                R.id.widget_airtel_progress,
                1000,
                progress(snapshot.airtel.earned25 + snapshot.airtel.earned10, snapshot.airtel.cap25 + snapshot.airtel.cap10),
                false,
            )
            setTextViewText(
                R.id.widget_airtel_usage,
                "Airtel ${inr0(snapshot.airtel.earned25)} · Other ${inr0(snapshot.airtel.earned10)}",
            )
            val airtelDetail = if (snapshot.airtel.needMoreBase > 0.0) {
                inr0(snapshot.airtel.needMoreBase)
            } else {
                "${inr0(snapshot.airtel.room25)} cap left"
            }
            setTextViewText(R.id.widget_airtel_detail, airtelDetail)
            setTextViewText(R.id.widget_super_name, "Supermoney · ${daysLabel(snapshot.supermoney.daysLeft)}")
            setTextViewText(R.id.widget_super_cashback, inr0(snapshot.supermoney.cashback))
            setProgressBar(R.id.widget_super_progress, 1000, progress(snapshot.supermoney.earned3, snapshot.supermoney.cap3), false)
            setTextViewText(R.id.widget_super_usage, "${inr0(snapshot.supermoney.earned3)} / ${inr0(snapshot.supermoney.cap3)} (3%)")
            setTextViewText(R.id.widget_super_detail, "${inr0(snapshot.supermoney.spendLeft3)} left @3%")

            if (kotak != null) {
                setViewVisibility(R.id.widget_card_kotak, android.view.View.VISIBLE)
                val points = kotak.def.rewardsArePoints
                setTextViewText(R.id.widget_kotak_name, "${kotak.def.name} · ${daysLabel(kotak.daysLeft)}")
                setTextViewText(R.id.widget_kotak_cashback, if (points) "${formatRewardPoints(kotak.cashback)} pts" else inr0(kotak.cashback))
                val cap = kotak.def.monthlyCap ?: 0.0
                setProgressBar(R.id.widget_kotak_progress, 1000, progress(kotak.earned, cap), false)
                setTextViewText(
                    R.id.widget_kotak_usage,
                    if (cap > 0.0) "${inr0(kotak.earned)} / ${inr0(cap)} (${kotak.def.baseRatePct}%)"
                    else "${inr0(kotak.totalSpend)} spend",
                )
                setTextViewText(R.id.widget_kotak_detail, if (cap > 0.0 && kotak.room != null) "${inr0(kotak.room)} cap left" else "Monthly rewards")
            } else setViewVisibility(R.id.widget_card_kotak, android.view.View.GONE)

            setOnClickPendingIntent(R.id.widget_root, openTab("HOME", 200))
            setOnClickPendingIntent(R.id.widget_header_open, openTab("HOME", 200))
            setOnClickPendingIntent(R.id.widget_compare_button, openTab("COMPARE", 206))
            setOnClickPendingIntent(R.id.widget_refresh_button, refreshWidget(207))
            setOnClickPendingIntent(R.id.widget_card_hsbc, openTab("HOME", 201))
            setOnClickPendingIntent(R.id.widget_card_airtel, openTab("HOME", 202))
            setOnClickPendingIntent(R.id.widget_card_super, openTab("HOME", 203))
            if (kotak != null) setOnClickPendingIntent(R.id.widget_card_kotak, openTab("HOME", 204))
            if (snapshot.totalPendingCount > 0) {
                setViewVisibility(R.id.widget_pending_banner, android.view.View.VISIBLE)
                setTextViewText(R.id.widget_pending_banner, "${snapshot.totalPendingCount} item${if (snapshot.totalPendingCount == 1) "" else "s"} to review")
                setOnClickPendingIntent(R.id.widget_pending_banner, openTab("PENDING", 205))
            } else setViewVisibility(R.id.widget_pending_banner, android.view.View.GONE)
        }
        manager.updateAppWidget(ids, views)
    }

    private fun progress(value: Double, cap: Double): Int =
        if (cap <= 0.0) 0 else (value / cap * 1000.0).toInt().coerceIn(0, 1000)

    private fun daysLabel(days: Long): String = "${days.coerceAtLeast(0)}d left"

    private fun refreshWidget(requestCode: Int): PendingIntent {
        val intent = Intent(ctx, CashbackWidgetProvider::class.java).apply {
            action = ACTION_WIDGET_REFRESH
        }
        return PendingIntent.getBroadcast(ctx, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun openTab(tab: String, requestCode: Int): PendingIntent {
        val intent = Intent(ctx, MainActivity::class.java).apply {
            action = "in.pratik.smartexpenses.WIDGET_OPEN_$tab"
            putExtra(EXTRA_DEST_TAB, tab)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(ctx, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}
