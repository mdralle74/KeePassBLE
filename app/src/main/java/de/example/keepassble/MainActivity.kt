package de.example.keepassble

import android.Manifest
import android.app.AlertDialog
import android.app.Activity
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.res.ColorStateList
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Base64
import android.view.View
import android.widget.*
import android.util.Log
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import org.linguafranca.pwdb.Entry
import org.linguafranca.pwdb.Group
import org.linguafranca.pwdb.format.KdbxCredentials
import org.linguafranca.pwdb.kdbx.jackson.KdbxDatabase
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class MainActivity : FragmentActivity() {
    private lateinit var status: TextView
    private var bleSettingsStatus: TextView? = null
    private lateinit var vaultStatus: TextView
    private var devices: LinearLayout? = null
    private lateinit var entries: LinearLayout
    private lateinit var databaseSummary: TextView
    private lateinit var treeDatabaseSummary: TextView
    private lateinit var lockedScreen: LinearLayout
    private lateinit var treeContainer: LinearLayout
    private var databaseFileStatus: TextView? = null
    private var keyFileStatus: TextView? = null
    private lateinit var passwordInput: EditText
    private lateinit var unlockButton: Button
    private lateinit var biometricUnlockButton: Button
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
    private var bluetoothReceiverRegistered = false
    private var serviceUuidText = DEFAULT_SERVICE_UUID
    private var characteristicUuidText = DEFAULT_CHARACTERISTIC_UUID
    private val expandedGroupIds = mutableSetOf<String>()
    private var activeBiometricPrompt: BiometricPrompt? = null
    private var startupBiometricPromptShown = false
    private val handler = Handler(Looper.getMainLooper())
    private val stopScanRunnable = Runnable { stopScan() }
    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_ON -> if (reconnectEnabled) connectLastDevice()
                BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> {
                    connectionGeneration++
                    val connection = gatt
                    gatt = null
                    writable = null
                    connection?.let { closeGatt(it) }
                    setBleStatus("Bluetooth ist deaktiviert")
                }
            }
        }
    }
    private val reconnectRunnable = Runnable {
        if (reconnectEnabled) connectLastDevice()
    }
    private val adapter: BluetoothAdapter? by lazy { getSystemService(BluetoothManager::class.java).adapter }
    private val seen = mutableSetOf<String>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this).apply {
            setBackgroundColor(COLOR_BACKGROUND)
            clipToPadding = false
            setPadding(0, 0, 0, dp(20))
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(12))
        }
        scroll.addView(layout)
        setContentView(scroll)
        lockedScreen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layout.addView(this, matchWidthWrap())
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            lockedScreen.addView(this, matchWidthWrap())
        }
        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            topBar.addView(this)
        }
        heading.addView(TextView(this).apply {
            text = "KeePass BLE"
            textSize = 23f
            setTextColor(COLOR_TEXT)
            setTypeface(typeface, Typeface.BOLD)
        })
        heading.addView(TextView(this).apply {
            text = "Dein Passwort-Tresor"
            textSize = 13f
            setTextColor(COLOR_SECONDARY_TEXT)
            setPadding(0, dp(2), 0, 0)
        })
        topBar.addView(createCtrlAltDelButton(), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(44)
        ).apply {
            marginStart = dp(6)
            marginEnd = dp(6)
        })
        val settingsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            topBar.addView(this)
        }
        fun settingsIcon(icon: Int, description: String, action: () -> Unit) {
            settingsRow.addView(ImageButton(this).apply {
                setImageResource(icon)
                contentDescription = description
                tooltipText = description
                setColorFilter(COLOR_PRIMARY)
                setPadding(dp(12), dp(12), dp(12), dp(12))
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                background = rippleBackground(COLOR_SURFACE, dp(16))
                setOnClickListener { action() }
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                    marginStart = dp(6)
                }
            })
        }
        settingsIcon(android.R.drawable.ic_menu_manage, "KeePass-Datei-Einstellungen") { showDatabaseSettings() }
        settingsIcon(android.R.drawable.stat_sys_data_bluetooth, "BLE-Einstellungen und Gerät auswählen") { showBleSettings() }

        status = TextView(this).apply {
            text = "Nicht verbunden"
            textSize = 13f
            setTextColor(COLOR_SECONDARY_TEXT)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = roundedBackground(COLOR_STATUS_NEUTRAL, dp(14))
            lockedScreen.addView(this, matchWidthWrap().apply { topMargin = dp(20) })
        }

        addSectionHeading(lockedScreen, "TRESOR", "KDBX-Datenbank sicher entsperren")
        val vaultCard = createCard().also {
            lockedScreen.addView(it, matchWidthWrap().apply { topMargin = dp(10) })
        }
        databaseSummary = TextView(this).apply {
            text = "Keine KDBX-Datei ausgewählt"
            textSize = 13f
            setTextColor(COLOR_SECONDARY_TEXT)
            setCompoundDrawablesWithIntrinsicBounds(android.R.drawable.ic_menu_save, 0, 0, 0)
            compoundDrawablePadding = dp(10)
            vaultCard.addView(this, matchWidthWrap())
        }
        passwordInput = EditText(this).apply {
            hint = "Master-Passwort"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            textSize = 16f
            setTextColor(COLOR_TEXT)
            setHintTextColor(COLOR_SECONDARY_TEXT)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = roundedBackground(COLOR_INPUT, dp(12))
            vaultCard.addView(this, matchWidthWrap().apply { topMargin = dp(16) })
        }
        unlockButton = Button(this).apply {
            text = "Datenbank entsperren"
            styleActionButton(this, COLOR_PRIMARY, Color.WHITE)
            setOnClickListener { unlockDatabase() }
            vaultCard.addView(this, matchWidthWrap().apply { topMargin = dp(12) })
        }
        biometricUnlockButton = Button(this).apply {
            text = "Mit Fingerabdruck entsperren"
            styleActionButton(this, COLOR_PRIMARY_LIGHT, COLOR_PRIMARY)
            setOnClickListener { unlockWithBiometrics() }
            vaultCard.addView(this, matchWidthWrap().apply { topMargin = dp(8) })
        }
        biometricUnlockButton.visibility = View.GONE
        Button(this).apply {
            text = "Datenbank sperren"
            styleActionButton(this, COLOR_SURFACE, COLOR_SECONDARY_TEXT)
            setOnClickListener { lockDatabase() }
            vaultCard.addView(this, matchWidthWrap().apply { topMargin = dp(8) })
        }
        vaultStatus = TextView(this).apply {
            text = "Datenbank gesperrt"
            textSize = 13f
            setTextColor(COLOR_SECONDARY_TEXT)
            setPadding(0, dp(12), 0, 0)
            vaultCard.addView(this, matchWidthWrap())
        }

        TextView(this).apply {
            text = "Keine appseitige Verschlüsselung; maximal 100 UTF-8-Bytes pro Übertragung."
            textSize = 12f
            setTextColor(COLOR_SECONDARY_TEXT)
            setPadding(dp(2), dp(4), dp(2), dp(10))
            lockedScreen.addView(this, matchWidthWrap())
        }
        treeContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layout.addView(this, matchWidthWrap())
        }
        val treeToolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12))
            treeContainer.addView(this, matchWidthWrap())
        }
        val treeTitle = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            treeToolbar.addView(this, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        treeTitle.addView(TextView(this).apply {
            text = "Einträge"
            textSize = 21f
            setTextColor(COLOR_TEXT)
            setTypeface(typeface, Typeface.BOLD)
        })
        treeDatabaseSummary = TextView(this).apply {
            textSize = 12f
            setTextColor(COLOR_SECONDARY_TEXT)
            treeTitle.addView(this)
        }
        treeToolbar.addView(createCtrlAltDelButton(), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(44)
        ).apply { marginStart = dp(8) })
        Button(this).apply {
            text = "Sperren"
            styleActionButton(this, COLOR_INPUT, COLOR_TEXT)
            setOnClickListener { lockDatabase() }
            treeToolbar.addView(this, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(44)
            ).apply { marginStart = dp(8) })
        }
        entries = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            treeContainer.addView(this, matchWidthWrap())
        }

        addSectionHeading(lockedScreen, "TASTATUR", "Schnellaktionen über BLE")
        val keyboardCard = createCard().apply {
            orientation = LinearLayout.HORIZONTAL
            lockedScreen.addView(this, matchWidthWrap().apply { topMargin = dp(10) })
        }
        Button(this).apply {
            text = "TAB senden"
            styleActionButton(this, COLOR_INPUT, COLOR_TEXT)
            setOnClickListener { send("\t") }
            keyboardCard.addView(this, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
                marginEnd = dp(8)
            })
        }
        Button(this).apply {
            text = "ENTER senden"
            styleActionButton(this, COLOR_INPUT, COLOR_TEXT)
            setOnClickListener { send("\n") }
            keyboardCard.addView(this, LinearLayout.LayoutParams(0, dp(48), 1f))
        }
        serviceUuidText = preferences.getString(KEY_SERVICE_UUID, DEFAULT_SERVICE_UUID) ?: DEFAULT_SERVICE_UUID
        characteristicUuidText = preferences.getString(KEY_CHARACTERISTIC_UUID, DEFAULT_CHARACTERISTIC_UUID) ?: DEFAULT_CHARACTERISTIC_UUID

        restoreDocumentSettings()
        updateBiometricUnlockButton()
        val bluetoothFilter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(bluetoothStateReceiver, bluetoothFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(bluetoothStateReceiver, bluetoothFilter)
        }
        bluetoothReceiverRegistered = true
        connectLastDevice()
    }

    private fun addSectionHeading(parent: LinearLayout, title: String, subtitle: String) {
        parent.addView(TextView(this).apply {
            text = title
            textSize = 12f
            setTextColor(COLOR_PRIMARY)
            setTypeface(typeface, Typeface.BOLD)
            letterSpacing = 0.08f
            setPadding(dp(2), dp(24), dp(2), 0)
        }, matchWidthWrap())
        parent.addView(TextView(this).apply {
            text = subtitle
            textSize = 13f
            setTextColor(COLOR_SECONDARY_TEXT)
            setPadding(dp(2), dp(4), dp(2), 0)
        }, matchWidthWrap())
    }

    private fun createCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = rippleBackground(COLOR_SURFACE, dp(18), COLOR_BORDER)
    }

    private fun roundedBackground(color: Int, radius: Int, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius.toFloat()
            strokeColor?.let { setStroke(dp(1), it) }
        }

    private fun rippleBackground(
        color: Int,
        radius: Int,
        strokeColor: Int? = null
    ): RippleDrawable = RippleDrawable(
        ColorStateList.valueOf(COLOR_RIPPLE),
        roundedBackground(color, radius, strokeColor),
        null
    )

    private fun styleActionButton(button: Button, backgroundColor: Int, textColor: Int) {
        button.isAllCaps = false
        button.textSize = 13f
        button.setTypeface(button.typeface, Typeface.BOLD)
        button.setTextColor(textColor)
        button.minimumHeight = dp(42)
        button.setPadding(dp(10), dp(6), dp(10), dp(6))
        button.background = rippleBackground(backgroundColor, dp(13))
    }

    private fun createCtrlAltDelButton(): Button = Button(this).apply {
        text = "Strg+Alt+Entf"
        contentDescription = "STRG+ALT+ENTF senden"
        styleActionButton(this, COLOR_DANGER_LIGHT, COLOR_DANGER)
        textSize = 12f
        setOnClickListener { sendCtrlAltDelete() }
    }

    private fun matchWidthWrap() =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

    private fun updateDatabaseSummary() {
        if (!::databaseSummary.isInitialized) return
        val summary = databaseUri?.let { displayName(it) } ?: "Keine KDBX-Datei ausgewählt"
        val color = if (databaseUri == null) COLOR_SECONDARY_TEXT else COLOR_TEXT
        databaseSummary.text = summary
        databaseSummary.setTextColor(color)
        if (::treeDatabaseSummary.isInitialized) {
            treeDatabaseSummary.text = summary
            treeDatabaseSummary.setTextColor(color)
        }
    }

    private fun updateDatabaseViewMode() {
        if (!::lockedScreen.isInitialized || !::treeContainer.isInitialized) return
        val unlocked = unlockedDatabase != null
        lockedScreen.visibility = if (unlocked) View.GONE else View.VISIBLE
        treeContainer.visibility = if (unlocked) View.VISIBLE else View.GONE
    }

    override fun onPostResume() {
        super.onPostResume()
        if (startupBiometricPromptShown) return
        startupBiometricPromptShown = true
        if (hasBiometricCredential()) {
            window.decorView.post {
                if (!isFinishing && !isDestroyed && hasBiometricCredential()) {
                    unlockWithBiometrics()
                }
            }
        }
    }

    private fun showDatabaseSettings() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 8, 32, 0)
        }
        fun addButton(title: String, action: () -> Unit) {
            content.addView(Button(this).apply {
                text = title
                setOnClickListener { action() }
            })
        }

        databaseFileStatus = TextView(this).apply {
            text = databaseUri?.let { "KDBX: ${displayName(it)}" } ?: "Keine KDBX-Datei ausgewählt"
            setPadding(0, 8, 0, 8)
            content.addView(this)
        }
        addButton("KeePass-Datei auswählen") { openDocumentPicker(REQUEST_DATABASE_FILE) }
        keyFileStatus = TextView(this).apply {
            text = keyFileUri?.let { "Schlüsseldatei: ${displayName(it)}" } ?: "Keine Schlüsseldatei ausgewählt"
            setPadding(0, 8, 0, 8)
            content.addView(this)
        }
        addButton("Schlüsseldatei auswählen (optional)") { openDocumentPicker(REQUEST_KEY_FILE) }

        AlertDialog.Builder(this)
            .setTitle("KeePass-Datei-Einstellungen")
            .setView(content)
            .setPositiveButton("Fertig", null)
            .show()
    }

    private fun openDocumentPicker(requestCode: Int) {
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "*/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            },
            requestCode
        )
    }

    private fun showBleSettings() {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 8, 32, 0)
        }
        val scroll = ScrollView(this).apply { addView(content) }
        fun addButton(title: String, action: () -> Unit) {
            content.addView(Button(this).apply {
                text = title
                setOnClickListener { action() }
            })
        }
        fun addUuidField(title: String, initialValue: String, key: String, changed: (String) -> Unit) {
            val field = EditText(this).apply {
                hint = title
                setSingleLine(true)
                setText(initialValue)
            }
            content.addView(field)
            rememberText(field, key, changed)
        }

        bleSettingsStatus = TextView(this).apply {
            text = status.text
            setPadding(0, 8, 0, 8)
            content.addView(this)
        }
        addUuidField("Service UUID", serviceUuidText, KEY_SERVICE_UUID) { serviceUuidText = it }
        addUuidField("Write Characteristic UUID", characteristicUuidText, KEY_CHARACTERISTIC_UUID) { characteristicUuidText = it }
        addButton("BLE-Geräte suchen") { requestAndScan() }
        devices = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            content.addView(this)
        }
        addButton("Verbindung trennen") { disconnectManually() }

        val dialog = AlertDialog.Builder(this)
            .setTitle("BLE-Einstellungen")
            .setView(scroll)
            .setPositiveButton("Fertig", null)
            .create()
        dialog.setOnDismissListener {
            if (scanning) stopScan()
            devices = null
            bleSettingsStatus = null
        }
        dialog.show()
    }

    @Deprecated("Platform file picker callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val result = data ?: return
        val uri: Uri = result.data ?: return
        when (requestCode) {
            REQUEST_DATABASE_FILE -> {
                if (databaseUri != uri) {
                    clearBiometricCredential()
                    expandedGroupIds.clear()
                }
                databaseUri = uri
                updateDatabaseSummary()
                databaseFileStatus?.text = "KDBX: ${displayName(uri)}"
                rememberDocument(KEY_DATABASE_URI, uri, result.flags)
                loadExpandedGroups()
                lockDatabase()
            }
            REQUEST_KEY_FILE -> {
                if (keyFileUri != uri) clearBiometricCredential()
                keyFileUri = uri
                keyFileStatus?.text = "Schlüsseldatei: ${displayName(uri)}"
                rememberDocument(KEY_KEY_FILE_URI, uri, result.flags)
                lockDatabase()
            }
        }
    }

    private fun restoreDocumentSettings() {
        databaseUri = preferences.getString(KEY_DATABASE_URI, null)?.let(Uri::parse)
        keyFileUri = preferences.getString(KEY_KEY_FILE_URI, null)?.let(Uri::parse)
        updateDatabaseSummary()
        databaseFileStatus?.text = databaseUri?.let { "KDBX: ${displayName(it)}" } ?: "Keine KDBX-Datei ausgewählt"
        keyFileStatus?.text = keyFileUri?.let { "Schlüsseldatei: ${displayName(it)}" } ?: "Keine Schlüsseldatei ausgewählt"
        loadExpandedGroups()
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

    private fun rememberText(field: EditText, key: String, changed: (String) -> Unit = {}) {
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val value = s?.toString().orEmpty()
                preferences.edit().putString(key, value).apply()
                changed(value)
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
        readDatabase(source, keyFile, password, offerBiometricSetup = true)
    }

    private fun readDatabase(source: Uri, keyFile: Uri?, password: ByteArray, offerBiometricSetup: Boolean) {
        val attempt = ++unlockAttempt
        unlockButton.isEnabled = false
        biometricUnlockButton.isEnabled = false
        vaultStatus.text = "Datenbank wird entsperrt …"

        databaseExecutor.execute {
            try {
                val credentials = if (keyFile == null) {
                    KdbxCredentials(password)
                } else {
                    val keyStream = openDocumentInputStream(keyFile, "Schlüsseldatei")
                    keyStream.use { KdbxCredentials(password, it) }
                }
                val input = openDocumentInputStream(source, "KDBX-Datei")
                    .let { stream ->
                        BufferedInputStream(stream).apply {
                            mark(8)
                            val header = ByteArray(8)
                            val read = read(header, 0, header.size)
                            reset()
                            if (read < 8 || !isKdbxHeader(header)) {
                                close()
                                throw IllegalStateException("Ungültige KDBX-Datei oder nicht vollständig synchronisiert")
                            }
                        }
                    }
                val database = input.use { KdbxDatabase.read(credentials, it) }
                val databaseEntries = database.findEntries("")
                val passwordForBiometrics = if (offerBiometricSetup && !hasBiometricCredential()) password.copyOf() else null

                runOnUiThread {
                    if (isFinishing || isDestroyed || attempt != unlockAttempt) {
                        passwordForBiometrics?.fill(0)
                        return@runOnUiThread
                    }
                    unlockedDatabase = database
                    updateDatabaseViewMode()
                    unlockButton.isEnabled = true
                    biometricUnlockButton.isEnabled = true
                    passwordInput.text.clear()
                    setVaultStatus("Entsperrt: ${databaseEntries.size} Einträge")
                    entries.removeAllViews()
                    renderGroup(database.getRootGroup(), entries)
                    passwordForBiometrics?.let { offerBiometricSetup(it) }
                }
            } catch (e: Exception) {
                Log.e("KeePassBLE", "KDBX entsperren fehlgeschlagen", e)
                runOnUiThread {
                    if (isFinishing || isDestroyed || attempt != unlockAttempt) return@runOnUiThread
                    if (!offerBiometricSetup && databaseUri == source && keyFileUri == keyFile) {
                        clearBiometricCredential()
                    }
                    unlockButton.isEnabled = true
                    biometricUnlockButton.isEnabled = true
                    passwordInput.text.clear()
                    setVaultStatus(formatUnlockFailure(e))
                }
            } finally {
                password.fill(0)
            }
        }
    }

    private fun openDocumentInputStream(uri: Uri, description: String): InputStream {
        var lastFailure: IOException? = null
        repeat(2) { attempt ->
            try {
                return contentResolver.openInputStream(uri)
                    ?: throw IOException("$description kann nicht geöffnet werden")
            } catch (e: SecurityException) {
                throw SecurityException("$description-Berechtigung ist abgelaufen", e)
            } catch (e: IOException) {
                lastFailure = e
                if (attempt == 0) Thread.sleep(300)
            }
        }
        throw IOException("$description kann nicht aus OneDrive oder dem gewählten Speicher gelesen werden", lastFailure)
    }

    private fun formatUnlockFailure(error: Exception): String {
        if (error is IllegalStateException && error.message?.contains("Ungültige KDBX-Datei", ignoreCase = true) == true) {
            return "Entsperren fehlgeschlagen: KDBX-Datei ist unvollständig oder keine gültige KDBX-Datei. OneDrive-Synchronisierung prüfen."
        }
        if (error is SecurityException) {
            return "Entsperren fehlgeschlagen: Dateizugriff abgelaufen. Datei erneut auswählen."
        }
        if (error is IOException) {
            val openFailure = error.message?.contains("gelesen werden", ignoreCase = true) == true ||
                error.message?.contains("nicht geöffnet werden", ignoreCase = true) == true
            if (openFailure) {
                val cloudHint = if (databaseUri?.authority?.contains("onedrive", ignoreCase = true) == true ||
                    databaseUri?.authority?.contains("skydrive", ignoreCase = true) == true
                ) "Synchronisierung oder Internet prüfen und Datei lokal verfügbar machen." else
                    "Cloud-Synchronisierung, Internet und Datei-Zugriff prüfen."
                return "Entsperren fehlgeschlagen: $cloudHint"
            }
        }
        return "Entsperren fehlgeschlagen: Passwort oder Schlüsseldatei prüfen."
    }

    private fun isKdbxHeader(header: ByteArray): Boolean {
        val prefix = byteArrayOf(0x03, 0xd9.toByte(), 0xa2.toByte(), 0x9a.toByte())
        val suffix = byteArrayOf(0x67, 0xfb.toByte(), 0x4b, 0xb5.toByte())
        val suffixAlternative = byteArrayOf(0x67, 0xfb.toByte(), 0x4b, 0xbc.toByte())
        if (!header.copyOfRange(0, 4).contentEquals(prefix)) return false
        return header.copyOfRange(4, 8).contentEquals(suffix) ||
            header.copyOfRange(4, 8).contentEquals(suffixAlternative)
    }

    private fun offerBiometricSetup(password: ByteArray) {
        if (BiometricManager.from(this).canAuthenticate(BIOMETRIC_AUTHENTICATORS) != BiometricManager.BIOMETRIC_SUCCESS) {
            password.fill(0)
            toast("Fingerabdruck nicht verfügbar oder nicht eingerichtet")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Fingerabdruck-Entsperren")
            .setMessage("Master-Passwort verschlüsselt speichern und künftig mit Fingerabdruck entsperren?")
            .setPositiveButton("Einrichten") { _, _ -> savePasswordWithBiometrics(password) }
            .setNegativeButton("Nicht jetzt") { _, _ -> password.fill(0) }
            .setOnCancelListener { password.fill(0) }
            .show()
    }

    private fun savePasswordWithBiometrics(password: ByteArray) {
        try {
            val cipher = createBiometricCipher(Cipher.ENCRYPT_MODE)
            val prompt = newBiometricPrompt(
                onSuccess = { authenticatedCipher ->
                    try {
                        val encryptedPassword = authenticatedCipher.doFinal(password)
                        preferences.edit()
                            .putString(KEY_BIOMETRIC_PASSWORD, Base64.encodeToString(encryptedPassword, Base64.NO_WRAP))
                            .putString(KEY_BIOMETRIC_IV, Base64.encodeToString(authenticatedCipher.iv, Base64.NO_WRAP))
                            .putString(KEY_BIOMETRIC_DATABASE_URI, databaseUri?.toString())
                            .putString(KEY_BIOMETRIC_KEY_FILE_URI, keyFileUri?.toString())
                            .apply()
                        updateBiometricUnlockButton()
                        toast("Fingerabdruck-Entsperren eingerichtet")
                    } catch (e: Exception) {
                        Log.e("KeePassBLE", "Biometrisches Speichern fehlgeschlagen", e)
                        clearBiometricCredential()
                        toast("Fingerabdruck-Entsperren konnte nicht eingerichtet werden")
                    } finally {
                        password.fill(0)
                        activeBiometricPrompt = null
                    }
                },
                onError = { message ->
                    password.fill(0)
                    activeBiometricPrompt = null
                    setVaultStatus(message)
                }
            )
            activeBiometricPrompt = prompt
            prompt.authenticate(biometricPromptInfo("Master-Passwort sichern"), BiometricPrompt.CryptoObject(cipher))
        } catch (e: Exception) {
            password.fill(0)
            Log.e("KeePassBLE", "Biometrischer Schlüssel konnte nicht erstellt werden", e)
            toast("Fingerabdruck-Entsperren konnte nicht eingerichtet werden")
        }
    }

    private fun unlockWithBiometrics() {
        val source = databaseUri ?: return toast("Bitte zuerst eine KDBX-Datei auswählen")
        if (!hasBiometricCredential()) {
            clearBiometricCredential()
            return toast("Bitte die Datenbank zuerst mit Master-Passwort entsperren")
        }
        if (BiometricManager.from(this).canAuthenticate(BIOMETRIC_AUTHENTICATORS) != BiometricManager.BIOMETRIC_SUCCESS) {
            return toast("Fingerabdruck nicht verfügbar oder nicht eingerichtet")
        }

        biometricUnlockButton.isEnabled = false
        val keyFile = keyFileUri
        try {
            val encryptedPassword = Base64.decode(
                preferences.getString(KEY_BIOMETRIC_PASSWORD, null),
                Base64.NO_WRAP
            )
            val iv = Base64.decode(preferences.getString(KEY_BIOMETRIC_IV, null), Base64.NO_WRAP)
            val cipher = createBiometricCipher(Cipher.DECRYPT_MODE, iv)
            val prompt = newBiometricPrompt(
                onSuccess = { authenticatedCipher ->
                    activeBiometricPrompt = null
                    val password = try {
                        authenticatedCipher.doFinal(encryptedPassword)
                    } catch (e: Exception) {
                        Log.e("KeePassBLE", "Biometrisches Entsperren fehlgeschlagen", e)
                        clearBiometricCredential()
                        setVaultStatus("Biometrische Zugangsdaten ungültig; bitte manuell entsperren")
                        return@newBiometricPrompt
                    }
                    passwordInput.text.clear()
                    readDatabase(source, keyFile, password, offerBiometricSetup = false)
                },
                onError = { message ->
                    activeBiometricPrompt = null
                    biometricUnlockButton.isEnabled = true
                    setVaultStatus(message)
                }
            )
            activeBiometricPrompt = prompt
            prompt.authenticate(biometricPromptInfo("KeePass-Datenbank entsperren"), BiometricPrompt.CryptoObject(cipher))
        } catch (e: Exception) {
            biometricUnlockButton.isEnabled = true
            Log.e("KeePassBLE", "Biometrischer Schlüssel nicht verfügbar", e)
            clearBiometricCredential()
            toast("Fingerabdruck-Schlüssel ungültig; bitte manuell entsperren")
        }
    }

    private fun newBiometricPrompt(
        onSuccess: (Cipher) -> Unit,
        onError: (String) -> Unit
    ): BiometricPrompt = BiometricPrompt(
        this,
        ContextCompat.getMainExecutor(this),
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val cipher = result.cryptoObject?.cipher
                if (cipher == null) {
                    onError("Biometrische Entsperrung fehlgeschlagen")
                } else {
                    onSuccess(cipher)
                }
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                onError("Fingerabdruck nicht bestätigt: $errString")
            }
        }
    )

    private fun biometricPromptInfo(title: String): BiometricPrompt.PromptInfo =
        BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle("Mit eingerichtetem Fingerabdruck bestätigen")
            .setNegativeButtonText("Abbrechen")
            .setAllowedAuthenticators(BIOMETRIC_AUTHENTICATORS)
            .build()

    private fun createBiometricCipher(mode: Int, iv: ByteArray? = null): Cipher {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val key = if (mode == Cipher.ENCRYPT_MODE) {
            val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val keySpec = KeyGenParameterSpec.Builder(
                BIOMETRIC_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setUserAuthenticationRequired(true)
                .setInvalidatedByBiometricEnrollment(true)
            if (Build.VERSION.SDK_INT >= 30) {
                keySpec.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            } else {
                keySpec.setUserAuthenticationValidityDurationSeconds(-1)
            }
            keyGenerator.init(keySpec.build())
            keyGenerator.generateKey()
        } else {
            keyStore.getKey(BIOMETRIC_KEY_ALIAS, null) as? SecretKey
                ?: throw IllegalStateException("Biometrischer Keystore-Schlüssel fehlt")
        }

        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            if (mode == Cipher.ENCRYPT_MODE) {
                init(mode, key)
            } else {
                init(mode, key, GCMParameterSpec(128, iv ?: throw IllegalArgumentException("IV fehlt")))
            }
        }
    }

    private fun hasBiometricCredential(): Boolean =
        preferences.getString(KEY_BIOMETRIC_PASSWORD, null) != null &&
            preferences.getString(KEY_BIOMETRIC_IV, null) != null &&
            preferences.getString(KEY_BIOMETRIC_DATABASE_URI, null) == databaseUri?.toString() &&
            preferences.getString(KEY_BIOMETRIC_KEY_FILE_URI, null) == keyFileUri?.toString()

    private fun clearBiometricCredential() {
        preferences.edit()
            .remove(KEY_BIOMETRIC_PASSWORD)
            .remove(KEY_BIOMETRIC_IV)
            .remove(KEY_BIOMETRIC_DATABASE_URI)
            .remove(KEY_BIOMETRIC_KEY_FILE_URI)
            .apply()
        try {
            KeyStore.getInstance(ANDROID_KEYSTORE).apply {
                load(null)
                deleteEntry(BIOMETRIC_KEY_ALIAS)
            }
        } catch (e: Exception) {
            Log.w("KeePassBLE", "Biometrischer Schlüssel konnte nicht entfernt werden", e)
        }
        if (::biometricUnlockButton.isInitialized) updateBiometricUnlockButton()
    }

    private fun updateBiometricUnlockButton() {
        if (!::biometricUnlockButton.isInitialized) return
        biometricUnlockButton.visibility = if (hasBiometricCredential()) View.VISIBLE else View.GONE
    }

    private fun setVaultStatus(message: String) {
        if (!::vaultStatus.isInitialized) return
        vaultStatus.text = message
        vaultStatus.setTextColor(
            when {
                message.startsWith("Entsperrt") -> COLOR_SUCCESS
                message.contains("fehlgeschlagen", ignoreCase = true) ||
                    message.contains("ungültig", ignoreCase = true) -> COLOR_DANGER
                else -> COLOR_SECONDARY_TEXT
            }
        )
    }

    private fun expandedGroupsPreferenceKey(): String = "$KEY_EXPANDED_GROUPS:${databaseUri ?: "none"}"

    private fun loadExpandedGroups() {
        expandedGroupIds.clear()
        val saved = preferences.getStringSet(expandedGroupsPreferenceKey(), emptySet()).orEmpty()
        expandedGroupIds.addAll(saved)
    }

    private fun saveExpandedGroup(group: Group, expanded: Boolean) {
        val id = group.getUuid().toString()
        if (expanded) expandedGroupIds.add(id) else expandedGroupIds.remove(id)
        preferences.edit()
            .putStringSet(expandedGroupsPreferenceKey(), expandedGroupIds.toSet())
            .apply()
    }

    private fun renderGroup(group: Group, parent: LinearLayout) {
        group.getGroups()
            .filterNot { it.isRecycleBin() }
            .sortedByDescending { it.getUuid().toString() in expandedGroupIds }
            .forEach { childGroup ->
            val groupId = childGroup.getUuid().toString()
            val expanded = groupId in expandedGroupIds
            val children = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, 0, 0)
                visibility = if (expanded) View.VISIBLE else View.GONE
            }
            val name = childGroup.getName().orEmpty().ifBlank { "(ohne Gruppe)" }
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                background = rippleBackground(COLOR_GROUP, dp(13))
                isFocusable = true
                isClickable = true
            }
            val arrow = TextView(this).apply {
                text = if (expanded) "⌄" else "›"
                textSize = 22f
                setTextColor(COLOR_PRIMARY)
                setPadding(0, 0, dp(10), 0)
            }
            header.addView(arrow)
            header.addView(TextView(this).apply {
                text = name
                textSize = 15f
                setTextColor(COLOR_TEXT)
                setTypeface(typeface, Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            parent.addView(header, matchWidthWrap().apply {
                topMargin = dp(6)
                bottomMargin = dp(6)
            })
            parent.addView(children, matchWidthWrap())
            renderGroup(childGroup, children)
            header.setOnClickListener {
                val isExpanded = children.visibility == View.VISIBLE
                children.visibility = if (isExpanded) View.GONE else View.VISIBLE
                arrow.text = if (isExpanded) "›" else "⌄"
                saveExpandedGroup(childGroup, expanded = !isExpanded)
            }
        }

        group.getEntries().forEach { entry ->
            val title = entry.getProperty(Entry.STANDARD_PROPERTY_NAME_TITLE)
                .orEmpty()
                .ifBlank { "(ohne Titel)" }
            val username = entry.getProperty(Entry.STANDARD_PROPERTY_NAME_USER_NAME).orEmpty()
            val row = createCard().apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                row.addView(this, matchWidthWrap())
            }
            val initial = title.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
            header.addView(TextView(this).apply {
                text = initial
                textSize = 14f
                setTextColor(COLOR_PRIMARY)
                setTypeface(typeface, Typeface.BOLD)
                gravity = android.view.Gravity.CENTER
                background = roundedBackground(COLOR_PRIMARY_LIGHT, dp(24))
            }, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(12) })
            val details = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            details.addView(TextView(this).apply {
                text = title
                textSize = 14f
                setTextColor(COLOR_TEXT)
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            if (username.isNotBlank()) {
                details.addView(TextView(this).apply {
                    text = username
                    textSize = 12f
                    setTextColor(COLOR_SECONDARY_TEXT)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
            }
            header.addView(details, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val actions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                row.addView(this, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) })
            }
            Button(this).apply {
                text = "PW"
                contentDescription = "Nur Passwort von $title senden, danach Enter"
                styleActionButton(this, COLOR_PRIMARY_LIGHT, COLOR_PRIMARY)
                textSize = 11f
                setOnClickListener { sendEntryPassword(entry) }
                actions.addView(this, LinearLayout.LayoutParams(
                    0,
                    dp(40),
                    1f
                ).apply { marginEnd = dp(6) })
            }
            Button(this).apply {
                text = "User + PW"
                contentDescription = "Benutzername und Passwort von $title senden, danach Enter"
                styleActionButton(this, COLOR_PRIMARY_LIGHT, COLOR_PRIMARY)
                textSize = 11f
                setOnClickListener { sendEntryCredentials(entry) }
                actions.addView(this, LinearLayout.LayoutParams(
                    0,
                    dp(40),
                    1f
                ))
            }
            parent.addView(row, matchWidthWrap().apply {
                topMargin = dp(4)
                bottomMargin = dp(4)
            })
        }
    }

    private fun sendEntryPassword(entry: Entry) {
        val password = entry.getProperty(Entry.STANDARD_PROPERTY_NAME_PASSWORD)
        if (password.isNullOrEmpty()) {
            toast("Der Eintrag enthält kein Passwort")
            return
        }
        send("$password\n")
    }

    private fun sendEntryCredentials(entry: Entry) {
        val username = entry.getProperty(Entry.STANDARD_PROPERTY_NAME_USER_NAME)
        if (username.isNullOrEmpty()) {
            toast("Der Eintrag enthält keinen Benutzernamen")
            return
        }
        val password = entry.getProperty(Entry.STANDARD_PROPERTY_NAME_PASSWORD)
        if (password.isNullOrEmpty()) {
            toast("Der Eintrag enthält kein Passwort")
            return
        }
        send("$username\t$password\n")
    }

    private fun lockDatabase() {
        unlockAttempt++
        unlockedDatabase = null
        if (::entries.isInitialized) entries.removeAllViews()
        updateDatabaseViewMode()
        setVaultStatus("Datenbank gesperrt")
        if (::passwordInput.isInitialized) passwordInput.text.clear()
        if (::unlockButton.isInitialized) unlockButton.isEnabled = true
    }

    private fun permissions(): Array<String> = if (Build.VERSION.SDK_INT >= 31)
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun connectLastDevice() {
        val address = reconnectAddress ?: preferences.getString(KEY_LAST_DEVICE_ADDRESS, null) ?: return
        reconnectAddress = address
        reconnectEnabled = true
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            setBleStatus("Bluetooth-Berechtigung für automatische Verbindung erforderlich")
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQUEST_AUTO_CONNECT)
            return
        }
        val bluetooth = adapter
        if (bluetooth == null) {
            setBleStatus("Bluetooth ist nicht verfügbar")
            return
        }
        if (!bluetooth.isEnabled) {
            setBleStatus("Bluetooth aktivieren, um automatisch zu verbinden")
            return
        }
        try {
            connect(bluetooth.getRemoteDevice(address))
        } catch (e: IllegalArgumentException) {
            preferences.edit().remove(KEY_LAST_DEVICE_ADDRESS).apply()
            reconnectAddress = null
            reconnectEnabled = false
            setBleStatus("Gespeichertes BLE-Gerät ist ungültig")
        } catch (e: SecurityException) {
            setBleStatus("Bluetooth-Berechtigung fehlt")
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
                setBleStatus("Bluetooth-Berechtigung fehlt")
            }
        }
        setBleStatus("Getrennt")
    }

    private fun scheduleReconnect() {
        if (!reconnectEnabled || reconnectAddress == null) return
        handler.removeCallbacks(reconnectRunnable)
        val delay = reconnectDelayMs
        reconnectDelayMs = (reconnectDelayMs * 2).coerceAtMost(MAX_RECONNECT_DELAY_MS)
        runOnUiThread { setBleStatus("BLE getrennt; neuer Verbindungsversuch in ${delay / 1_000}s") }
        handler.postDelayed(reconnectRunnable, delay)
    }

    private fun setBleStatus(message: String) {
        status.text = message
        val connected = message.contains("bereit", ignoreCase = true) ||
            message.startsWith("Verbunden", ignoreCase = true)
        val inProgress = message.contains("Suche", ignoreCase = true) ||
            message.contains("Verbinde", ignoreCase = true)
        val backgroundColor = when {
            connected -> COLOR_STATUS_CONNECTED
            inProgress -> COLOR_STATUS_PENDING
            else -> COLOR_STATUS_NEUTRAL
        }
        val textColor = if (connected) COLOR_SUCCESS else COLOR_SECONDARY_TEXT
        status.setTextColor(textColor)
        status.background = roundedBackground(backgroundColor, dp(14))
        bleSettingsStatus?.text = message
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
                setBleStatus("Bluetooth-Berechtigung fehlt; automatische Verbindung nicht möglich")
            }
        }
    }

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            if (!seen.add(device.address)) return
            runOnUiThread {
                val name = result.scanRecord?.deviceName ?: "Unbekannt"
                devices?.addView(Button(this@MainActivity).apply {
                    text = "$name (${device.address})"
                    setOnClickListener { connect(device) }
                })
            }
        }
        override fun onScanFailed(errorCode: Int) { runOnUiThread { scanning = false; setBleStatus("Scanfehler: $errorCode") } }
    }

    private fun scan() {
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null) { setBleStatus("Bluetooth aktivieren"); return }
        if (scanning) return
        seen.clear()
        devices?.removeAllViews()
        scanning = true
        setBleStatus("Suche läuft (10 Sekunden)")
        try {
            scanner.startScan(callback)
        } catch (_: SecurityException) {
            setBleStatus("Bluetooth-Berechtigung fehlt")
            scanning = false
            return
        }
        handler.removeCallbacks(stopScanRunnable)
        handler.postDelayed(stopScanRunnable, 10_000)
    }

    private fun stopScan() {
        handler.removeCallbacks(stopScanRunnable)
        if (!scanning) return
        try {
            adapter?.bluetoothLeScanner?.stopScan(callback)
        } catch (_: SecurityException) {
            setBleStatus("Bluetooth-Berechtigung fehlt")
        }
        scanning = false
    }

    private fun connect(device: BluetoothDevice) {
        val service = runCatching { UUID.fromString(serviceUuidText.trim()) }.getOrNull()
        val characteristic = runCatching { UUID.fromString(characteristicUuidText.trim()) }.getOrNull()
        if (service == null || characteristic == null) { setBleStatus("Bitte gültige Service- und Characteristic-UUID eintragen"); return }
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            reconnectAddress = device.address
            reconnectEnabled = true
            preferences.edit().putString(KEY_LAST_DEVICE_ADDRESS, reconnectAddress).apply()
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
                        runOnUiThread { setBleStatus("Verbunden; BLE-Dienste werden gesucht") }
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
                    runOnUiThread {
                        setBleStatus(if (supported) "BLE verbunden, Schreiben bereit" else "Schreib-Characteristic nicht gefunden")
                    }
                }
            })
            if (connection == null) {
                setBleStatus("BLE-Verbindung konnte nicht gestartet werden")
                scheduleReconnect()
                return
            }
            gatt = connection
            setBleStatus("Verbinde mit ${device.name ?: device.address} …")
        } catch (_: SecurityException) {
            setBleStatus("Bluetooth-Berechtigung fehlt")
        }
    }

    private fun failConnection(connection: BluetoothGatt, message: String) {
        if (gatt === connection) gatt = null
        writable = null
        closeGatt(connection)
        runOnUiThread { setBleStatus(message) }
        scheduleReconnect()
    }

    private fun send(text: String) {
        if (text.isEmpty()) return
        sendBytes(text.toByteArray(Charsets.UTF_8))
    }

    private fun sendCtrlAltDelete() {
        sendBytes(byteArrayOf(CMD_CTRL_ALT_DEL.toByte()))
    }

    private fun sendBytes(bytes: ByteArray) {
        val g = gatt ?: return toast("Nicht verbunden")
        val c = writable ?: return toast("Keine Schreib-Characteristic")
        if (bytes.isEmpty()) return
        // Intentionally no fragmentation: protocol/MTU must be confirmed before transmitting secrets.
        if (bytes.size > MAX_WRITE_BYTES) return toast("Maximal $MAX_WRITE_BYTES UTF-8-Bytes")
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

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        super.onDestroy()
        activeBiometricPrompt?.cancelAuthentication()
        activeBiometricPrompt = null
        reconnectEnabled = false
        handler.removeCallbacks(reconnectRunnable)
        lockDatabase()
        databaseExecutor.shutdownNow()
        stopScan()
        connectionGeneration++
        gatt?.let { closeGatt(it) }
        gatt = null
        if (bluetoothReceiverRegistered) {
            unregisterReceiver(bluetoothStateReceiver)
            bluetoothReceiverRegistered = false
        }
    }

    companion object {
        private val COLOR_BACKGROUND = Color.rgb(245, 247, 251)
        private val COLOR_SURFACE = Color.WHITE
        private val COLOR_BORDER = Color.rgb(230, 234, 241)
        private val COLOR_TEXT = Color.rgb(30, 41, 59)
        private val COLOR_SECONDARY_TEXT = Color.rgb(100, 116, 139)
        private val COLOR_PRIMARY = Color.rgb(49, 73, 145)
        private val COLOR_PRIMARY_LIGHT = Color.rgb(232, 237, 251)
        private val COLOR_INPUT = Color.rgb(244, 246, 250)
        private val COLOR_GROUP = Color.rgb(239, 243, 250)
        private val COLOR_STATUS_NEUTRAL = Color.rgb(238, 242, 247)
        private val COLOR_STATUS_CONNECTED = Color.rgb(226, 244, 236)
        private val COLOR_STATUS_PENDING = Color.rgb(255, 246, 224)
        private val COLOR_SUCCESS = Color.rgb(31, 122, 79)
        private val COLOR_DANGER = Color.rgb(175, 54, 63)
        private val COLOR_DANGER_LIGHT = Color.rgb(253, 235, 236)
        private val COLOR_RIPPLE = Color.rgb(190, 199, 222)
        private const val REQUEST_SCAN = 7
        private const val REQUEST_AUTO_CONNECT = 8
        private const val REQUEST_DATABASE_FILE = 100
        private const val REQUEST_KEY_FILE = 101
        private const val KEY_DATABASE_URI = "database_uri"
        private const val KEY_KEY_FILE_URI = "key_file_uri"
        private const val KEY_SERVICE_UUID = "service_uuid"
        private const val KEY_CHARACTERISTIC_UUID = "characteristic_uuid"
        private const val KEY_LAST_DEVICE_ADDRESS = "last_ble_device"
        private const val DEFAULT_SERVICE_UUID = "6E400001-B5A3-F393-E0A9-E50E24DCCA9E"
        private const val DEFAULT_CHARACTERISTIC_UUID = "6E400002-B5A3-F393-E0A9-E50E24DCCA9E"
        private const val INITIAL_RECONNECT_DELAY_MS = 2_000L
        private const val MAX_RECONNECT_DELAY_MS = 30_000L
        private const val MAX_WRITE_BYTES = 100
        private const val CMD_CTRL_ALT_DEL = 0x1D
        private const val BIOMETRIC_AUTHENTICATORS = BiometricManager.Authenticators.BIOMETRIC_STRONG
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val BIOMETRIC_KEY_ALIAS = "keepass_ble_biometric_key"
        private const val KEY_BIOMETRIC_PASSWORD = "biometric_password"
        private const val KEY_BIOMETRIC_IV = "biometric_iv"
        private const val KEY_BIOMETRIC_DATABASE_URI = "biometric_database_uri"
        private const val KEY_BIOMETRIC_KEY_FILE_URI = "biometric_key_file_uri"
        private const val KEY_EXPANDED_GROUPS = "expanded_group_ids"
    }
}
