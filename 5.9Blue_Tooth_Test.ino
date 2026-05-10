#include <WiFi.h>
#include <WiFiClientSecure.h>
#include <HTTPClient.h>
#include <Wire.h>
#include <U8g2lib.h>
#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>

// Build with:
// Tools > Board: ESP32S3 Dev Module
// Tools > Partition Scheme: Huge APP (3MB No OTA/1MB SPIFFS)

const char *WIFI_SSID = "i";
const char *WIFI_PASSWORD = "88888888";

const char *SENIVERSE_PUBLIC_KEY = "PwC2I5KtaCUMk-0o7";
const char *SENIVERSE_PRIVATE_KEY = "SNKcLcI4yvV9adEdb";
const char *WEATHER_LOCATION = "ip";

const char *BLE_DEVICE_NAME = "esp32_TQ";
const char *APP_AUTH_PASSWORD = "12345678";

constexpr uint8_t I2C_SDA_PIN = 8;
constexpr uint8_t I2C_SCL_PIN = 9;
constexpr uint8_t OLED_I2C_ADDRESS = 0x3C;

constexpr unsigned long WEATHER_REFRESH_MS = 15UL * 60UL * 1000UL;
constexpr unsigned long WEATHER_RETRY_MS = 10UL * 1000UL;
constexpr unsigned long WIFI_CONNECT_TIMEOUT_MS = 20UL * 1000UL;
constexpr unsigned long NOTIFY_GAP_MS = 50UL;
constexpr unsigned long SPINNER_INTERVAL_MS = 120UL;
constexpr size_t BLE_CHUNK_BYTES = 18;
const char *BLE_LINE_ENDING = "\n";

#define WEATHER_SERVICE_UUID "6E400001-B5A3-F393-E0A9-E50E24DCCA9E"
#define WEATHER_RX_UUID      "6E400002-B5A3-F393-E0A9-E50E24DCCA9E"
#define WEATHER_TX_UUID      "6E400003-B5A3-F393-E0A9-E50E24DCCA9E"

U8G2_SSD1306_128X64_NONAME_F_HW_I2C u8g2(U8G2_R0, U8X8_PIN_NONE);

BLEServer *gBleServer = nullptr;
BLECharacteristic *gTxCharacteristic = nullptr;
BLECharacteristic *gRxCharacteristic = nullptr;

bool gBleConnected = false;
bool gAppAuthorized = false;
bool gForceWeatherRefresh = false;
unsigned long gLastWeatherFetchMs = 0;
unsigned long gLastSpinnerMs = 0;
uint8_t gSpinnerFrame = 0;

struct WeatherInfo {
  String city;
  String text;
  String temperature;
  String lastUpdate;
  bool valid = false;
};

WeatherInfo gWeather;
String gLatestJsonPayload = "{\"status\":\"booting\"}";
String gStatusLine = "Booting";
String gLastError = "";

String jsonEscape(const String &value) {
  String escaped = value;
  escaped.replace("\\", "\\\\");
  escaped.replace("\"", "\\\"");
  escaped.replace("\r", "");
  escaped.replace("\n", "\\n");
  return escaped;
}

String extractJsonString(const String &json, const String &key, int fromIndex = 0) {
  const String pattern = "\"" + key + "\":\"";
  const int startIndex = json.indexOf(pattern, fromIndex);
  if (startIndex < 0) {
    return "";
  }

  int start = startIndex + pattern.length();
  int end = start;
  while (end < json.length()) {
    if (json[end] == '"' && json[end - 1] != '\\') {
      break;
    }
    end++;
  }

  if (end <= start) {
    return "";
  }

  String value = json.substring(start, end);
  value.replace("\\\"", "\"");
  value.replace("\\/", "/");
  return value;
}

String urlEncode(const String &value) {
  const char *hex = "0123456789ABCDEF";
  String encoded;

  for (size_t i = 0; i < value.length(); i++) {
    const uint8_t c = static_cast<uint8_t>(value[i]);
    const bool isSafe = (c >= 'a' && c <= 'z') ||
                        (c >= 'A' && c <= 'Z') ||
                        (c >= '0' && c <= '9') ||
                        c == '-' || c == '_' || c == '.' || c == '~';

    if (isSafe) {
      encoded += static_cast<char>(c);
    } else {
      encoded += '%';
      encoded += hex[(c >> 4) & 0x0F];
      encoded += hex[c & 0x0F];
    }
  }

  return encoded;
}

