package tech.extrabox.vibephotos.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Build
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** An album made in the app. It points at photos where they are, so one photo can be in several. */
data class Album(val id: Long, val name: String, val itemIds: Set<Long>)

data class Transfer(
    val id: Long,
    val sent: Boolean,
    val device: String,
    val fileCount: Int,
    val failed: Int,
    val bytes: Long,
    val time: Long,
    /** Where received files are, for opening them again. */
    val locations: List<String>,
)

/** A device whose files are accepted without asking, recognised by its certificate. */
data class TrustedDevice(val fingerprint: String, val alias: String)

/** What the app itself remembers: albums, transfers and trusted devices. */
class Store(context: Context, private val scope: CoroutineScope) {
    private val helper = object : SQLiteOpenHelper(context, "vibephotos.db", null, 1) {
        override fun onConfigure(db: SQLiteDatabase) = db.setForeignKeyConstraintsEnabled(true)

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE album (id INTEGER PRIMARY KEY, name TEXT NOT NULL)")
            db.execSQL(
                "CREATE TABLE album_item (" +
                    "album INTEGER NOT NULL REFERENCES album(id) ON DELETE CASCADE, " +
                    "media INTEGER NOT NULL, PRIMARY KEY (album, media))",
            )
            db.execSQL(
                "CREATE TABLE transfer (id INTEGER PRIMARY KEY, sent INTEGER NOT NULL, " +
                    "device TEXT NOT NULL, files INTEGER NOT NULL, failed INTEGER NOT NULL, " +
                    "bytes INTEGER NOT NULL, time INTEGER NOT NULL, locations TEXT NOT NULL)",
            )
            db.execSQL(
                "CREATE TABLE trusted (fingerprint TEXT PRIMARY KEY, alias TEXT NOT NULL)",
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    private val mutableAlbums = MutableStateFlow<List<Album>>(emptyList())
    val albums: StateFlow<List<Album>> = mutableAlbums.asStateFlow()

    private val mutableTransfers = MutableStateFlow<List<Transfer>>(emptyList())
    val transfers: StateFlow<List<Transfer>> = mutableTransfers.asStateFlow()

    private val mutableTrusted = MutableStateFlow<Map<String, TrustedDevice>>(emptyMap())
    val trusted: StateFlow<Map<String, TrustedDevice>> = mutableTrusted.asStateFlow()

    private val writes = Mutex()

    init {
        change { }
    }

    private fun change(block: (SQLiteDatabase) -> Unit) {
        scope.launch(Dispatchers.IO) {
            writes.withLock {
                val db = helper.writableDatabase
                block(db)
                reload(db)
            }
        }
    }

    private fun reload(db: SQLiteDatabase) {
        val members = HashMap<Long, MutableSet<Long>>()
        db.rawQuery("SELECT album, media FROM album_item", null).use {
            while (it.moveToNext()) {
                members.getOrPut(it.getLong(0)) { HashSet() } += it.getLong(1)
            }
        }
        mutableAlbums.value = db.rawQuery("SELECT id, name FROM album ORDER BY id", null).use {
            buildList {
                while (it.moveToNext()) {
                    val id = it.getLong(0)
                    add(Album(id, it.getString(1), members[id].orEmpty()))
                }
            }
        }
        mutableTransfers.value = db.rawQuery(
            "SELECT id, sent, device, files, failed, bytes, time, locations FROM transfer " +
                "ORDER BY time DESC LIMIT 100",
            null,
        ).use {
            buildList {
                while (it.moveToNext()) {
                    add(
                        Transfer(
                            id = it.getLong(0),
                            sent = it.getInt(1) == 1,
                            device = it.getString(2),
                            fileCount = it.getInt(3),
                            failed = it.getInt(4),
                            bytes = it.getLong(5),
                            time = it.getLong(6),
                            locations = it.getString(7).split('\n').filter(String::isNotEmpty),
                        ),
                    )
                }
            }
        }
        mutableTrusted.value = db.rawQuery("SELECT fingerprint, alias FROM trusted", null).use {
            buildMap {
                while (it.moveToNext()) {
                    put(it.getString(0), TrustedDevice(it.getString(0), it.getString(1)))
                }
            }
        }
    }

    fun createAlbum(name: String, items: Collection<Long>) = change { db ->
        val id = db.insertOrThrow("album", null, ContentValues().apply { put("name", name) })
        items.forEach { db.addToAlbum(id, it) }
    }

    fun addToAlbum(album: Long, items: Collection<Long>) = change { db ->
        items.forEach { db.addToAlbum(album, it) }
    }

    fun removeFromAlbum(album: Long, items: Collection<Long>) = change { db ->
        items.forEach {
            db.delete("album_item", "album = ? AND media = ?", arrayOf("$album", "$it"))
        }
    }

    fun renameAlbum(album: Long, name: String) = change { db ->
        db.update("album", ContentValues().apply { put("name", name) }, "id = ?", arrayOf("$album"))
    }

    /** Removes the album. The photos in it stay where they are. */
    fun deleteAlbum(album: Long) = change { db ->
        db.delete("album", "id = ?", arrayOf("$album"))
    }

    private fun SQLiteDatabase.addToAlbum(album: Long, media: Long) {
        insertWithOnConflict(
            "album_item",
            null,
            ContentValues().apply {
                put("album", album)
                put("media", media)
            },
            SQLiteDatabase.CONFLICT_IGNORE,
        )
    }

    fun record(transfer: Transfer) = change { db ->
        db.insertOrThrow(
            "transfer",
            null,
            ContentValues().apply {
                put("sent", if (transfer.sent) 1 else 0)
                put("device", transfer.device)
                put("files", transfer.fileCount)
                put("failed", transfer.failed)
                put("bytes", transfer.bytes)
                put("time", transfer.time)
                put("locations", transfer.locations.joinToString("\n"))
            },
        )
    }

    fun clearTransfers() = change { db -> db.delete("transfer", null, null) }

    fun trust(device: TrustedDevice) {
        // Takes effect at once: the sender may be about to try again.
        mutableTrusted.update { it + (device.fingerprint to device) }
        change { db ->
            db.insertWithOnConflict(
                "trusted",
                null,
                ContentValues().apply {
                    put("fingerprint", device.fingerprint)
                    put("alias", device.alias)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
    }

    fun distrust(fingerprint: String) {
        mutableTrusted.update { it - fingerprint }
        change { db -> db.delete("trusted", "fingerprint = ?", arrayOf(fingerprint)) }
    }
}

data class Settings(
    val deviceName: String,
    /** Keep receiving while the app is closed. */
    val alwaysReady: Boolean,
    val pin: String,
    /** Send photos and videos with everything in them that says where and with what they were taken. */
    val keepDetails: Boolean,
    /** Ask before moving photos to the trash. */
    val askToDelete: Boolean,
    /** Whether turning a photo changes the photo itself, instead of making a turned copy. */
    val replaceTurned: Boolean,
    /** Ask about that each time. */
    val askTurned: Boolean,
    val columns: Int,
    val newestFirst: Boolean,
)

class SettingsStore(context: Context) {
    private val preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val mutableSettings = MutableStateFlow(
        Settings(
            deviceName = preferences.getString("deviceName", null) ?: Build.MODEL,
            alwaysReady = preferences.getBoolean("alwaysReady", false),
            pin = preferences.getString("pin", null).orEmpty(),
            // Not the old "keepLocation": that was on without anyone having asked for it.
            keepDetails = preferences.getBoolean("keepDetails", false),
            askToDelete = preferences.getBoolean("askToDelete", true),
            replaceTurned = preferences.getBoolean("replaceTurned", true),
            askTurned = preferences.getBoolean("askTurned", true),
            columns = preferences.getInt("columns", 4),
            newestFirst = preferences.getBoolean("newestFirst", false),
        ),
    )
    val settings: StateFlow<Settings> = mutableSettings.asStateFlow()

    fun update(change: (Settings) -> Settings) {
        mutableSettings.update(change)
        val now = mutableSettings.value
        preferences.edit {
            putString("deviceName", now.deviceName)
            putBoolean("alwaysReady", now.alwaysReady)
            putString("pin", now.pin)
            putBoolean("keepDetails", now.keepDetails)
            remove("keepLocation")
            putBoolean("askToDelete", now.askToDelete)
            putBoolean("replaceTurned", now.replaceTurned)
            putBoolean("askTurned", now.askTurned)
            putInt("columns", now.columns)
            putBoolean("newestFirst", now.newestFirst)
        }
    }
}
