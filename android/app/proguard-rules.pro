# Keep protocol classes safe under R8 if needed
-keep class com.android.dndsync.DndSyncListenerService { *; }
-keep class com.android.dndsync.SyncPauseTileService { *; }
-keep class com.android.dndsync.SettingsActivity { *; }
