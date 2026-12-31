# Keep protocol classes and in-app QR activity safe under R8
-keep class com.shovon05.pingport.PingPortListenerService { *; }
-keep class com.shovon05.pingport.SyncPauseTileService { *; }
-keep class com.shovon05.pingport.SettingsActivity { *; }
-keep class com.shovon05.pingport.QrScanActivity { *; }
-keep class com.journeyapps.barcodescanner.** { *; }
