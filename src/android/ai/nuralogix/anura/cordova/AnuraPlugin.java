package ai.nuralogix.anura.cordova;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.util.Log;

import org.apache.cordova.CallbackContext;
import org.apache.cordova.CordovaPlugin;
import org.apache.cordova.PermissionHelper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public class AnuraPlugin extends CordovaPlugin {

    private static final String TAG = "AnuraPlugin";
    public static final int REQUEST_CAMERA_PERMISSION = 1001;
    public static final int REQUEST_MEASUREMENT = 1002;

    public static final String EXTRA_LICENSE_KEY = "license_key";
    public static final String EXTRA_STUDY_ID = "study_id";
    public static final String EXTRA_REST_URL = "rest_url";
    public static final String EXTRA_WS_URL = "ws_url";
    public static final String EXTRA_HEIGHT = "height";
    public static final String EXTRA_WEIGHT = "weight";
    public static final String EXTRA_AGE = "age";
    public static final String EXTRA_GENDER = "gender";
    public static final String EXTRA_PARTNER_ID = "partner_id";

    public static final String EXTRA_MEASUREMENT_RESULTS = "measurement_results";
    public static final String EXTRA_ERROR_MESSAGE = "error_message";

    private CallbackContext callbackContext;
    private JSONObject pendingOptions;

    @Override
    public boolean execute(String action, JSONArray args, CallbackContext callbackContext) throws JSONException {
        Log.d(TAG, "AnuraPlugin execute called with action: " + action);
        if ("startMeasurement".equals(action)) {
            this.callbackContext = callbackContext;
            this.pendingOptions = args.length() > 0 ? args.getJSONObject(0) : new JSONObject();
            cordova.getActivity().runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    startMeasurementWithPermissionCheck();
                }
            });
            return true;
        }
        return false;
    }

    private void startMeasurementWithPermissionCheck() {
        if (!PermissionHelper.hasPermission(this, Manifest.permission.CAMERA)) {
            PermissionHelper.requestPermission(
                this,
                REQUEST_CAMERA_PERMISSION,
                Manifest.permission.CAMERA
            );
        } else {
            launchMeasurementActivity();
        }
    }

    @Override
    public void onRequestPermissionResult(int requestCode, String[] permissions, int[] grantResults) throws JSONException {
        if (requestCode == REQUEST_CAMERA_PERMISSION) {
            if (grantResults != null && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                cordova.getActivity().runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        launchMeasurementActivity();
                    }
                });
            } else {
                if (callbackContext != null) {
                    callbackContext.error("Camera permission denied");
                }
            }
        }
    }

    private void launchMeasurementActivity() {
        Activity activity = cordova.getActivity();
        if (activity == null) {
            if (callbackContext != null) {
                callbackContext.error("Cordova activity is null");
            }
            return;
        }

        JSONObject options = pendingOptions != null ? pendingOptions : new JSONObject();
        Intent intent = new Intent(activity, AnuraCordovaMeasurementActivity.class);

        if (options.has("licenseKey")) {
            intent.putExtra(EXTRA_LICENSE_KEY, options.optString("licenseKey"));
        }
        if (options.has("studyID")) {
            intent.putExtra(EXTRA_STUDY_ID, options.optString("studyID"));
        }
        if (options.has("restUrl")) {
            intent.putExtra(EXTRA_REST_URL, options.optString("restUrl"));
        }
        if (options.has("wsUrl")) {
            intent.putExtra(EXTRA_WS_URL, options.optString("wsUrl"));
        }
        if (options.has("height")) {
            intent.putExtra(EXTRA_HEIGHT, options.optInt("height"));
        }
        if (options.has("weight")) {
            intent.putExtra(EXTRA_WEIGHT, options.optInt("weight"));
        }
        if (options.has("age")) {
            intent.putExtra(EXTRA_AGE, options.optInt("age"));
        }
        if (options.has("gender")) {
            intent.putExtra(EXTRA_GENDER, options.optString("gender"));
        }
        if (options.has("partnerID")) {
            intent.putExtra(EXTRA_PARTNER_ID, options.optString("partnerID"));
        }

        cordova.startActivityForResult(this, intent, REQUEST_MEASUREMENT);
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, Intent intent) {
        if (requestCode == REQUEST_MEASUREMENT) {
            if (callbackContext == null) return;

            if (resultCode == Activity.RESULT_OK) {
                String resultsJsonStr = intent != null ? intent.getStringExtra(EXTRA_MEASUREMENT_RESULTS) : null;
                if (resultsJsonStr != null) {
                    try {
                        JSONObject resultsObj = new JSONObject(resultsJsonStr);
                        callbackContext.success(resultsObj);
                    } catch (JSONException e) {
                        callbackContext.error("Failed to parse measurement results JSON: " + e.getMessage());
                    }
                } else {
                    callbackContext.error("Measurement completed but no results payload returned.");
                }
            } else {
                String errorMsg = intent != null ? intent.getStringExtra(EXTRA_ERROR_MESSAGE) : null;
                if (errorMsg == null) {
                    errorMsg = "Measurement canceled or failed.";
                }
                callbackContext.error(errorMsg);
            }
        }
    }
}
