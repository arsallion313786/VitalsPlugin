//
//  AnuraPlugin.swift
//  cordova-plugin-anura
//

import Foundation
import UIKit
import AVFoundation
import AnuraCore

@objc(AnuraPlugin) class AnuraPlugin : CDVPlugin {

    private var measurementDelegate: AnuraCordovaMeasurementDelegate?

    @objc(startMeasurement:)
    func startMeasurement(command: CDVInvokedUrlCommand) {
        let options = command.argument(at: 0) as? [String: Any] ?? [:]

        let licenseKey = options["licenseKey"] as? String ?? AppConfig.deepaffexLicenseKey
        let studyID = options["studyID"] as? String ?? AppConfig.deepaffexStudyID

        if licenseKey.isEmpty || studyID.isEmpty {
            let pluginResult = CDVPluginResult(status: CDVCommandStatus_ERROR, messageAs: "Missing DeepAffex License Key or Study ID.")
            self.commandDelegate.send(pluginResult, callbackId: command.callbackId)
            return
        }

        AppConfig.deepaffexLicenseKey = licenseKey
        AppConfig.deepaffexStudyID = studyID
        if let restUrl = options["restUrl"] as? String, let host = URL(string: restUrl)?.host, !host.isEmpty {
            AppConfig.deepaffexAPIHostname = host
        }

        var user = AnuraUser.empty
        if let h = options["height"] as? Int { user.height = h }
        if let w = options["weight"] as? Int { user.weight = w }
        if let a = options["age"] as? Int { user.age = a }
        if let g = options["gender"] as? String {
            user.gender = AnuraUser.Gender(rawValue: g.lowercased()) ?? .unknown
        }
        if let pid = options["partnerID"] as? String { user.partnerID = pid }

        AVCaptureDevice.requestAccess(for: .video) { [weak self] granted in
            DispatchQueue.main.async {
                guard let self = self else { return }
                if granted {
                    self.performStartupFlowAndLaunch(command: command, licenseKey: licenseKey, studyID: studyID, user: user)
                } else {
                    let pluginResult = CDVPluginResult(status: CDVCommandStatus_ERROR, messageAs: "Camera permission denied.")
                    self.commandDelegate.send(pluginResult, callbackId: command.callbackId)
                }
            }
        }
    }

    private func performStartupFlowAndLaunch(command: CDVInvokedUrlCommand, licenseKey: String, studyID: String, user: AnuraUser) {
        let api = DeepAffexMiniAPIClient(network: WebService())

        api.beginStartupFlow { [weak self] (sdkConfigResult) in
            DispatchQueue.main.async {
                guard let self = self else { return }
                switch sdkConfigResult {
                case .success(let sdkConfig):
                    self.launchAnuraViewController(command: command, api: api, studyID: studyID, sdkConfig: sdkConfig, user: user)
                case .failure(let error):
                    let pluginResult = CDVPluginResult(status: CDVCommandStatus_ERROR, messageAs: "Startup flow failed: \(error.localizedDescription)")
                    self.commandDelegate.send(pluginResult, callbackId: command.callbackId)
                }
            }
        }
    }

    private func launchAnuraViewController(command: CDVInvokedUrlCommand, api: DeepAffexMiniAPIClient, studyID: String, sdkConfig: Data, user: AnuraUser) {
        let measurementConfig = MeasurementConfiguration.defaultConfiguration
        measurementConfig.studyFile = sdkConfig

        let uiConfig: MeasurementUIConfiguration = .defaultConfiguration
        let faceTracker = MediaPipeFaceTracker(quality: .high)

        let viewController = AnuraMeasurementViewController(
            measurementConfiguration: measurementConfig,
            uiConfiguration: uiConfig,
            faceTracker: faceTracker
        )

        let delegate = AnuraCordovaMeasurementDelegate(api: api, studyID: studyID) { [weak self] result in
            DispatchQueue.main.async {
                guard let self = self else { return }
                switch result {
                case .success(let data):
                    let pluginResult = CDVPluginResult(status: CDVCommandStatus_OK, messageAs: data)
                    self.commandDelegate.send(pluginResult, callbackId: command.callbackId)
                case .failure(let error):
                    let pluginResult = CDVPluginResult(status: CDVCommandStatus_ERROR, messageAs: error.localizedDescription)
                    self.commandDelegate.send(pluginResult, callbackId: command.callbackId)
                }
                self.measurementDelegate = nil
            }
        }

        delegate.user = user
        viewController.delegate = delegate
        self.measurementDelegate = delegate

        if let topVC = self.viewController {
            topVC.present(viewController, animated: true, completion: nil)
        } else {
            let pluginResult = CDVPluginResult(status: CDVCommandStatus_ERROR, messageAs: "Top View Controller not found.")
            self.commandDelegate.send(pluginResult, callbackId: command.callbackId)
        }
    }
}