String shortTimeFromIso8601(const String &iso) {
  if (iso.length() >= 16) {
    return iso.substring(11, 16);
  }
  return iso;
}

String fitForDisplay(const String &value, size_t maxChars) {
  if (value.length() <= maxChars) {
    return value;
  }
  return value.substring(0, maxChars);
}

String buildWeatherApiUrl() {
  String url = "https://api.seniverse.com/v3/weather/now.json";
  url += "?key=";
  url += SENIVERSE_PRIVATE_KEY;
  url += "&location=";
  url += urlEncode(WEATHER_LOCATION);
  url += "&language=zh-Hans&unit=c";
  return url;
}

void buildLatestJsonPayload() {
  if (!gWeather.valid) {
    gLatestJsonPayload = "{\"status\":\"error\",\"message\":\"" + jsonEscape(gLastError) + "\"}";
  } else {
    gLatestJsonPayload =
      "{\"status\":\"ok\",\"city\":\"" + jsonEscape(gWeather.city) +
      "\",\"weather\":\"" + jsonEscape(gWeather.text) +
      "\",\"temperature\":\"" + jsonEscape(gWeather.temperature) +
      "\",\"last_update\":\"" + jsonEscape(gWeather.lastUpdate) + "\"}";
  }

  if (gTxCharacteristic != nullptr) {
    gTxCharacteristic->setValue(gLatestJsonPayload);
  }
}

void drawSpinner(int centerX, int centerY, uint8_t frame) {
  static const int8_t dx[8] = {0, 5, 8, 5, 0, -5, -8, -5};
  static const int8_t dy[8] = {-8, -5, 0, 5, 8, 5, 0, -5};

  for (uint8_t i = 0; i < 8; i++) {
    const int x = centerX + dx[i];
    const int y = centerY + dy[i];
    if (i == frame) {
      u8g2.drawDisc(x, y, 2);
    } else {
      u8g2.drawCircle(x, y, 1);
    }
  }
}

void renderDisplay() {
  u8g2.clearBuffer();
  u8g2.setFont(u8g2_font_wqy12_t_gb2312);

  if (gWeather.valid) {
    u8g2.setCursor(0, 12);
    u8g2.print("City:");
    u8g2.print(fitForDisplay(gWeather.city, 10));

    u8g2.setCursor(0, 26);
    u8g2.print("Weather:");
    u8g2.print(fitForDisplay(gWeather.text, 8));

    u8g2.setCursor(0, 40);
    u8g2.print("Temp:");
    u8g2.print(gWeather.temperature);
    u8g2.print("C");

    u8g2.setCursor(0, 54);
    u8g2.print("BLE:");
    if (gBleConnected) {
      u8g2.print(gAppAuthorized ? "AUTH OK" : "CONNECTED");
    } else {
      u8g2.print("WAIT");
    }

    u8g2.setCursor(0, 64);
    u8g2.print("Upd:");
    u8g2.print(shortTimeFromIso8601(gWeather.lastUpdate));
  } else {
    u8g2.setCursor(0, 12);
    u8g2.print("Waiting data");

    u8g2.setCursor(0, 26);
    u8g2.print("State:");
    u8g2.print(fitForDisplay(gStatusLine, 10));

    u8g2.setCursor(0, 40);
    u8g2.print("WiFi:");
    u8g2.print(fitForDisplay(WIFI_SSID, 10));

    u8g2.setCursor(0, 54);
    u8g2.print("BLE:");
    u8g2.print(BLE_DEVICE_NAME);

    u8g2.setCursor(0, 64);
    if (gLastError.length() > 0) {
      u8g2.print(fitForDisplay(gLastError, 16));
    } else {
      u8g2.print("AUTH:");
      u8g2.print(APP_AUTH_PASSWORD);
    }

    drawSpinner(110, 22, gSpinnerFrame);
  }

  u8g2.sendBuffer();
}

void stepSpinner(bool forceRedraw = false) {
  if (gWeather.valid) {
    return;
  }

  const unsigned long now = millis();
  if (!forceRedraw && now - gLastSpinnerMs < SPINNER_INTERVAL_MS) {
    return;
  }

  gLastSpinnerMs = now;
  gSpinnerFrame = (gSpinnerFrame + 1) % 8;
  renderDisplay();
}

