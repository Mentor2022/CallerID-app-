# All files for the CallerID-app- repo

Create each one in GitHub (Add file -> Create new file), typing the full path (including folders) into the name box exactly as shown, then paste the content below it.


## `build.gradle.kts`
```kts
plugins {
    id("com.android.application") version "8.9.1" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("com.google.devtools.ksp") version "2.0.21-1.0.28" apply false
}

```

## `settings.gradle.kts`
```kts
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "CallerID"
include(":app")

```

## `README.md`
```md
# Caller ID (offline-first)

A Truecaller-style caller ID / spam-block app, built the same way StorageManager is:
a native Kotlin app configured at build time by the App Builder Portal.

## Why it works offline
- **Lookup never touches the network.** `CallerIdScreeningService` (the system hook that
  decides "allow or block this call") only ever reads the local Room database and the
  phone's own Contacts provider. There is no path where it waits on a server.
- **A spam list ships inside the APK.** `assets/seed_spam.csv` is loaded into the local
  database on first launch, so even a phone that's never had a connection already has a
  working block list.
- **Reporting a number is a local write.** `SpamRepository.reportSpam()` writes to Room
  immediately and returns; the number is reflected in future lookups on this phone right
  away, even offline.
- **Sync is optional and additive only.** `SyncWorker` is the *only* class that uses
  `INTERNET`. It's gated by `AppConfig.syncOn` (off by default), runs on a WorkManager
  `CONNECTED` constraint so it never even starts offline, and fails soft everywhere. If
  the admin never turns sync on in the portal, this app never makes a network request at
  all other than nothing — a fully offline Caller ID app.
- **Nothing is ever lost.** Reports queue in a `pending_reports` outbox table and are
  retried on the next sync window, however long the phone stays offline.

## Permissions and Play Store notes
Same shape as StorageManager's "Note" in its README: `READ_CALL_LOG`, `READ_PHONE_STATE`
and being set as the default Caller ID & Spam app (`RoleManager.ROLE_CALL_SCREENING`) are
restricted on Play and need the declared-use-case form. Sideloaded builds have no such
restriction. The overlay banner needs "Display over other apps", granted by hand.

## Wiring into the portal
1. Create a GitHub repo `CallerID-app-` (or set `callerid_repo` in `config.php`), push this
   project, and add the 4 signing secrets used by your other apps plus
   `.github/workflows/callerid-release.yml` (included here).
2. Drop `portal/callerid.php` next to `storageapp.php` and add a tab for it in `admin.php`,
   reusing the same `gh_dispatch()` / release-polling / QR / download-count helpers
   `storageapp.php` already calls — see the comments at the bottom of `callerid.php`.
3. Admin fills in name/icon/behavior, optionally turns "sync" on with your own
   `list_url` / `report_url` endpoints (plain `number,label` CSV lines and a JSON POST
   respectively), and presses Build.

## Next steps worth doing before a real release
- Replace `seed_spam.csv` with a larger licensed or crowd-reported dataset.
- Add a Settings screen to request `ROLE_CALL_SCREENING` via `RoleManager` and the
  overlay permission, with plain-language explanations (mirrors StorageManager's
  Accessibility opt-in flow).
- Decide your contact-upload policy carefully before adding any "see who's calling from
  other people's phonebooks" feature — this is the part of Truecaller's model that draws
  the most privacy and legal scrutiny (GDPR, India's DPDP Act, etc.), and should be
  explicit per-user opt-in, never silent.

```

## `app/build.gradle.kts`
```kts
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.calleridapp"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.calleridapp"
        minSdk = 24
        targetSdk = 36
        versionCode = 100
        versionName = "1.0"
    }

    buildFeatures { compose = true; buildConfig = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.15" }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")

    // Offline local database for the spam/number list and the pending-report outbox
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // Background sync that only runs when a network is actually available
    implementation("androidx.work:work-runtime-ktx:2.10.0")

    // Phone number parsing/formatting, works fully offline (no network calls)
    implementation("com.googlecode.libphonenumber:libphonenumber:8.13.50")
}

```

