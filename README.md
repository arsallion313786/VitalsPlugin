# Cordova Plugin for NuraLogix Anura Core SDK (`cordova-plugin-anura`)

This plugin provides Cordova JavaScript bindings for the NuraLogix Anura Core Measurement SDK on both Android and iOS platforms.

## Installation

You can install this plugin into your Cordova project directly using the generated `.zip` file or directory:

```bash
cordova plugin add ./cordova-plugin-anura.zip
```
or
```bash
cordova plugin add /path/to/cordova-plugin-anura
```

---

## Usage

In your Cordova application JavaScript code (e.g., inside `onDeviceReady`):

```javascript
var options = {
    licenseKey: "YOUR_DEEPAFFEX_LICENSE_KEY",
    studyID: "YOUR_DEEPAFFEX_STUDY_ID",
    height: 175,      // Height in cm
    weight: 70,       // Weight in kg
    age: 30,          // Age in years
    gender: "male",   // "male", "female", "other", or "unspecified"
    partnerID: "USER_12345"
};

AnuraPlugin.startMeasurement(options, function(result) {
    console.log("Measurement complete!", result);
    /*
      result format:
      {
        "status": "success",
        "measurementID": "...",
        "snr": 18.5,
        "isSNRGood": true,
        "results": {
           "HR_BPM": 72.0,
           "BP_SYS": 118.0,
           "BP_DIA": 78.0,
           ...
        }
      }
    */
}, function(error) {
    console.error("Measurement failed or cancelled:", error);
});
```

---

## iOS Requirements

- iOS 13.0+
- CocoaPods (`pod install`) in your Cordova iOS platform
- Camera Permission usage description (`NSCameraUsageDescription`) will be automatically added to `Info.plist`.

## Android Requirements

- Android SDK 25+ (Android 7.1+)
- Camera Permission (`android.permission.CAMERA`) is automatically requested before launching the measurement activity.
