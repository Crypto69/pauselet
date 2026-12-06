import Foundation
import Security

/// Checks that a downloaded Pauselet was signed by the same developer as the
/// copy that is running.
///
/// A file the app downloads itself carries no quarantine mark, so Gatekeeper
/// never looks at it. The checksum proves the file is the one GitHub
/// published; this proves it is ours, not merely someone's.
enum CodeSignature {
    /// The Team ID this copy is signed with, or nil for an ad-hoc or unsigned
    /// development build (which then relies on the checksum alone).
    static func ownTeamID() -> String? {
        var code: SecCode?
        guard SecCodeCopySelf(SecCSFlags(), &code) == errSecSuccess, let code else { return nil }
        var staticCode: SecStaticCode?
        guard SecCodeCopyStaticCode(code, SecCSFlags(), &staticCode) == errSecSuccess,
              let staticCode
        else { return nil }
        return teamID(of: staticCode)
    }

    static func teamID(of staticCode: SecStaticCode) -> String? {
        var info: CFDictionary?
        guard SecCodeCopySigningInformation(
            staticCode, SecCSFlags(rawValue: kSecCSSigningInformation), &info
        ) == errSecSuccess,
            let dictionary = info as? [String: Any],
            let team = dictionary[kSecCodeInfoTeamIdentifier as String] as? String,
            isTeamID(team)
        else { return nil }
        return team
    }

    /// A Team ID is exactly ten capital letters and digits. Checked before it
    /// goes into a requirement string.
    static func isTeamID(_ text: String) -> Bool {
        text.count == 10 && text.allSatisfy { $0.isASCII && ($0.isUppercase || $0.isNumber) }
    }

    /// Whether the app at `url` is intact and signed with a Developer ID from
    /// `team`. The requirement is Apple's own definition of "signed with a
    /// Developer ID" (the Developer ID intermediate and leaf markers), plus
    /// our team.
    static func isDeveloperIDSigned(_ url: URL, team: String) -> Bool {
        guard isTeamID(team) else { return false }
        var staticCode: SecStaticCode?
        guard SecStaticCodeCreateWithPath(url as CFURL, SecCSFlags(), &staticCode) == errSecSuccess,
              let staticCode
        else { return false }

        let text = "anchor apple generic"
            + " and certificate 1[field.1.2.840.113635.100.6.2.6] exists"
            + " and certificate leaf[field.1.2.840.113635.100.6.1.13] exists"
            + " and certificate leaf[subject.OU] = \"\(team)\""
        var requirement: SecRequirement?
        guard SecRequirementCreateWithString(text as CFString, SecCSFlags(), &requirement)
            == errSecSuccess,
            let requirement
        else { return false }

        let flags = SecCSFlags(
            rawValue: kSecCSCheckAllArchitectures | kSecCSStrictValidate | kSecCSCheckNestedCode
        )
        return SecStaticCodeCheckValidityWithErrors(staticCode, flags, requirement, nil)
            == errSecSuccess
    }
}