void notifyChunked(const String &message) {
  if (!gBleConnected || gTxCharacteristic == nullptr) {
    return;
  }

  if (message.length() == 0) {
    gTxCharacteristic->setValue("");
    gTxCharacteristic->notify();
    delay(NOTIFY_GAP_MS);
    return;
  }

  size_t start = 0;
  while (start < message.length()) {
    size_t end = start + BLE_CHUNK_BYTES;
    if (end > message.length()) {
      end = message.length();
    }

    while (end < message.length() && end > start && (static_cast<uint8_t>(message[end]) & 0xC0) == 0x80) {
      end--;
    }

    if (end <= start) {
      end = start + 1;
    }

    const String chunk = message.substring(start, end);
    gTxCharacteristic->setValue(chunk);
    gTxCharacteristic->notify();
    delay(NOTIFY_GAP_MS);
    start = end;
  }
}

void notifyLine(const String &message) {
  notifyChunked(message + BLE_LINE_ENDING);
}

void sendWeatherToPhone() {
  if (!gBleConnected || !gAppAuthorized) {
    return;
  }

  notifyLine("BEGIN");

  if (gWeather.valid) {
    notifyLine("CITY:" + gWeather.city);
    notifyLine("WEATHER:" + gWeather.text);
    notifyLine("TEMP:" + gWeather.temperature + "C");
    notifyLine("UPDATE:" + shortTimeFromIso8601(gWeather.lastUpdate));
  } else {
    notifyLine("ERROR:" + gLastError);
  }

  notifyLine("END");
}

bool ensureWiFiConnected(unsigned long timeoutMs) {
  if (WiFi.status() == WL_CONNECTED) {
    return true;
  }

  gStatusLine = "WiFi conn";
  renderDisplay();

  WiFi.mode(WIFI_STA);
  WiFi.setSleep(false);
  WiFi.begin(WIFI_SSID, WIFI_PASSWORD);

  const unsigned long startMs = millis();
  while (WiFi.status() != WL_CONNECTED && millis() - startMs < timeoutMs) {
    stepSpinner(true);
    delay(120);
    Serial.print(".");
  }
  Serial.println();

  if (WiFi.status() == WL_CONNECTED) {
    gStatusLine = "WiFi OK";
    gLastError = "";
    Serial.print("WiFi connected, IP: ");
    Serial.println(WiFi.localIP());
    renderDisplay();
    return true;
  }

  gStatusLine = "WiFi fail";
  gLastError = "WiFi timeout";
  renderDisplay();
  return false;
}

bool fetchWeatherNow() {
  gLastWeatherFetchMs = millis();

  if (!ensureWiFiConnected(WIFI_CONNECT_TIMEOUT_MS)) {
    buildLatestJsonPayload();
    sendWeatherToPhone();
    return false;
  }

  gStatusLine = "Fetching";
  renderDisplay();
  Serial.println("Fetching weather...");

  WiFiClientSecure client;
  client.setInsecure();

  HTTPClient https;
  https.setTimeout(15000);

  const String url = buildWeatherApiUrl();
  Serial.println("Requesting Seniverse weather...");

  if (!https.begin(client, url)) {
    gWeather.valid = false;
    gStatusLine = "HTTPS fail";
    gLastError = "HTTPS begin";
    buildLatestJsonPayload();
    renderDisplay();
    sendWeatherToPhone();
    return false;
  }

  const int httpCode = https.GET();
  const String response = https.getString();
  https.end();

  if (httpCode != HTTP_CODE_OK) {
    gWeather.valid = false;
    gStatusLine = "HTTP fail";
    gLastError = "HTTP " + String(httpCode);
    if (response.length() > 0) {
      Serial.println(response);
    }
    buildLatestJsonPayload();
    renderDisplay();
    sendWeatherToPhone();
    return false;
  }

  const String city = extractJsonString(response, "name");
  const String weatherText = extractJsonString(response, "text");
  const String temperature = extractJsonString(response, "temperature");
  const String lastUpdate = extractJsonString(response, "last_update");

  if (city.length() == 0 || weatherText.length() == 0 || temperature.length() == 0) {
    gWeather.valid = false;
    gStatusLine = "Parse fail";
    gLastError = "Bad payload";
    Serial.println(response);
    buildLatestJsonPayload();
    renderDisplay();
    sendWeatherToPhone();
    return false;
  }

  gWeather.city = city;
  gWeather.text = weatherText;
  gWeather.temperature = temperature;
  gWeather.lastUpdate = lastUpdate;
  gWeather.valid = true;
  gStatusLine = "Weather OK";
  gLastError = "";

  buildLatestJsonPayload();
  renderDisplay();
  sendWeatherToPhone();

  Serial.println("Weather updated successfully.");
  Serial.println(gLatestJsonPayload);
  return true;
}

