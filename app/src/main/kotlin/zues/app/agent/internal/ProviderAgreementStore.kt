package zues.app.agent.internal

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import zues.app.agent.Locality
import zues.app.agent.ProviderAgreement
import java.sql.Timestamp
import java.time.LocalDate
import java.util.UUID

/**
 * agent.provider_agreement (migration V202612270807) — the deployment's record of its model providers' processing
 * agreements, in the connection's own scope: read in any, written only where no entrance is named. Added, never changed.
 */
@Repository
class ProviderAgreementStore(private val jdbc: JdbcClient) {

    // Rule: PM-AI-013, PM-SEC-004
    fun add(a: ProviderAgreement) {
        jdbc.sql(
            """INSERT INTO agent.provider_agreement (id, provider, locality, agreement_ref, document_hash, valid_from, valid_to, by_issuer, by_subject, recorded_at)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
        ).params(
            a.id, a.provider, a.locality.name, a.agreementRef, a.documentHash, a.validFrom, a.validTo,
            a.recordedByIssuer, a.recordedBySubject, Timestamp.from(a.recordedAt),
        ).update()
    }

    /** Every record, in the order recorded. */
    // Rule: PM-AI-013
    fun all(): List<ProviderAgreement> =
        jdbc.sql(
            "SELECT id, provider, locality, agreement_ref, document_hash, valid_from, valid_to, by_issuer, by_subject, recorded_at FROM agent.provider_agreement ORDER BY seq",
        ).query { rs, _ ->
            ProviderAgreement(
                rs.getObject("id", UUID::class.java), rs.getString("provider"), Locality.valueOf(rs.getString("locality")),
                rs.getString("agreement_ref"), rs.getString("document_hash"), rs.getObject("valid_from", LocalDate::class.java),
                rs.getObject("valid_to", LocalDate::class.java), rs.getString("by_issuer"), rs.getString("by_subject"),
                rs.getTimestamp("recorded_at").toInstant(),
            )
        }.list()
}