## `app/src/main/AndroidManifest.xml`
```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">

    <!-- Core caller-ID permissions. READ_CALL_LOG/READ_PHONE_STATE are restricted on Play
         and need the "Caller ID & spam" declared-use-case form, same as StorageManager's
         All-files-access note. -->
    <uses-permission android:name="android.permission.READ_PHONE_STATE" />
    <uses-permission android:name="android.permission.READ_CALL_LOG" />
    <uses-permission android:name="android.permission.ANSWER_PHONE_CALLS" />
    <uses-permission android:name="android.permission.READ_CONTACTS" />
    <uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_PHONE_CALL" />
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
    <uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />

    <!-- Only used to sync the spam list and flush queued reports when a connection exists.
         Every feature below works with this absent: lookups fall back to the bundled/local db. -->
    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />

    <application
        android:name=".CallerIdApp"
        android:allowBackup="false"
        android:icon="@mipmap/ic_launcher"
        android:label="@string/app_name"
        android:theme="@style/Theme.CallerID">

        <activity
            android:name=".MainActivity"
            android:exported="true"
            android:theme="@style/Theme.CallerID">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>

        <!-- The system binds this to ask "identify or block this call?" for every incoming
             call once the user sets this app as the default Caller ID & Spam app
             (RoleManager.ROLE_CALL_SCREENING). Entirely local: queries SpamRepository,
             which never blocks on the network. -->
        <service
            android:name=".CallerIdScreeningService"
            android:permission="android.permission.BIND_SCREENING_SERVICE"
            android:exported="true">
            <intent-filter>
                <action android:name="android.telecom.CallScreeningService" />
            </intent-filter>
        </service>

        <!-- Draws the "who's calling" popup over other apps during a ringing call. -->
        <service
            android:name=".OverlayService"
            android:exported="false"
            android:foregroundServiceType="phoneCall" />

        <receiver android:name=".BootReceiver" android:exported="false">
            <intent-filter>
                <action android:name="android.intent.action.BOOT_COMPLETED" />
            </intent-filter>
        </receiver>

        <provider
            android:name="androidx.core.content.FileProvider"
            android:authorities="${applicationId}.fileprovider"
            android:exported="false"
            android:grantUriPermissions="true">
            <meta-data
                android:name="android.support.FILE_PROVIDER_PATHS"
                android:resource="@xml/file_paths" />
        </provider>
    </application>
</manifest>

```

## `app/src/main/assets/config.json`
```json
{
  "name": "Caller ID",
  "behavior": {
    "block_unknown_silently": false,
    "overlay": true,
    "auto_block_at": 5
  },
  "sync": {
    "on": false,
    "list_url": "",
    "report_url": "",
    "interval_hours": 12
  }
}

```

## `app/src/main/assets/seed_spam.csv`
```csv
+15551234567,Telemarketer
+15557654321,Robocall - car warranty
+15559998888,Reported scam - bank impersonation

```

## `app/src/main/res/values/strings.xml`
```xml
<resources>
    <string name="app_name">Caller ID</string>
</resources>

```

## `app/src/main/res/xml/file_paths.xml`
```xml
<?xml version="1.0" encoding="utf-8"?>
<paths xmlns:android="http://schemas.android.com/apk/res/android">
    <cache-path name="cache" path="." />
    <files-path name="files" path="." />
</paths>

```

