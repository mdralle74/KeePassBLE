# KeePass BLE Starter (Android)

## Umfang
- Android Kotlin Grundgerüst (ohne externe UI-Abhängigkeiten)
- KDBX 3.1/4/4.1-Dateiauswahl und Entsperren mit Master-Passwort und optionaler Schlüsseldatei
- Aufklappbare Gruppen-/Eintragsansicht; Antippen eines Eintrags sendet sein Passwort über BLE
- Master-Passwort wird nach dem Entsperrversuch gelöscht; Zugangsdaten werden nicht gespeichert
- Datenbank manuell sperren und den Klartextzustand aus der Oberfläche entfernen
- BLE-Scan, Auswahl, GATT-Verbindung, Write-Characteristic
- UTF-8-Testtext sowie TAB/ENTER als Rohbytes
- STRG+ALT+ENTF sendet den UTF-8-Befehl `KEY:CTRL+ALT+DELETE\n`

**Wichtig:** Passwörter werden als UTF-8 über die BLE-Schreib-Characteristic gesendet, maximal 20 Bytes pro Eintrag; es gibt keine appseitige Verschlüsselung oder Fragmentierung. STRG+ALT+ENTF wird als Textbefehl `KEY:CTRL+ALT+DELETE\n` über BLE-NUS gesendet. Die ESP32-Firmware muss diesen Befehl als Tastenkombination interpretieren.

## Öffnen
1. Projektordner in Android Studio öffnen.
2. JDK 17 und Android SDK 34 verwenden.
3. Gradle synchronisieren (Gradle-Wrapper, Android Gradle Plugin 8.7.3, Kotlin 2.0.21).
4. Auf einem echten Android-Gerät mit BLE installieren.
5. BLE-UUIDs aus dem ESP32-Code übernehmen und zunächst nur Testtext senden.

## Wichtig
- Nordic UART Service ist als Standard vorbelegt (Service `6E400001-B5A3-F393-E0A9-E50E24DCCA9E`, Write-Characteristic `6E400002-B5A3-F393-E0A9-E50E24DCCA9E`); die Werte bleiben änderbar.
- Android 12+ benötigt BLUETOOTH_SCAN und BLUETOOTH_CONNECT zur Laufzeit.
- Die Datenbank wird nur im Arbeitsspeicher entsperrt. Nach Verwendung „Datenbank sperren“ wählen.
- Passwörter nur mit einem vertrauenswürdigen, abgesicherten BLE-Gerät verwenden.
- Derzeit werden UUIDs nicht dauerhaft gespeichert.
