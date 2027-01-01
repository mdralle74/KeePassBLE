# KeePass BLE (Android)

## Umfang
- Android Kotlin Grundgerüst (ohne externe UI-Abhängigkeiten)
- `KeePassBLE_icon.png` wird als adaptives Android-App-Icon verwendet
- KDBX 3.1/4/4.1-Dateiauswahl und Entsperren mit Master-Passwort und optionaler Schlüsseldatei
- Oben öffnen zwei nebeneinanderliegende Einstellungs-Icons getrennte KeePass-Datei- und BLE-Einstellungsdialoge
- Aufgeräumte Kartenansicht mit Tresorstatus, gruppierten Zugangsdaten samt Benutzernamen und Schnellaktionen
- Nach dem Entsperren wird nur der Eintragsbaum mit einer Sperr-Aktion angezeigt; im gesperrten Zustand bleiben die Entsperr- und Einstellungen erreichbar
- Eingeklappte Gruppen-/Eintragsansicht; Gruppen lassen sich aufklappen. Der Eintragsname steht über den kompakten Tasten „PW“ und „User + PW“
- Optionales Fingerabdruck-Entsperren: Master-Passwort wird nur nach Bestätigung verschlüsselt gespeichert und ist durch den Android-Keystore an starke Biometrie gebunden; beim App-Start wird es automatisch angeboten
- Der Treeview-Aufklappzustand wird pro KDBX-Datei gespeichert; aufgeklappte Gruppen stehen innerhalb ihrer Ebene zuerst
- Datenbank manuell sperren und den Klartextzustand aus der Oberfläche entfernen
- KDBX-/Schlüsseldatei-Auswahl und BLE-UUIDs werden lokal gespeichert; die Dateiauswahl nutzt Androids dauerhafte Leseberechtigung
- Letztes BLE-Gerät wird beim App-Start automatisch verbunden; solange die App geöffnet ist, folgen nach Verbindungsfehlern Wiederholungen mit wachsendem Abstand (maximal 30 Sekunden)
- BLE-Verbindung wird nach manuellem Trennen nicht automatisch neu aufgebaut
- UTF-8-Testtext sowie TAB/ENTER als Rohbytes
- STRG+ALT+ENTF-Schaltfläche oben in beiden Ansichten; sendet das Firmware-Steuerbyte `0x1D`

**Wichtig:** Zugangsdaten werden als UTF-8 über die BLE-Schreib-Characteristic gesendet, maximal 100 Bytes pro Übertragung; es gibt keine appseitige Verschlüsselung oder Fragmentierung. „PW“ sendet Passwort und ENTER; „User + PW“ sendet Benutzername, TAB, Passwort und ENTER. STRG+ALT+ENTF wird als einzelnes Byte `0x1D` über BLE-NUS gesendet. Die ESP32-Firmware interpretiert dieses Steuerbyte als Tastenkombination.

## Öffnen
1. Projektordner in Android Studio öffnen.
2. JDK 17 und Android SDK 34 verwenden.
3. Gradle synchronisieren (Gradle-Wrapper, Android Gradle Plugin 8.7.3, Kotlin 2.0.21).
4. Auf einem echten Android-Gerät mit BLE installieren.
5. BLE-UUIDs aus dem ESP32-Code übernehmen und zunächst nur Testtext senden.

`assembleDebug` legt zusätzlich `apk/KeePasBLE.apk` im Projektstamm ab.

## Wichtig
- Nordic UART Service ist als Standard vorbelegt (Service `6E400001-B5A3-F393-E0A9-E50E24DCCA9E`, Write-Characteristic `6E400002-B5A3-F393-E0A9-E50E24DCCA9E`); die Werte bleiben änderbar.
- Android 12+ benötigt BLUETOOTH_SCAN und BLUETOOTH_CONNECT zur Laufzeit.
- Das zuletzt verbundene BLE-Gerät wird über seine Geräteadresse gespeichert. Beim App-Start ist Bluetooth eingeschaltet und die Bluetooth-Berechtigung erteilt; bei ausgeschaltetem Bluetooth verbindet sich die App nach erneutem Einschalten.
- Nach dem Update KDBX-/Schlüsseldatei einmal neu auswählen und das BLE-Gerät einmal verbinden; ältere App-Versionen haben diese Einstellungen noch nicht gespeichert.
- Nach erfolgreichem manuellem Entsperren kann Fingerabdruck-Entsperren eingerichtet werden. Eine Änderung der KDBX- oder Schlüsseldatei entfernt die gespeicherten biometrischen Zugangsdaten; nach Änderung der Fingerabdruck-Registrierung kann das Master-Passwort erneut erforderlich sein. Schlägt das biometrische Öffnen fehl, werden die gespeicherten Zugangsdaten gelöscht und können nach manuellem Entsperren neu eingerichtet werden.
- Werden KDBX- oder Schlüsseldatei im Dateimanager verschoben/gelöscht oder die App-Berechtigung entzogen, muss die Datei erneut ausgewählt werden.
- Beim Öffnen von OneDrive-Dateien versucht die App den Dokumentenstream zweimal zu lesen. Bei fehlendem Netzwerk oder abgelaufener Berechtigung weist die Statusmeldung auf Synchronisierung beziehungsweise erneute Dateiauswahl hin.
- Die Datenbank wird nur im Arbeitsspeicher entsperrt. Nach Verwendung „Datenbank sperren“ wählen.
- Passwörter nur mit einem vertrauenswürdigen, abgesicherten BLE-Gerät verwenden.

## Lizenz
- Eigene Projektdateien stehen unter Apache-2.0; siehe [LICENSE](./LICENSE).
- Drittanbieterkomponenten behalten ihre jeweiligen Lizenzen; siehe [NOTICE](./NOTICE) und [THIRD_PARTY_NOTICES.md](./THIRD_PARTY_NOTICES.md).