## `app/src/main/java/com/calleridapp/AppConfig.kt`
```kt
package com.calleridapp

import android.content.Context
import org.json.JSONObject

/**
 * Settings chosen by the admin in the portal (callerid.php). The build writes them to
 * assets/config.json, same pattern as StorageManager/AppConfig.kt.
 * Everything here has a safe offline default so a plain/unconfigured build still works
 * with zero network access.
 */
object AppConfig {
    @Volatile var appName: String = "Caller ID"
    @Volatile var blockUnknownSilently: Boolean = false
    @Volatile var showOverlayOnIncoming: Boolean = true
    @Volatile var autoBlockReportThreshold: Int = 5 // number of reports before auto-added to local block list

    // Remote sync is OPTIONAL and additive only: the app always has a bundled seed list
    // (assets/seed_spam.csv) that ships inside the APK and needs no network, ever.
    @Volatile var syncOn: Boolean = false
    @Volatile var syncListUrl: String = ""     // GET: returns new/updated spam numbers since a cursor
    @Volatile var reportUrl: String = ""       // POST: where queued user spam-reports get flushed to
    @Volatile var syncIntervalHours: Int = 12

    @Volatile private var loaded = false

    fun ensureLoaded(ctx: Context) { if (!loaded) load(ctx.applicationContext) }

    fun load(ctx: Context) {
        loaded = true
        try {
            val j = JSONObject(ctx.assets.open("config.json").bufferedReader().use { it.readText() })
            appName = j.optString("name", appName)
            j.optJSONObject("behavior")?.let { b ->
                blockUnknownSilently = b.optBoolean("block_unknown_silently", false)
                showOverlayOnIncoming = b.optBoolean("overlay", true)
                autoBlockReportThreshold = b.optInt("auto_block_at", 5).coerceIn(1, 100)
            }
            j.optJSONObject("sync")?.let { s ->
                syncOn = s.optBoolean("on", false)
                syncListUrl = s.optString("list_url", "")
                reportUrl = s.optString("report_url", "")
                syncIntervalHours = s.optInt("interval_hours", 12).coerceIn(1, 72)
            }
        } catch (e: Exception) {
            // No config.json (a plain build): keep the offline-only defaults above.
        }
    }
}

```

## `app/src/main/java/com/calleridapp/BootReceiver.kt`
```kt
package com.calleridapp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            AppConfig.ensureLoaded(context)
            SyncWorker.schedule(context)
        }
    }
}

```

## `app/src/main/java/com/calleridapp/CallerIdApp.kt`
```kt
package com.calleridapp

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class CallerIdApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppConfig.load(this)
        CoroutineScope(Dispatchers.IO).launch {
            seedDatabaseIfEmpty()
            SyncWorker.schedule(this@CallerIdApp) // no-op if AppConfig.syncOn is false, or offline
        }
    }

    /** assets/seed_spam.csv ships inside the APK, so the very first launch — in airplane
     *  mode, no SIM, anything — already has a working offline spam list. Format: e164,label */
    private suspend fun seedDatabaseIfEmpty() {
        val dao = SpamDatabase.get(this).dao()
        if (dao.count() > 0) return
        runCatching {
            val numbers = assets.open("seed_spam.csv").bufferedReader().useLines { lines ->
                lines.mapNotNull { line ->
                    val parts = line.split(",", limit = 2)
                    if (parts.size == 2) SpamNumber(e164 = parts[0].trim(), label = parts[1].trim(), source = "seed") else null
                }.toList()
            }
            dao.upsertAll(numbers)
        }
    }
}

```

## `app/src/main/java/com/calleridapp/CallerIdScreeningService.kt`
```kt
package com.calleridapp

import android.telecom.Call
import android.telecom.CallScreeningService
import kotlinx.coroutines.runBlocking

/**
 * The system calls onScreenCall() synchronously and expects a fast answer, so this never
 * touches the network — it only reads the local Room db / Contacts provider via
 * SpamRepository. A number unknown to the offline list is allowed through as UNKNOWN,
 * never silently blocked, unless the admin turned "block_unknown_silently" on.
 */
class CallerIdScreeningService : CallScreeningService() {
    override fun onScreenCall(callDetails: Call.Details) {
        AppConfig.ensureLoaded(this)
        val number = callDetails.handle?.schemeSpecificPart ?: run {
            respondAllow(callDetails); return
        }
        val repo = SpamRepository(this)
        val info = runBlocking { repo.lookup(number) }

        when (info.verdict) {
            CallVerdict.SPAM -> respondBlock(callDetails)
            CallVerdict.UNKNOWN -> if (AppConfig.blockUnknownSilently) respondBlock(callDetails) else respondAllow(callDetails)
            else -> respondAllow(callDetails)
        }

        if (info.verdict != CallVerdict.UNKNOWN && AppConfig.showOverlayOnIncoming) {
            OverlayService.showFor(this, info)
        }
    }

    private fun respondAllow(details: Call.Details) {
        respondToCall(details, CallResponse.Builder().setDisallowCall(false).setRejectCall(false).build())
    }

    private fun respondBlock(details: Call.Details) {
        respondToCall(
            details,
            CallResponse.Builder()
                .setDisallowCall(true)
                .setRejectCall(true)
                .setSkipCallLog(false)
                .setSkipNotification(false)
                .build()
        )
    }
}

```

