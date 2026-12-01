package `in`.pratik.smartexpenses.widget

// ─────────────────────────────────────────────────────────────────────────────
// CashbackWidgetProvider.kt
//
// Home screen AppWidgetProvider for the cashback summary and its quick actions.
// ─────────────────────────────────────────────────────────────────────────────

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class CashbackWidgetProvider : AppWidgetProvider() {

    @Inject lateinit var widgetUpdater: WidgetUpdater

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        triggerRefresh(appWidgetIds)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            WidgetUpdater.ACTION_WIDGET_REFRESH,
            Intent.ACTION_DATE_CHANGED,
            Intent.ACTION_TIME_CHANGED -> triggerRefresh(null)
        }
    }

    private fun triggerRefresh(widgetIds: IntArray?) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            try {
                widgetUpdater.refreshAll(widgetIds)
            } finally {
                pending.finish()
            }
        }
    }
}
