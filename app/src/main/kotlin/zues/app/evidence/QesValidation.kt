package zues.app.evidence

import java.time.Instant

/**
 * What a qualified signature provider reports when it validates a signature artefact (ADR-015 §2.4, Rule: PM-GA-018;
 * Regulation (EU) 910/2014 art. 32): the hash the signature is over, whether it is a qualified signature, whether its
 * issuer is a qualified trust service provider on the EU trusted list, whether the certificate was valid at
 * [signedAt], and the signer's name as the certificate states it — the name only, never an identity number.
 */
data class QesValidation(
    val signedHash: String,
    val qualified: Boolean,
    val trustedListIssuer: Boolean,
    val certificateValidAtSigning: Boolean,
    val signedAt: Instant,
    val certificateName: String,
)

/**
 * The provider-neutral validation side of the signing port (ADR-015 §2.4): domain code hands it a signature artefact
 * exactly as the signer returned it and gets the provider's [QesValidation] back; it never names the provider or sees
 * its wire format. Evrotrust's adapter is not built (ADR-015 §6); with no adapter there is no bean, and a QES is
 * refused as unavailable — never pretended valid.
 */
interface QesValidator {
    /** Who validated, as the record keeps it — the adapter's provider name. */
    val provider: String
    fun validate(signature: ByteArray): QesValidation
}

/** No validation adapter is configured (ADR-015 §2.6) → 503. */
class QesValidationUnavailable : RuntimeException("qualified signatures cannot be validated: no signature provider is configured (ADR-015)")