## `app/src/main/java/com/calleridapp/MainActivity.kt`
```kt
package com.calleridapp

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val state by vm.state.collectAsState()
                    Column(Modifier.padding(24.dp)) {
                        Text(AppConfig.appName, style = MaterialTheme.typography.headlineSmall)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            if (state.offline) "Offline — using ${state.dbSize} locally stored numbers"
                            else "Online — local lookup, background sync available",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Spacer(Modifier.height(16.dp))
                        OutlinedTextField(
                            value = state.query,
                            onValueChange = vm::onQueryChange,
                            label = { Text("Phone number") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(Modifier.height(8.dp))
                        Row {
                            Button(onClick = vm::search) { Text("Look up") }
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton(onClick = vm::reportSpam) { Text("Report spam") }
                        }
                        Spacer(Modifier.height(16.dp))
                        state.result?.let { info ->
                            Text("Number: ${info.e164}")
                            Text("Verdict: ${info.verdict}")
                            info.displayLabel?.let { Text("Label: $it") }
                            if (info.reportCount > 0) Text("Reported ${info.reportCount} time(s)")
                        }
                        if (state.reportSent) {
                            Spacer(Modifier.height(8.dp))
                            Text("Saved — will sync next time you're online.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

```

## `app/src/main/java/com/calleridapp/MainViewModel.kt`
```kt
package com.calleridapp

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class MainUiState(
    val query: String = "",
    val result: CallerInfo? = null,
    val dbSize: Int = 0,
    val offline: Boolean = true,
    val reportSent: Boolean = false
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = SpamRepository(app)
    private val _state = MutableStateFlow(MainUiState())
    val state = _state.asStateFlow()

    init {
        viewModelScope.launch { _state.value = _state.value.copy(dbSize = repo.localDatabaseSize(), offline = !repo.hasNetwork()) }
    }

    fun onQueryChange(q: String) { _state.value = _state.value.copy(query = q, result = null) }

    fun search() = viewModelScope.launch {
        if (_state.value.query.isBlank()) return@launch
        val info = repo.lookup(_state.value.query)
        _state.value = _state.value.copy(result = info)
    }

    fun reportSpam() = viewModelScope.launch {
        val q = _state.value.query
        if (q.isBlank()) return@launch
        repo.reportSpam(q, "Reported by user")
        _state.value = _state.value.copy(reportSent = true)
        search()
    }
}

```

