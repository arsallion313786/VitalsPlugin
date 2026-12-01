//
//  AnuraCordovaMeasurementDelegate.swift
//  cordova-plugin-anura
//

import Foundation
import UIKit
import AnuraCore

typealias AnuraMeasurementCompletion = (Result<[String: Any], Error>) -> Void

class AnuraCordovaMeasurementDelegate: AnuraMeasurementDelegate {

    var api: DeepAffexMiniAPIProtocol
    var measurementResultsSubscriber: MeasurementResultsSubscriber!
    weak var measurementController: AnuraMeasurementViewController?

    var measurementID: String = ""
    var measurementQueue: OperationQueue?
    var user: AnuraUser?
    var completion: AnuraMeasurementCompletion?
    var timeoutTimer: Timer?
    var studyID: String = ""

    init(api: DeepAffexMiniAPIProtocol, studyID: String, completion: @escaping AnuraMeasurementCompletion) {
        self.api = api
        self.studyID = studyID
        self.completion = completion
    }

    func anuraMeasurementControllerDidLoad(_ controller: AnuraMeasurementViewController) {
        self.measurementResultsSubscriber = MeasurementResultsSubscriber(token: api.token)
        self.measurementResultsSubscriber.delegate = self
        self.measurementController = controller
    }

    func anuraMeasurementControllerDidAppear(_ controller: AnuraMeasurementViewController) {}
    func anuraMeasurementControllerDidDisappear(_ controller: AnuraMeasurementViewController) {}
    func anuraMeasurementControllerDidStartCamera(_ controller: AnuraMeasurementViewController) {}
    func anuraMeasurementControllerDidStopCamera(_ controller: AnuraMeasurementViewController) {}

    func anuraMeasurementControllerIsReadyToMeasure(_ controller: AnuraMeasurementViewController) {
        if let userProps = user?.measurementProperties, !userProps.isEmpty {
            controller.setMeasurementProperties(properties: userProps)
        }
        controller.startMeasurementCountdown()
    }

    func anuraMeasurementControllerDidStartMeasuring(_ controller: AnuraMeasurementViewController) {
        createNewMeasurement()
    }

    func anuraMeasurementControllerDidFinishMeasuring(_ controller: AnuraMeasurementViewController) {
        DispatchQueue.main.async { [weak self] in
            self?.timeoutTimer = Timer.scheduledTimer(withTimeInterval: 60, repeats: false, block: { _ in
                controller.cancelMeasurement(reason: .network)
            })
        }
    }

    func anuraMeasurementControllerDidGetPayload(_ controller: AnuraMeasurementViewController, _ payload: MeasurementPayload) {
        measurementQueue?.addOperation { [weak self] in
            guard let self = self else { return }
            self.measurementQueue?.isSuspended = true

            let action: MeasurementDataRequest.Action
            if payload.chunkOrder == 0 {
                action = .firstProcess
            } else if payload.chunkOrder == payload.numberOfChunks - 1 {
                action = .lastProcess
            } else {
                action = .chunkProcess
            }

            let measurementDataRequest = MeasurementDataRequest(action: action, payload: payload.payload)
            self.api.addData(measurementID: self.measurementID, data: measurementDataRequest) { (result: NetworkResult<ID>) in
                switch result {
                case .success(_):
                    self.measurementQueue?.isSuspended = false
                case .failure(let error):
                    controller.cancelMeasurement(reason: .unknown)
                    self.finishWithError(error)
                }
            }
        }
    }

    func anuraMeasurementControllerDidGetConstraintsWarning(_ controller: AnuraMeasurementViewController, status: FaceConstraintsStatus) {}

    func anuraMeasurementControllerDidCancelMeasurement(_ controller: AnuraMeasurementViewController, status: FaceConstraintsStatus) {
        resetMeasurementID()
        let error = NSError(domain: "AnuraPlugin", code: -1, userInfo: [NSLocalizedDescriptionKey: "Measurement cancelled: \(status.identifier)"])
        finishWithError(error)
    }

    func anuraMeasurementControllerDidUpdate(_ controller: AnuraMeasurementViewController, info: MeasurementPipelineInfo) {}

    private func finishWithSuccess(_ resultDict: [String: Any]) {
        resetMeasurementID()
        measurementController?.dismiss(animated: true) { [weak self] in
            self?.completion?(.success(resultDict))
            self?.completion = nil
        }
    }

    private func finishWithError(_ error: Error) {
        resetMeasurementID()
        measurementController?.dismiss(animated: true) { [weak self] in
            self?.completion?(.failure(error))
            self?.completion = nil
        }
    }
}

extension AnuraCordovaMeasurementDelegate: MeasurementResultsSubscriberDelegate {
    func didGetResults(_ subscriber: MeasurementResultsSubscriber, data: Data) {
        guard let controller = measurementController,
              let results = controller.decodeMeasurementResult(data: data),
              results.measurementID == measurementID else {
            return
        }

        if controller.shouldCancelMeasurement(snr: results.snr, chunkOrder: results.chunkOrder) {
            controller.cancelMeasurement(reason: .snr)
            return
        }

        if !results.heartRate.isNaN {
            controller.setHeartRate(results.heartRate)
        }

        if results.chunkOrder == controller.measurementConfiguration.numChunks - 1 {
            var resultsMap: [String: Double] = [:]
            for (key, signalResult) in results.allResults {
                resultsMap[key] = signalResult.value
            }

            let responseObj: [String: Any] = [
                "status": "success",
                "measurementID": results.measurementID,
                "snr": results.snr,
                "isSNRGood": results.isSNRGood,
                "results": resultsMap
            ]
            finishWithSuccess(responseObj)
        }
    }

    func didGetError(_ subscriber: MeasurementResultsSubscriber, error: Error?) {
        if let error = error {
            finishWithError(error)
        }
    }

    func didConnect(_ subscriber: MeasurementResultsSubscriber) {}
    func didDisconnect(_ subscriber: MeasurementResultsSubscriber) {}
}

extension AnuraCordovaMeasurementDelegate {
    func createNewMeasurement() {
        resetMeasurementID()
        measurementQueue = OperationQueue()
        measurementQueue?.maxConcurrentOperationCount = 1
        measurementQueue?.isSuspended = true

        measurementResultsSubscriber.connect()

        api.createMeasurement(studyID: studyID, resolution: 0, partnerID: user?.partnerID) { (result: NetworkResult<ID>) in
            defer { self.measurementQueue?.isSuspended = false }
            switch result {
            case .success(let id):
                self.measurementID = id.id
                self.measurementResultsSubscriber.subscribeToResults(measurementID: id.id)
            case .failure(let error):
                self.measurementController?.cancelMeasurement(reason: .fail)
                self.finishWithError(error)
            }
        }
    }

    func resetMeasurementID() {
        measurementID = ""
        measurementQueue?.cancelAllOperations()
        measurementResultsSubscriber?.cancelResultsSubscription()
        timeoutTimer?.invalidate()
    }
}
