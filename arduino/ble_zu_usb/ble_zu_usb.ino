
#include <Arduino.h>
#include "tusb.h"
#include "USB.h"
#include "USBHIDKeyboard.h"
#include <NimBLEDevice.h>

// =====================================================
// ESP32-S3 BLE -> USB HID
// Deutsches QWERTZ / UTF-8 / AltGr
// =====================================================

USBHIDKeyboard Keyboard;

// Nordic UART Service
#define SERVICE_UUID "6E400001-B5A3-F393-E0A9-E50E24DCCA9E"
#define RX_UUID      "6E400002-B5A3-F393-E0A9-E50E24DCCA9E"
#define TX_UUID      "6E400003-B5A3-F393-E0A9-E50E24DCCA9E"

#define QUEUE_SIZE 2048

QueueHandle_t charQueue = nullptr;

NimBLECharacteristic* txCharacteristic = nullptr;

volatile bool bleConnected = false;
bool usbConnected = false;

// =====================================================
// USB HID: Physische HID-Taste senden
// =====================================================

// Deutsche Tastatur:
// 0x34 = Taste Ä
// 0x33 = Taste Ö
// 0x2F = Taste Ü
// 0x2D = Taste ß

void tapRaw(uint8_t key, bool shift = false) {

  // Vorherigen Tastenzustand zurücksetzen
  Keyboard.releaseAll();
  delay(5);

  if (shift) {
    Keyboard.pressRaw(0xE1);
  }

  Keyboard.pressRaw(key);
  delay(10);

  // Beide Tasten gemeinsam freigeben
  Keyboard.releaseAll();
  delay(10);
}

// AltGr + Taste
void tapAltGr(uint8_t key) {

  Keyboard.pressRaw(0xE6);  // Right Alt / AltGr
  Keyboard.pressRaw(key);

  delay(5);

  Keyboard.releaseAll();

  delay(3);
}

// =====================================================
// Unicode-Ausgabe
// =====================================================


void outputUnicode(uint32_t cp) {

  switch (cp) {

    case '\r':
      return;

    case '\n':
      Keyboard.write(KEY_RETURN);
      return;

    case '\t':
      Keyboard.write(KEY_TAB);
      return;

    case '\b':
      Keyboard.write(KEY_BACKSPACE);
      return;

    // Deutsche Umlaute
    case 0x00E4:
      tapRaw(0x34);
      return;

    case 0x00C4:
      tapRaw(0x34, true);
      return;

    case 0x00F6:
      tapRaw(0x33);
      return;

    case 0x00D6:
      tapRaw(0x33, true);
      return;

    case 0x00FC:
      tapRaw(0x2F);
      return;

    case 0x00DC:
      tapRaw(0x2F, true);
      return;

    case 0x00DF:
      tapRaw(0x2D);
      return;

    case 0x20AC:
      tapAltGr(0x08);
      return;

    // Slash: Shift + 7
    case '/':
      tapRaw(0x24, true);
      return;

    // Fragezeichen: Shift + ß-Taste
    case '?':
      tapRaw(0x2D, true);
      return;

    default:
      break;
  }

  if (cp >= 32 && cp <= 126) {
    Keyboard.write((uint8_t)cp);
  }
}


// =====================================================
// UTF-8 Decoder
// =====================================================

uint32_t utf8Value = 0;
uint32_t utf8Minimum = 0;
uint8_t utf8Remaining = 0;

void resetUTF8() {

  utf8Value = 0;
  utf8Minimum = 0;
  utf8Remaining = 0;
}

void processUTF8(uint8_t b) {

  // ASCII
  if (utf8Remaining == 0) {

    if (b <= 0x7F) {
      outputUnicode(b);
      return;
    }

    // 2 Byte
    if ((b & 0xE0) == 0xC0) {

      utf8Value = b & 0x1F;
      utf8Remaining = 1;
      utf8Minimum = 0x80;
      return;
    }

    // 3 Byte
    if ((b & 0xF0) == 0xE0) {

      utf8Value = b & 0x0F;
      utf8Remaining = 2;
      utf8Minimum = 0x800;
      return;
    }

    // 4 Byte
    if ((b & 0xF8) == 0xF0) {

      utf8Value = b & 0x07;
      utf8Remaining = 3;
      utf8Minimum = 0x10000;
      return;
    }

    return;
  }

  // UTF-8 Fortsetzungsbyte
  if ((b & 0xC0) != 0x80) {

    resetUTF8();

    // Aktuelles Byte erneut verarbeiten
    processUTF8(b);

    return;
  }

  utf8Value = (utf8Value << 6) | (b & 0x3F);
  utf8Remaining--;

  if (utf8Remaining == 0) {

    uint32_t cp = utf8Value;
    uint32_t minimum = utf8Minimum;

    resetUTF8();

    // Ungültige UTF-8-Sequenzen verwerfen
    if (cp < minimum ||
        cp > 0x10FFFF ||
        (cp >= 0xD800 && cp <= 0xDFFF)) {
      return;
    }

    outputUnicode(cp);
  }
}

