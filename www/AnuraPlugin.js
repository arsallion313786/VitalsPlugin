var exec = require('cordova/exec');

var AnuraPlugin = {
    /**
     * Launch Anura measurement interface and return measurement results.
     *
     * @param {Object} options Configuration parameters and user demographics
     *   - licenseKey {string} DeepAffex License Key (Optional if preconfigured natively)
     *   - studyID {string} DeepAffex Study ID (Optional if preconfigured natively)
     *   - restUrl {string} Optional REST server URL
     *   - wsUrl {string} Optional WebSocket server URL
     *   - height {number} Height in cm (e.g. 175)
     *   - weight {number} Weight in kg (e.g. 70)
     *   - age {number} Age in years (e.g. 30)
     *   - gender {string} Gender/Sex ('male', 'female', 'other', etc.)
     *   - partnerID {string} Unique partner/user identifier
     * @param {Function} successCallback Function invoked on successful measurement with result object
     * @param {Function} errorCallback Function invoked on measurement cancellation or error
     */
    startMeasurement: function (options, successCallback, errorCallback) {
        options = options || {};
        exec(successCallback, errorCallback, 'AnuraPlugin', 'startMeasurement', [options]);
    }
};

module.exports = AnuraPlugin;
