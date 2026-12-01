//
//  UserDemographics.swift
//  cordova-plugin-anura
//

import Foundation

struct AnuraUser {

    enum Gender : String {
        case female
        case male
        case unknown
    }

    var partnerID : String?  // Optional string up to 48 characters long
    var height : Int         // cm
    var weight : Int         // kg
    var age    : Int         // years
    var gender : Gender      // male/female

    static var empty : Self {
        return AnuraUser(partnerID: nil,
                         height: -1,
                         weight: -1,
                         age: -1,
                         gender: .unknown)
    }

    var isValid : Bool {
        return hasValidAge && hasValidHeightAndWeight && hasKnownGender
    }

    var measurementProperties : [String: String] {
        guard isValid else {
            return [:]
        }

        return ["height": String(height),
                "weight": String(weight),
                "age": String(age),
                "gender": gender.rawValue]
    }

    var bmi : Double {
        let heightInMeters = Double(height) / 100
        let bmi = (Double(weight) / Double(heightInMeters * heightInMeters)).rounded()
        return bmi
    }

    var hasValidAge : Bool {
        return (13 ... 120).contains(age)
    }

    var hasValidHeightAndWeight : Bool {
         return (120 ... 220).contains(height) &&
                (30 ... 300).contains(weight)
    }

    var hasKnownGender : Bool {
        return gender != .unknown
    }
}
