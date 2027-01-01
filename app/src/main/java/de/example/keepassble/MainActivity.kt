package de.example.keepassble

import android.Manifest
import android.app.AlertDialog
import android.app.Activity
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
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
import java.io.IOException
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
        label("KeePass BLE")
        status = TextView(this).apply { text = "Nicht verbunden"; layout.addView(this) }
        val settingsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            layout.addView(this)
        }
        fun settingsIcon(icon: Int, description: String, action: () -> Unit) {
            settingsRow.addView(ImageButton(this).apply {
                setImageResource(icon)
                contentDescription = description
                tooltipText = description
                setPadding(dp(16), dp(12), dp(16), dp(12))
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setOnClickListener { action() }
                layoutParams = LinearLayout.LayoutParams(0, dp(56), 1f)
            })
        }
        settingsIcon(android.R.drawable.ic_menu_manage, "KeePass-Datei-Einstellungen") { showDatabaseSettings() }
        settingsIcon(android.R.drawable.stat_sys_data_bluetooth, "BLE-Einstellungen und Gerät auswählen") { showBleSettings() }
        passwordInput = field("Master-Passwort").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        unlockButton = button("Datenbank entsperren") { unlockDatabase() }
        biometricUnlockButton = button("Mit Fingerabdruck entsperren") { unlockWithBiometrics() }
        biometricUnlockButton.visibility = View.GONE
        button("Datenbank sperren") { lockDatabase() }
        vaultStatus = TextView(this).apply { text = "Datenbank gesperrt"; layout.addView(this) }
        label("KeePass-Einträge")
        TextView(this).apply {
            text = "Keine appseitige Verschlüsselung; maximal 100 UTF-8-Bytes pro Passwort."
            layout.addView(this)
        }
        entries = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layout.addView(this) }
        serviceUuidText = preferences.getString(KEY_SERVICE_UUID, DEFAULT_SERVICE_UUID) ?: DEFAULT_SERVICE_UUID
        characteristicUuidText = preferences.getString(KEY_CHARACTERISTIC_UUID, DEFAULT_CHARACTERISTIC_UUID) ?: DEFAULT_CHARACTERISTIC_UUID
        button("TAB senden") { send("\t") }
        button("ENTER senden") { send("\n") }
        button("STRG+ALT+ENTF senden") { send("KEY:CTRL+ALT+DELETE\n") }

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
                    val keyStream = contentResolver.openInputStream(keyFile)
                        ?: throw IOException("Schlüsseldatei kann nicht geöffnet werden")
                    keyStream.use { KdbxCredentials(password, it) }
                }
                val input = contentResolver.openInputStream(source)
                    ?: throw IOException("KDBX-Datei kann nicht geöffnet werden")
                val database = input.use { KdbxDatabase.read(credentials, it) }
                val databaseEntries = database.findEntries("")
                val passwordForBiometrics = if (offerBiometricSetup && !hasBiometricCredential()) password.copyOf() else null

                runOnUiThread {
                    if (isFinishing || isDestroyed || attempt != unlockAttempt) {
                        passwordForBiometrics?.fill(0)
                        return@runOnUiThread
                    }
                    unlockedDatabase = database
                    unlockButton.isEnabled = true
                    biometricUnlockButton.isEnabled = true
                    passwordInput.text.clear()
                    vaultStatus.text = "Entsperrt: ${databaseEntries.size} Einträge"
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
                    vaultStatus.text = "Entsperren fehlgeschlagen. Passwort, Schlüsseldatei und KDBX-Datei prüfen."
                }
            } finally {
                password.fill(0)
            }
        }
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
        if (::vaultStatus.isInitialized) vaultStatus.text = message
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
        group.getGroups().filterNot { it.isRecycleBin() }.forEach { childGroup ->
            val groupId = childGroup.getUuid().toString()
            val expanded = groupId in expandedGroupIds
            val children = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(28, 0, 0, 0)
                visibility = if (expanded) View.VISIBLE else View.GONE
            }
            val name = childGroup.getName().orEmpty().ifBlank { "(ohne Gruppe)" }
            val header = TextView(this).apply {
                text = "${if (expanded) "[-]" else "[+]"} $name"
                textSize = 16f
                isFocusable = true
                setPadding(0, 12, 0, 12)
            }
            parent.addView(header)
            parent.addView(children)
            renderGroup(childGroup, children)
            header.setOnClickListener {
                val isExpanded = children.visibility == View.VISIBLE
                children.visibility = if (isExpanded) View.GONE else View.VISIBLE
                header.text = "${if (isExpanded) "[+]" else "[-]"} $name"
                saveExpandedGroup(childGroup, expanded = !isExpanded)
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
        val g = gatt ?: return toast("Nicht verbunden")
        val c = writable ?: return toast("Keine Schreib-Characteristic")
        if (text.isEmpty()) return
        val bytes = text.toByteArray(Charsets.UTF_8)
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