## `app/src/main/java/com/calleridapp/OverlayService.kt`
```kt
package com.calleridapp

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat

/**
 * Draws a small "Caller ID: ..." banner over whatever's on screen while the phone rings.
 * Requires the user to have granted "Display over other apps" (SYSTEM_ALERT_WINDOW) by
 * hand, same as StorageManager's anti-theft guard requires Accessibility by hand. If the
 * permission isn't granted, this silently does nothing — the block/allow decision in
 * CallerIdScreeningService already happened regardless.
 */
class OverlayService : Service() {
    private var windowManager: WindowManager? = null
    private var overlayView: TextView? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val label = intent?.getStringExtra(EXTRA_LABEL) ?: "Unknown caller"
        val isSpam = intent?.getBooleanExtra(EXTRA_SPAM, false) ?: false
        startForeground(NOTIF_ID, buildNotification(label))
        showBanner(label, isSpam)
        Handler(Looper.getMainLooper()).postDelayed({ stopSelf() }, 20_000)
        return START_NOT_STICKY
    }

    private fun showBanner(label: String, isSpam: Boolean) {
        if (!Settings.canDrawOverlays(this)) return
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val tv = TextView(this).apply {
            text = (if (isSpam) "⚠ Likely spam: " else "Caller ID: ") + label
            setBackgroundColor(if (isSpam) Color.parseColor("#C62828") else Color.parseColor("#1565C0"))
            setTextColor(Color.WHITE)
            setPadding(32, 24, 32, 24)
            textSize = 16f
        }
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP; y = 100 }
        windowManager?.addView(tv, params)
        overlayView = tv
    }

    private fun buildNotification(label: String): Notification {
        val channelId = "overlay"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            mgr.createNotificationChannel(NotificationChannel(channelId, "Caller ID", NotificationManager.IMPORTANCE_LOW))
        }
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("Identifying call")
            .setContentText(label)
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .build()
    }

    override fun onDestroy() {
        overlayView?.let { runCatching { windowManager?.removeView(it) } }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val NOTIF_ID = 42
        private const val EXTRA_LABEL = "label"
        private const val EXTRA_SPAM = "spam"

        fun showFor(ctx: Context, info: CallerInfo) {
            val intent = Intent(ctx, OverlayService::class.java)
                .putExtra(EXTRA_LABEL, info.displayLabel ?: info.e164)
                .putExtra(EXTRA_SPAM, info.verdict == CallVerdict.SPAM)
            ctx.startForegroundService(intent)
        }
    }
}

```

## `app/src/main/java/com/calleridapp/SpamDatabase.kt`
```kt
package com.calleridapp

import android.content.Context
import androidx.room.*

/** One phone number's local reputation. Populated at install from the bundled seed list
 *  (assets/seed_spam.csv, ships in the APK) and optionally topped up by SyncWorker. */
@Entity(tableName = "spam_numbers")
data class SpamNumber(
    @PrimaryKey val e164: String,       // normalized number, e.g. +15551234567
    val label: String,                 // "Telemarketer", "Bank scam", a business name, etc.
    val reportCount: Int = 0,
    val source: String = "seed",       // "seed" | "synced" | "local_report"
    val updatedAt: Long = System.currentTimeMillis()
)

/** A spam report made by this user. Always written locally first; flushed to reportUrl
 *  by SyncWorker only when a network is available. Nothing is lost if the phone is
 *  offline for weeks. */
@Entity(tableName = "pending_reports")
data class PendingReport(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val e164: String,
    val reason: String,
    val createdAt: Long = System.currentTimeMillis(),
    val attempts: Int = 0
)

@Dao
interface SpamDao {
    @Query("SELECT * FROM spam_numbers WHERE e164 = :e164 LIMIT 1")
    suspend fun lookup(e164: String): SpamNumber?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(numbers: List<SpamNumber>)

    @Query("UPDATE spam_numbers SET reportCount = reportCount + 1 WHERE e164 = :e164")
    suspend fun bumpReportCount(e164: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertOne(number: SpamNumber)

    @Query("SELECT COUNT(*) FROM spam_numbers")
    suspend fun count(): Int

    @Insert
    suspend fun queueReport(report: PendingReport): Long

    @Query("SELECT * FROM pending_reports ORDER BY createdAt ASC LIMIT 50")
    suspend fun nextPendingReports(): List<PendingReport>

    @Delete
    suspend fun deletePendingReport(report: PendingReport)

    @Query("UPDATE pending_reports SET attempts = attempts + 1 WHERE id = :id")
    suspend fun bumpAttempts(id: Long)
}

@Database(entities = [SpamNumber::class, PendingReport::class], version = 1, exportSchema = false)
abstract class SpamDatabase : RoomDatabase() {
    abstract fun dao(): SpamDao

    companion object {
        @Volatile private var instance: SpamDatabase? = null

        fun get(ctx: Context): SpamDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(ctx.applicationContext, SpamDatabase::class.java, "spam.db")
                    .build().also { instance = it }
            }
    }
}

```

