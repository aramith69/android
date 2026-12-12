package com.aramith.shadowamp

import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService

/** Receives the settings the phone app sends (Library › SEND TO WATCH). */
class WatchSyncService : WearableListenerService() {
    override fun onDataChanged(dataEvents: DataEventBuffer) {
        for (event in dataEvents) {
            if (event.type != DataEvent.TYPE_CHANGED) continue
            if (event.dataItem.uri.path == WatchLink.QUEUE) {
                // The phone's playlist, for "Phone remote" mode.
                val qa = DataMapItem.fromDataItem(event.dataItem).dataMap.getAsset("payload") ?: continue
                runCatching {
                    val fd = Tasks.await(Wearable.getDataClient(this).getFdForAsset(qa))
                    val json = fd.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                    java.io.File(filesDir, "phone-queue.json").writeText(json)
                    RemoteClient.applyQueue(json)
                }
                continue
            }
            if (event.dataItem.uri.path != WatchSync.PATH) continue
            val asset = DataMapItem.fromDataItem(event.dataItem).dataMap.getAsset("payload") ?: continue
            try {
                val fd = Tasks.await(Wearable.getDataClient(this).getFdForAsset(asset))
                val json = fd.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                WatchSync.apply(this, json)
            } catch (e: Exception) {
                // Leave the watch as it was; the phone can send again.
            }
        }
    }
}
