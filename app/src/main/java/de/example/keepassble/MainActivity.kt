package de.example.keepassble

import android.Manifest
import android.app.Activity
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.*
import android.util.Log
import org.linguafranca.pwdb.Entry
import org.linguafranca.pwdb.Group
import org.linguafranca.pwdb.format.KdbxCredentials
import org.linguafranca.pwdb.kdbx.jackson.KdbxDatabase
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var vaultStatus: TextView
    private lateinit var devices: LinearLayout
    private lateinit var entries: LinearLayout
    private lateinit var databaseFileStatus: TextView
    private lateinit var keyFileStatus: TextView
    private lateinit var passwordInput: EditText
    private lateinit var unlockButton: Button
    private lateinit var serviceInput: EditText
    private lateinit var characteristicInput: EditText
    private lateinit var messageInput: EditText
    private var databaseUri: Uri? = null
    private var keyFileUri: Uri? = null
    private var unlockedDatabase: KdbxDatabase? = null
    private var unlockAttempt = 0
    private val databaseExecutor = Executors.newSingleThreadExecutor()
    private val preferences by lazy { getSharedPreferences("keepass_ble_settings", MODE_PRIVATE) }
    private var gatt: BluetoothGatt? = null
    private var writable: BluetoothGattCharacteristic? = null
    private var scanning = false
    private var reconnectEnabled = false
    private var reconnectAddress: String? = null
    private var reconnectDelayMs = 2_000L
    private var connectionGeneration = 0
    private val handler = Handler(Looper.getMainLooper())
    private val reconnectRunnable = Runnable {
        if (reconnectEnabled) connectLastDevice()
    }
    private val adapter: BluetoothAdapter? by lazy { getSystemService(BluetoothManager::class.java).adapter }
    private val seen = mutableSetOf<String>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(28, 28, 28, 28) }
        scroll.addView(layout); setContentView(scroll)
        fun label(s: String) { layout.addView(TextView(this).apply { text = s; textSize = 19f; setPadding(0, 14, 0, 8) }) }
        fun button(s: String, action: () -> Unit): Button = Button(this).apply {
            text = s
            setOnClickListener { action() }
            layout.addView(this)
        }
        fun field(hint: String): EditText = EditText(this).also { it.hint = hint; it.setSingleLine(true); layout.addView(it) }
        label("KeePass BLE Starter")
        status = TextView(this).apply { text = "Nicht verbunden"; layout.addView(this) }
        label("KeePass-Datei")
        button("KDBX-Datei auswählen") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type = "*/*"; addCategory(Intent.CATEGORY_OPENABLE) }, 100)
        }
        databaseFileStatus = TextView(this).apply { text = "Keine KDBX-Datei ausgewählt"; layout.addView(this) }
        button("Schlüsseldatei auswählen (optional)") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type = "*/*"; addCategory(Intent.CATEGORY_OPENABLE) }, 101)
        }
        keyFileStatus = TextView(this).apply { text = "Keine Schlüsseldatei ausgewählt"; layout.addView(this) }
        passwordInput = field("Master-Passwort").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        unlockButton = button("Datenbank entsperren") { unlockDatabase() }
        button("Datenbank sperren") { lockDatabase() }
        vaultStatus = TextView(this).apply { text = "Datenbank gesperrt"; layout.addView(this) }
        label("Einträge (Antippen sendet das Passwort)")
        TextView(this).apply {
            text = "Keine appseitige Verschlüsselung; maximal 20 UTF-8-Bytes pro Passwort."
            layout.addView(this)
        }
        entries = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layout.addView(this) }
        label("BLE Serial (UUIDs vom ESP32 eintragen)")
        serviceInput = field("Service UUID").apply {
            setText(preferences.getString(KEY_SERVICE_UUID, DEFAULT_SERVICE_UUID))
        }
        characteristicInput = field("Write Characteristic UUID").apply {
            setText(preferences.getString(KEY_CHARACTERISTIC_UUID, DEFAULT_CHARACTERISTIC_UUID))
        }
        rememberText(serviceInput, KEY_SERVICE_UUID)
        rememberText(characteristicInput, KEY_CHARACTERISTIC_UUID)
        button("BLE-Geräte suchen") { requestAndScan() }
        devices = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layout.addView(this) }
        button("Verbindung trennen") { disconnectManually() }
        label("Testübertragung (keine echten Passwörter verwenden)")
        messageInput = field("Testtext")
        button("Testtext senden (UTF-8)") { send(messageInput.text.toString()) }
        button("TAB senden") { send("\t") }
        button("ENTER senden") { send("\n") }
        button("STRG+ALT+ENTF senden") { send("KEY:CTRL+ALT+DELETE\n") }

        restoreDocumentSettings()
        connectLastDevice()
    }

    @Deprecated("Platform file picker callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val result = data ?: return
        val uri: Uri = result.data ?: return
        when (requestCode) {
            100 -> {
                databaseUri = uri
                databaseFileStatus.text = "KDBX: ${displayName(uri)}"
                rememberDocument(KEY_DATABASE_URI, uri, result.flags)
                lockDatabase()
            }
            101 -> {
                keyFileUri = uri
                keyFileStatus.text = "Schlüsseldatei: ${displayName(uri)}"
                rememberDocument(KEY_KEY_FILE_URI, uri, result.flags)
                lockDatabase()
            }
        }
    }

    private fun restoreDocumentSettings() {
        databaseUri = preferences.getString(KEY_DATABASE_URI, null)?.let(Uri::parse)
        keyFileUri = preferences.getString(KEY_KEY_FILE_URI, null)?.let(Uri::parse)
        databaseFileStatus.text = databaseUri?.let { "KDBX: ${displayName(it)}" } ?: "Keine KDBX-Datei ausgewählt"
        keyFileStatus.text = keyFileUri?.let { "Schlüsseldatei: ${displayName(it)}" } ?: "Keine Schlüsseldatei ausgewählt"
    }

    private fun rememberDocument(key: String, uri: Uri, resultFlags: Int) {
        val readFlag = resultFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION
        val persistableFlag = resultFlags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        if (readFlag == 0 || persistableFlag == 0) {
            toast("Der Dateizugriff kann nicht dauerhaft gespeichert werden")
            return
        }
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            Log.w("KeePassBLE", "Dateizugriff konnte nicht dauerhaft gespeichert werden", e)
            toast("Der Dateizugriff kann nicht dauerhaft gespeichert werden")
            return
        }

        val previous = preferences.getString(key, null)?.let(Uri::parse)
        if (previous != null && previous != uri) releaseDocumentPermission(previous)
        preferences.edit().putString(key, uri.toString()).apply()
    }

    private fun releaseDocumentPermission(uri: Uri) {
        if (contentResolver.persistedUriPermissions.none { it.uri == uri }) return
        try {
            contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            Log.w("KeePassBLE", "Alter Dateizugriff konnte nicht freigegeben werden", e)
        }
    }

    private fun rememberText(field: EditText, key: String) {
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                preferences.edit().putString(key, s?.toString().orEmpty()).apply()
            }
        })
    }

    private fun displayName(uri: Uri): String = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: uri.lastPathSegment ?: "Datei"
    } catch (_: SecurityException) {
        uri.lastPathSegment ?: "Datei"
    }

    private fun unlockDatabase() {
        val source = databaseUri ?: return toast("Bitte zuerst eine KDBX-Datei auswählen")
        val keyFile = keyFileUri
        val password = passwordInput.text.toString().toByteArray(Charsets.UTF_8)
        val attempt = ++unlockAttempt
        unlockButton.isEnabled = false
        vaultStatus.text = "Datenbank wird entsperrt …"

        databaseExecutor.execute {
            try {
                val credentials = if (keyFile == null) {
                    KdbxCredentials(password)
                } else {
                    val keyStream = contentResolver.openInputStream(keyFile)
                        ?: throw IOException("Schlüsseldatei kann nicht geöffnet werden")
                    keyStream.use { KdbxCredentials(password, it) }
                }
                val input = contentResolver.openInputStream(source)
                    ?: throw IOException("KDBX-Datei kann nicht geöffnet werden")
                val database = input.use { KdbxDatabase.read(credentials, it) }
                val databaseEntries = database.findEntries("")

                runOnUiThread {
                    if (isFinishing || isDestroyed || attempt != unlockAttempt) return@runOnUiThread
                    unlockedDatabase = database
                    unlockButton.isEnabled = true
                    passwordInput.text.clear()
                    vaultStatus.text = "Entsperrt: ${databaseEntries.size} Einträge"
                    entries.removeAllViews()
                    renderGroup(database.getRootGroup(), entries)
                }
            } catch (e: Exception) {
                Log.e("KeePassBLE", "KDBX entsperren fehlgeschlagen", e)
                runOnUiThread {
                    if (isFinishing || isDestroyed || attempt != unlockAttempt) return@runOnUiThread
                    unlockButton.isEnabled = true
                    passwordInput.text.clear()
                    vaultStatus.text = "Entsperren fehlgeschlagen. Passwort, Schlüsseldatei und KDBX-Datei prüfen."
                }
            } finally {
                password.fill(0)
            }
        }
    }

    private fun renderGroup(group: Group, parent: LinearLayout) {
        group.getGroups().filterNot { it.isRecycleBin() }.forEach { childGroup ->
            val children = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(28, 0, 0, 0)
            }
            val name = childGroup.getName().orEmpty().ifBlank { "(ohne Gruppe)" }
            val header = TextView(this).apply {
                text = "[-] $name"
                textSize = 16f
                isFocusable = true
                setPadding(0, 12, 0, 12)
            }
            parent.addView(header)
            parent.addView(children)
            renderGroup(childGroup, children)
            header.setOnClickListener {
                val expanded = children.visibility == View.VISIBLE
                children.visibility = if (expanded) View.GONE else View.VISIBLE
                header.text = "${if (expanded) "[+]" else "[-]"} $name"
            }
        }

        group.getEntries().forEach { entry ->
            val title = entry.getProperty(Entry.STANDARD_PROPERTY_NAME_TITLE)
                .orEmpty()
                .ifBlank { "(ohne Titel)" }
            parent.addView(Button(this).apply {
                text = title
                setOnClickListener { sendEntryPassword(entry) }
            })
        }
    }

    private fun sendEntryPassword(entry: Entry) {
        val password = entry.getProperty(Entry.STANDARD_PROPERTY_NAME_PASSWORD)
        if (password.isNullOrEmpty()) {
            toast("Der Eintrag enthält kein Passwort")
            return
        }
        send(password)
    }

    private fun lockDatabase() {
        unlockAttempt++
        unlockedDatabase = null
        if (::entries.isInitialized) entries.removeAllViews()
        if (::vaultStatus.isInitialized) vaultStatus.text = "Datenbank gesperrt"
        if (::passwordInput.isInitialized) passwordInput.text.clear()
        if (::unlockButton.isInitialized) unlockButton.isEnabled = true
    }

    private fun permissions(): Array<String> = if (Build.VERSION.SDK_INT >= 31)
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun connectLastDevice() {
        val address = reconnectAddress ?: preferences.getString(KEY_LAST_DEVICE_ADDRESS, null) ?: return
        reconnectAddress = address
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            status.text = "Bluetooth-Berechtigung für automatische Verbindung erforderlich"
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQUEST_AUTO_CONNECT)
            return
        }
        val bluetooth = adapter
        if (bluetooth == null) {
            status.text = "Bluetooth ist nicht verfügbar"
            return
        }
        if (!bluetooth.isEnabled) {
            status.text = "Bluetooth aktivieren, um automatisch zu verbinden"
            return
        }
        reconnectEnabled = true
        try {
            connect(bluetooth.getRemoteDevice(address))
        } catch (e: IllegalArgumentException) {
            preferences.edit().remove(KEY_LAST_DEVICE_ADDRESS).apply()
            reconnectAddress = null
            reconnectEnabled = false
            status.text = "Gespeichertes BLE-Gerät ist ungültig"
        } catch (e: SecurityException) {
            status.text = "Bluetooth-Berechtigung fehlt"
        }
    }

    private fun disconnectManually() {
        reconnectEnabled = false
        handler.removeCallbacks(reconnectRunnable)
        connectionGeneration++
        val connection = gatt
        gatt = null
        writable = null
        if (connection != null) {
            try {
                connection.disconnect()
                connection.close()
            } catch (_: SecurityException) {
                status.text = "Bluetooth-Berechtigung fehlt"
            }
        }
        status.text = "Getrennt"
    }

    private fun scheduleReconnect() {
        if (!reconnectEnabled || reconnectAddress == null) return
        handler.removeCallbacks(reconnectRunnable)
        val delay = reconnectDelayMs
        reconnectDelayMs = (reconnectDelayMs * 2).coerceAtMost(MAX_RECONNECT_DELAY_MS)
        runOnUiThread { status.text = "BLE getrennt; neuer Verbindungsversuch in ${delay / 1_000}s" }
        handler.postDelayed(reconnectRunnable, delay)
    }

    private fun closeGatt(connection: BluetoothGatt) {
        try {
            connection.close()
        } catch (_: SecurityException) {
            Log.w("KeePassBLE", "GATT-Verbindung konnte nicht geschlossen werden")
        }
    }

    private fun requestAndScan() {
        val missing = permissions().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) { requestPermissions(missing.toTypedArray(), REQUEST_SCAN); return }
        scan()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_SCAN && grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) scan()
        if (requestCode == REQUEST_AUTO_CONNECT) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                connectLastDevice()
            } else {
                status.text = "Bluetooth-Berechtigung fehlt; automatische Verbindung nicht möglich"
            }
        }
    }

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            if (!seen.add(device.address)) return
            runOnUiThread {
                val name = result.scanRecord?.deviceName ?: "Unbekannt"
                devices.addView(Button(this@MainActivity).apply {
                    text = "$name (${device.address})"
                    setOnClickListener { connect(device) }
                })
            }
        }
        override fun onScanFailed(errorCode: Int) { runOnUiThread { status.text = "Scanfehler: $errorCode" } }
    }

    private fun scan() {
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null) { status.text = "Bluetooth aktivieren"; return }
        if (scanning) return
        seen.clear(); devices.removeAllViews()
        scanning = true; status.text = "Suche läuft (10 Sekunden)"
        try { scanner.startScan(callback) } catch (e: SecurityException) { status.text = "Bluetooth-Berechtigung fehlt"; scanning = false; return }
        handler.postDelayed({
            try { scanner.stopScan(callback) } catch (_: SecurityException) {}
            scanning = false
        }, 10_000)
    }

    private fun connect(device: BluetoothDevice) {
        val service = runCatching { UUID.fromString(serviceInput.text.toString().trim()) }.getOrNull()
        val characteristic = runCatching { UUID.fromString(characteristicInput.text.toString().trim()) }.getOrNull()
        if (service == null || characteristic == null) { status.text = "Bitte gültige Service- und Characteristic-UUID eintragen"; return }
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            reconnectAddress = device.address
            reconnectEnabled = true
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQUEST_AUTO_CONNECT)
            return
        }

        reconnectAddress = device.address
        reconnectEnabled = true
        handler.removeCallbacks(reconnectRunnable)
        val generation = ++connectionGeneration
        val previous = gatt
        gatt = null
        writable = null
        if (previous != null) closeGatt(previous)

        try {
            val connection = device.connectGatt(this, false, object : BluetoothGattCallback() {
                override fun onConnectionStateChange(g: BluetoothGatt, statusCode: Int, newState: Int) {
                    if (generation != connectionGeneration || g !== gatt) {
                        closeGatt(g)
                        return
                    }
                    if (newState == BluetoothProfile.STATE_CONNECTED && statusCode == BluetoothGatt.GATT_SUCCESS) {
                        reconnectAddress = g.device.address
                        preferences.edit().putString(KEY_LAST_DEVICE_ADDRESS, reconnectAddress).apply()
                        runOnUiThread { status.text = "Verbunden; BLE-Dienste werden gesucht" }
                        val discovered = try {
                            g.discoverServices()
                        } catch (_: SecurityException) {
                            false
                        }
                        if (!discovered) failConnection(g, "BLE-Dienste konnten nicht gesucht werden")
                    } else {
                        failConnection(g, "Nicht verbunden ($statusCode)")
                    }
                }

                override fun onServicesDiscovered(g: BluetoothGatt, statusCode: Int) {
                    if (generation != connectionGeneration || g !== gatt) {
                        closeGatt(g)
                        return
                    }
                    if (statusCode != BluetoothGatt.GATT_SUCCESS) {
                        failConnection(g, "BLE-Dienste konnten nicht geladen werden ($statusCode)")
                        return
                    }
                    val c = g.getService(service)?.getCharacteristic(characteristic)
                    val supported = c != null && c.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                    writable = if (supported) c else null
                    if (supported) reconnectDelayMs = INITIAL_RECONNECT_DELAY_MS
                    runOnUiThread { status.text = if (supported) "BLE verbunden, Schreiben bereit" else "Schreib-Characteristic nicht gefunden" }
                }
            })
            if (connection == null) {
                status.text = "BLE-Verbindung konnte nicht gestartet werden"
                scheduleReconnect()
                return
            }
            gatt = connection
            status.text = "Verbinde mit ${device.name ?: device.address} …"
        } catch (_: SecurityException) {
            status.text = "Bluetooth-Berechtigung fehlt"
        }
    }

    private fun failConnection(connection: BluetoothGatt, message: String) {
        if (gatt === connection) gatt = null
        writable = null
        closeGatt(connection)
        runOnUiThread { status.text = message }
        scheduleReconnect()
    }

    private fun send(text: String) {
        val g = gatt ?: return toast("Nicht verbunden")
        val c = writable ?: return toast("Keine Schreib-Characteristic")
        if (text.isEmpty()) return
        val bytes = text.toByteArray(Charsets.UTF_8)
        // Intentionally no fragmentation: protocol/MTU must be confirmed before transmitting secrets.
        if (bytes.size > 20) return toast("Maximal 20 UTF-8-Bytes im Starter")
        val mode = if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0)
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                val result = g.writeCharacteristic(c, bytes, mode)
                if (result != BluetoothStatusCodes.SUCCESS) toast("Schreibfehler: $result")
            } else {
                @Suppress("DEPRECATION") c.writeType = mode
                @Suppress("DEPRECATION") c.value = bytes
                @Suppress("DEPRECATION") if (!g.writeCharacteristic(c)) toast("Schreibvorgang fehlgeschlagen")
            }
        } catch (_: SecurityException) { toast("Bluetooth-Berechtigung fehlt") }
    }
    private fun toast(message: String) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
    override fun onDestroy() {
        super.onDestroy()
        reconnectEnabled = false
        handler.removeCallbacks(reconnectRunnable)
        lockDatabase()
        databaseExecutor.shutdownNow()
        if (scanning) try { adapter?.bluetoothLeScanner?.stopScan(callback) } catch (_: SecurityException) {}
        connectionGeneration++
        gatt?.let { closeGatt(it) }
        gatt = null
    }

    companion object {
        private const val REQUEST_SCAN = 7
        private const val REQUEST_AUTO_CONNECT = 8
        private const val KEY_DATABASE_URI = "database_uri"
        private const val KEY_KEY_FILE_URI = "key_file_uri"
        private const val KEY_SERVICE_UUID = "service_uuid"
        private const val KEY_CHARACTERISTIC_UUID = "characteristic_uuid"
        private const val KEY_LAST_DEVICE_ADDRESS = "last_ble_device"
        private const val DEFAULT_SERVICE_UUID = "6E400001-B5A3-F393-E0A9-E50E24DCCA9E"
        private const val DEFAULT_CHARACTERISTIC_UUID = "6E400002-B5A3-F393-E0A9-E50E24DCCA9E"
        private const val INITIAL_RECONNECT_DELAY_MS = 2_000L
        private const val MAX_RECONNECT_DELAY_MS = 30_000L
    }
}