// =====================================================
// BLE RX Callback
// =====================================================

class ReceiveCallbacks :
  public NimBLECharacteristicCallbacks {

  void onWrite(
    NimBLECharacteristic* characteristic,
    NimBLEConnInfo& connInfo
  ) override {

    std::string value = characteristic->getValue();

    for (uint8_t b : value) {

      if (xQueueSend(charQueue, &b, 0) != pdTRUE) {

        Serial.println("WARNUNG: Queue voll");
      }
    }
  }
};

// =====================================================
// BLE Server Callback
// =====================================================

class ServerCallbacks :
  public NimBLEServerCallbacks {

  void onConnect(
    NimBLEServer* server,
    NimBLEConnInfo& connInfo
  ) override {

    bleConnected = true;

    Serial.println("BLE verbunden");

    if (txCharacteristic != nullptr) {
      txCharacteristic->setValue("BLE verbunden");
      txCharacteristic->notify();
    }
  }

  void onDisconnect(
    NimBLEServer* server,
    NimBLEConnInfo& connInfo,
    int reason
  ) override {

    bleConnected = false;

    Serial.println("BLE getrennt");

    NimBLEDevice::startAdvertising();
  }
};

// =====================================================
// BLE Status
// =====================================================

void sendBLEStatus(const char* message) {

  if (bleConnected && txCharacteristic != nullptr) {

    txCharacteristic->setValue(message);
    txCharacteristic->notify();
  }
}

// =====================================================
// BLE initialisieren
// =====================================================

void startBLE() {

  NimBLEDevice::init("ESP32-S3 USB Bridge");

  NimBLEServer* server =
    NimBLEDevice::createServer();

  server->setCallbacks(new ServerCallbacks());

  NimBLEService* service =
    server->createService(SERVICE_UUID);

  // RX
  NimBLECharacteristic* rxCharacteristic =
    service->createCharacteristic(
      RX_UUID,
      NIMBLE_PROPERTY::WRITE |
      NIMBLE_PROPERTY::WRITE_NR
    );

  rxCharacteristic->setCallbacks(
    new ReceiveCallbacks()
  );

  // TX
  txCharacteristic =
    service->createCharacteristic(
      TX_UUID,
      NIMBLE_PROPERTY::NOTIFY
    );

  service->start();

  NimBLEAdvertising* advertising =
    NimBLEDevice::getAdvertising();

  advertising->addServiceUUID(SERVICE_UUID);
  advertising->start();

  Serial.println("BLE Advertising gestartet");
}

// =====================================================
// USB Status
// =====================================================

void checkUSB() {

  bool currentUSB = tud_mounted();

  if (currentUSB != usbConnected) {

    usbConnected = currentUSB;

    if (usbConnected) {

      Serial.println("USB verbunden");
      sendBLEStatus("USB verbunden");

    } else {

      Serial.println("USB getrennt");
      sendBLEStatus("USB getrennt");
    }
  }
}

// =====================================================
// SETUP
// =====================================================

void setup() {

  Serial.begin(115200);

  delay(500);

  Serial.println();
  Serial.println("ESP32-S3 BLE USB Keyboard");
  Serial.println("Deutsches QWERTZ");

  // Queue
  charQueue = xQueueCreate(
    QUEUE_SIZE,
    sizeof(uint8_t)
  );

  if (charQueue == nullptr) {

    Serial.println("FEHLER: Queue");

    while (true) {
      delay(1000);
    }
  }

  // USB-Tastatur mit deutschem Layout
  Keyboard.begin(KeyboardLayout_de_DE);

  USB.begin();

  delay(500);

  usbConnected = tud_mounted();

  Serial.println("USB HID gestartet");

  // BLE starten
  startBLE();

  Serial.println("System bereit");
}

// =====================================================
// LOOP
// =====================================================

void loop() {

  checkUSB();

  uint8_t b;

  while (xQueueReceive(charQueue, &b, 0) == pdTRUE) {

    processUTF8(b);

    // Debugausgabe
    Serial.write(b);
  }

  delay(1);
}
