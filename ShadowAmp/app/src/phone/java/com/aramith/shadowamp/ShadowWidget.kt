package com.aramith.shadowamp

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import org.json.JSONObject

/** The home screen widget: draws from the last song, and passes button taps to the player. */
class ShadowWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        WidgetUpdater.widgetsChanged()
        WidgetUpdater.push(ctx, WidgetUpdater.saved(ctx))
    }

    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, options: Bundle) {
        WidgetUpdater.push(ctx, WidgetUpdater.saved(ctx))
    }

    override fun onDeleted(ctx: Context, ids: IntArray) {
        WidgetUpdater.widgetsChanged()
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == WidgetUpdater.ACTION) {
            val c = intent.getStringExtra(WidgetUpdater.EXTRA) ?: return
            // Same commands as the watch remote: they start the player and load the playlist if needed.
            val o = JSONObject().put("c", c)
            if (intent.hasExtra(WidgetUpdater.EXTRA_INDEX)) o.put("i", intent.getIntExtra(WidgetUpdater.EXTRA_INDEX, -1))
            PhoneRemote.local(ctx, o.toString())
            return
        }
        super.onReceive(ctx, intent)
    }
}