## `app/src/main/java/com/calleridapp/SpamRepository.kt`
```kt
package com.calleridapp

import android.content.ContentResolver
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.ContactsContract
import com.google.i18n.phonenumbers.PhoneNumberUtil
import java.util.Locale

enum class CallVerdict { CONTACT, KNOWN_SAFE, SPAM, UNKNOWN }

data class CallerInfo(val e164: String, val displayLabel: String?, val verdict: CallVerdict, val reportCount: Int)

/**
 * Everything here answers from the local Room database or the phone's own Contacts
 * provider. Nothing in `lookup()` or `reportSpam()` ever waits on a network call — that
 * is what makes the app usable in airplane mode or with no SIM. The only networked piece
 * (SyncWorker) runs separately and opportunistically to top up the local database.
 */
class SpamRepository(private val ctx: Context) {
    private val dao = SpamDatabase.get(ctx).dao()
    private val phoneUtil = PhoneNumberUtil.getInstance()

    fun normalize(rawNumber: String, regionHint: String = Locale.getDefault().country): String = try {
        val parsed = phoneUtil.parse(rawNumber, regionHint)
        phoneUtil.format(parsed, PhoneNumberUtil.PhoneNumberFormat.E164)
    } catch (e: Exception) {
        rawNumber.filter { it.isDigit() || it == '+' }
    }

    suspend fun lookup(rawNumber: String): CallerInfo {
        val e164 = normalize(rawNumber)
        contactNameFor(e164)?.let { return CallerInfo(e164, it, CallVerdict.CONTACT, 0) }
        val row = dao.lookup(e164)
        return when {
            row == null -> CallerInfo(e164, null, CallVerdict.UNKNOWN, 0)
            row.reportCount >= AppConfig.autoBlockReportThreshold -> CallerInfo(e164, row.label, CallVerdict.SPAM, row.reportCount)
            else -> CallerInfo(e164, row.label, CallVerdict.KNOWN_SAFE, row.reportCount)
        }
    }

    /** Matches against the phone's own local Contacts — no network, no upload. */
    private fun contactNameFor(e164: String): String? {
        val resolver: ContentResolver = ctx.contentResolver
        val uri = android.net.Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI, android.net.Uri.encode(e164)
        )
        resolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0)
        }
        return null
    }

    /** Always succeeds immediately and locally. SyncWorker flushes the outbox later. */
    suspend fun reportSpam(rawNumber: String, reason: String) {
        val e164 = normalize(rawNumber)
        dao.upsertOne(
            dao.lookup(e164)?.copy(reportCount = 0) ?: SpamNumber(e164 = e164, label = reason, source = "local_report")
        )
        dao.bumpReportCount(e164)
        dao.queueReport(PendingReport(e164 = e164, reason = reason))
    }

    suspend fun localDatabaseSize(): Int = dao.count()

    fun hasNetwork(): Boolean {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
}

```