class WeatherServerCallbacks : public BLEServerCallbacks {
  void onConnect(BLEServer *server) override {
    gBleConnected = true;
    gAppAuthorized = false;
    if (!gWeather.valid) {
      gStatusLine = "BLE conn";
      renderDisplay();
    }
    Serial.println("BLE client connected.");
  }

  void onDisconnect(BLEServer *server) override {
    gBleConnected = false;
    gAppAuthorized = false;
    if (!gWeather.valid) {
      gStatusLine = "BLE wait";
      renderDisplay();
    }
    server->startAdvertising();
    Serial.println("BLE client disconnected, advertising restarted.");
  }
};

class WeatherRxCallbacks : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic *characteristic) override {
    String command = characteristic->getValue();
    command.trim();

    if (command.length() == 0) {
      return;
    }

    Serial.print("BLE RX: ");
    Serial.println(command);

    if (command == "PING") {
      notifyLine("PONG");
      return;
    }

    if (command == String("AUTH:") + APP_AUTH_PASSWORD) {
      gAppAuthorized = true;
      if (!gWeather.valid) {
        gStatusLine = "AUTH OK";
        renderDisplay();
      } else {
        renderDisplay();
      }
      notifyLine("AUTH_OK");
      sendWeatherToPhone();
      return;
    }

    if (!gAppAuthorized) {
      notifyLine("AUTH_REQUIRED");
      return;
    }

    if (command == "GET") {
      sendWeatherToPhone();
      return;
    }

    if (command == "REFRESH") {
      gForceWeatherRefresh = true;
      notifyLine("REFRESHING");
      return;
    }

    notifyLine("UNKNOWN_CMD");
  }
};

void setupBle() {
  BLEDevice::init(BLE_DEVICE_NAME);

  gBleServer = BLEDevice::createServer();
  gBleServer->setCallbacks(new WeatherServerCallbacks());

  BLEService *service = gBleServer->createService(WEATHER_SERVICE_UUID);

  gTxCharacteristic = service->createCharacteristic(
    WEATHER_TX_UUID,
    BLECharacteristic::PROPERTY_READ | BLECharacteristic::PROPERTY_NOTIFY
  );
  gTxCharacteristic->addDescriptor(new BLE2902());
  gTxCharacteristic->setValue(gLatestJsonPayload);

  gRxCharacteristic = service->createCharacteristic(
    WEATHER_RX_UUID,
    BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR
  );
  gRxCharacteristic->setCallbacks(new WeatherRxCallbacks());

  service->start();

  BLEAdvertising *advertising = gBleServer->getAdvertising();
  advertising->addServiceUUID(WEATHER_SERVICE_UUID);
  advertising->setScanResponse(true);
  advertising->setMinPreferred(0x06);
  advertising->setMinPreferred(0x12);

  gBleServer->startAdvertising();
  Serial.println("BLE advertising started.");
}

void setupDisplay() {
  Wire.begin(I2C_SDA_PIN, I2C_SCL_PIN);
  Wire.setClock(400000);

  u8g2.setI2CAddress(OLED_I2C_ADDRESS << 1);
  u8g2.begin();
  u8g2.enableUTF8Print();
  renderDisplay();
}

void setup() {
  Serial.begin(115200);
  delay(300);

  Serial.println();
  Serial.println("ESP32-S3 Weather OLED BLE demo booting...");
  Serial.print("Using Seniverse public key id: ");
  Serial.println(SENIVERSE_PUBLIC_KEY);

  setupDisplay();
  setupBle();

  gStatusLine = "Init OK";
  renderDisplay();
  fetchWeatherNow();
}

void loop() {
  const unsigned long now = millis();

  if (gForceWeatherRefresh) {
    gForceWeatherRefresh = false;
    fetchWeatherNow();
  }

  if (gWeather.valid) {
    if (now - gLastWeatherFetchMs >= WEATHER_REFRESH_MS) {
      fetchWeatherNow();
    }
  } else {
    stepSpinner();
    if (now - gLastWeatherFetchMs >= WEATHER_RETRY_MS) {
      fetchWeatherNow();
    }
  }

  delay(30);
}