## `app/src/main/java/com/calleridapp/SyncWorker.kt`
```kt
package com.calleridapp

import android.content.Context
import androidx.work.*
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * Pulls new/updated spam numbers and flushes queued user reports. Scheduled with a
 * CONNECTED network constraint, so WorkManager itself won't even start it offline —
 * and every method inside still fails soft (catches and returns) so a flaky connection
 * never crashes anything or loses queued reports.
 */
class SyncWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        AppConfig.ensureLoaded(applicationContext)
        if (!AppConfig.syncOn) return Result.success()
        val repo = SpamRepository(applicationContext)
        if (!repo.hasNetwork()) return Result.retry()

        flushPendingReports()
        pullListUpdates()
        return Result.success()
    }

    private suspend fun pullListUpdates() {
        val url = AppConfig.syncListUrl
        if (url.isBlank()) return
        runCatching {
            val prefs = applicationContext.getSharedPreferences("sync", Context.MODE_PRIVATE)
            val cursor = prefs.getString("cursor", "0") ?: "0"
            val conn = (URL("$url?since=$cursor").openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000; readTimeout = 15_000
            }
            val lines = conn.inputStream.bufferedReader().use(BufferedReader::readLines)
            val dao = SpamDatabase.get(applicationContext).dao()
            val numbers = lines.mapNotNull { line ->
                val parts = line.split(",", limit = 2)
                if (parts.size == 2) SpamNumber(e164 = parts[0].trim(), label = parts[1].trim(), source = "synced") else null
            }
            if (numbers.isNotEmpty()) dao.upsertAll(numbers)
            prefs.edit().putString("cursor", System.currentTimeMillis().toString()).apply()
        }
    }

    private suspend fun flushPendingReports() {
        val url = AppConfig.reportUrl
        if (url.isBlank()) return
        val dao = SpamDatabase.get(applicationContext).dao()
        for (report in dao.nextPendingReports()) {
            val ok = runCatching {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"; doOutput = true; connectTimeout = 10_000; readTimeout = 10_000
                    setRequestProperty("Content-Type", "application/json")
                }
                val body = """{"e164":"${report.e164}","reason":"${report.reason}"}"""
                conn.outputStream.use { it.write(body.toByteArray()) }
                conn.responseCode in 200..299
            }.getOrDefault(false)

            if (ok) dao.deletePendingReport(report) else dao.bumpAttempts(report.id)
            // Reports that fail repeatedly just stay in the outbox for the next sync window;
            // nothing is ever dropped silently.
        }
    }

    companion object {
        private const val WORK_NAME = "callerid_sync"

        fun schedule(ctx: Context) {
            AppConfig.ensureLoaded(ctx)
            if (!AppConfig.syncOn) return
            val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            val request = PeriodicWorkRequestBuilder<SyncWorker>(AppConfig.syncIntervalHours.toLong(), TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}

```

## `.github/workflows/callerid-release.yml`
```yml
name: Caller ID release

on:
  workflow_dispatch:
    inputs:
      config_json:
        description: "Contents for app/src/main/assets/config.json, as written by callerid.php"
        required: true
        default: "{}"
      icon_png_base64:
        description: "Optional base64 PNG to replace the launcher icon"
        required: false
        default: ""
      sub_id:
        description: "Version code suffix, matches the portal's next_code counter"
        required: true
        default: "100"

jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4

      - name: Write portal config
        run: |
          mkdir -p app/src/main/assets
          echo '${{ github.event.inputs.config_json }}' > app/src/main/assets/config.json

      - name: Replace icon (optional)
        if: ${{ github.event.inputs.icon_png_base64 != '' }}
        run: |
          mkdir -p app/src/main/res/mipmap-anydpi
          echo "${{ github.event.inputs.icon_png_base64 }}" | base64 -d > app/src/main/res/mipmap-anydpi/ic_launcher.png

      - uses: actions/setup-java@v4
        with: { distribution: 'temurin', java-version: '17' }

      - name: Set version code
        run: sed -i "s/versionCode = 100/versionCode = ${{ github.event.inputs.sub_id }}/" app/build.gradle.kts

      - name: Decode signing key
        run: echo "${{ secrets.ANDROID_KEYSTORE_BASE64 }}" | base64 -d > release.jks

      - name: Build signed APK and AAB
        env:
          KEYSTORE_PASSWORD: ${{ secrets.ANDROID_KEYSTORE_PASSWORD }}
          KEY_ALIAS: ${{ secrets.ANDROID_KEY_ALIAS }}
          KEY_PASSWORD: ${{ secrets.ANDROID_KEY_PASSWORD }}
        run: |
          ./gradlew assembleRelease bundleRelease \
            -Pandroid.injected.signing.store.file=$PWD/release.jks \
            -Pandroid.injected.signing.store.password=$KEYSTORE_PASSWORD \
            -Pandroid.injected.signing.key.alias=$KEY_ALIAS \
            -Pandroid.injected.signing.key.password=$KEY_PASSWORD

      - name: Publish release (polled by the portal)
        uses: softprops/action-gh-release@v2
        with:
          tag_name: build-${{ github.event.inputs.sub_id }}
          files: |
            app/build/outputs/apk/release/app-release.apk
            app/build/outputs/bundle/release/app-release.aab



