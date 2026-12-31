package org.keycloak.ssf.transmitter.subject;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.ProtocolMapperModel;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.protocol.ProtocolMapper;
import org.keycloak.protocol.oidc.mappers.AbstractPairwiseSubMapper;
import org.keycloak.provider.ProviderFactory;
import org.keycloak.ssf.SsfException;
import org.keycloak.ssf.subject.ComplexSubjectId;
import org.keycloak.ssf.subject.IssuerSubjectId;
import org.keycloak.ssf.subject.OpaqueSubjectId;
import org.keycloak.ssf.subject.SubjectId;
import org.keycloak.ssf.subject.SubjectUserLookup;
import org.keycloak.ssf.transmitter.stream.StreamConfig;

/**
 * Replaces the internal Keycloak user ID in the subject of an outgoing
 * Security Event Token with the pairwise subject identifier of the
 * receiver client, when that client has a pairwise subject identifier
 * mapper configured.
 *
 * <p>A client with a pairwise mapper only ever sees the pairwise
 * {@code sub} in its ID tokens, access tokens and logout tokens, so it
 * cannot correlate a SET that carries the internal user ID — and
 * sending that ID would hand the receiver the very global identifier
 * the pairwise mapper is meant to hide.
 *
 * <p>The rewrite runs at delivery time, right before the SET is signed
 * for one specific stream. Everything upstream — the subject gates,
 * the purge snapshot lookups and the trusted-emitter subject
 * resolution — keeps working on the internal user ID.
 *
 * <p>Only subjects that identify a local user by its ID are rewritten:
 * an {@code iss_sub} subject whose issuer is this realm, and an
 * {@code opaque} subject whose ID resolves to a user. For a complex
 * subject only the {@code user} member is considered. All other
 * formats ({@code email}, federated {@code iss_sub}, ...) pass through
 * unchanged.
 *
 * <p>Only mappers defined directly on the receiver client are
 * considered, in line with
 * {@link org.keycloak.protocol.oidc.utils.PairwiseSubMapperUtils#isPairwiseSubjectMatching}.
 *
 * <p>A client can carry several pairwise mappers. They all have the
 * same priority, so which one ends up setting the {@code sub} of an
 * OIDC token is not defined. If they do not all yield the same subject
 * for the user, there is no single identifier the receiver is known to
 * correlate on, and the rewrite fails instead of guessing.
 */
public class PairwiseSubjectRewriter {

    protected final KeycloakSession session;

    public PairwiseSubjectRewriter(KeycloakSession session) {
        this.session = session;
    }

    /**
     * Returns the subject to put on the wire for the given stream.
     * Returns the very same {@code subjectId} instance when nothing
     * needs to change; otherwise a copy — the given subject is never
     * modified.
     *
     * @param subjectId   the subject of the outgoing SET, may be {@code null}
     * @param stream      the stream the SET is delivered to
     * @param tokenIssuer the {@code iss} of the outgoing SET
     * @throws SsfException if the receiver has a pairwise mapper but
     *                      the pairwise subject cannot be computed, or
     *                      if its pairwise mappers yield different
     *                      subjects. The internal user ID is never used
     *                      as a fallback.
     */
    public SubjectId rewrite(SubjectId subjectId, StreamConfig stream, String tokenIssuer) {

        if (subjectId == null || stream == null || stream.getClientId() == null) {
            return subjectId;
        }

        SubjectId userSubject = subjectId instanceof ComplexSubjectId complex ? complex.getUser() : subjectId;
        String userId = extractLocalUserId(userSubject, tokenIssuer);
        if (userId == null) {
            return subjectId;
        }

        RealmModel realm = session.getContext().getRealm();
        ClientModel receiverClient = realm.getClientById(stream.getClientId());
        if (receiverClient == null) {
            return subjectId;
        }

        List<PairwiseMapper> pairwiseMappers = findPairwiseMappers(receiverClient);
        if (pairwiseMappers.isEmpty()) {
            return subjectId;
        }

        UserModel user = PurgedUserSnapshot.resolveUserOrSnapshot(session, realm, userId);
        if (user == null) {
            if (userSubject instanceof OpaqueSubjectId) {
                // An opaque ID is not necessarily a user ID (e.g. the stream
                // ID of a verification event), so there is nothing to hide.
                return subjectId;
            }
            throw new SsfException("Receiver client has a pairwise subject identifier mapper but the user of the "
                    + "event subject could not be resolved. clientId=" + receiverClient.getClientId()
                    + " streamId=" + stream.getStreamId());
        }

        String pairwiseSubject = generatePairwiseSubject(pairwiseMappers, receiverClient, user, stream);
        SubjectId rewrittenUserSubject = withUserIdentifier(userSubject, pairwiseSubject);

        if (subjectId instanceof ComplexSubjectId complex) {
            return withUser(complex, rewrittenUserSubject);
        }
        return rewrittenUserSubject;
    }

    /**
     * Returns the internal user ID the given subject refers to, or
     * {@code null} if the subject does not identify a local user by its
     * ID and therefore is not a candidate for the rewrite.
     */
    protected String extractLocalUserId(SubjectId userSubject, String tokenIssuer) {
        if (userSubject instanceof IssuerSubjectId issuerSubject) {
            String sub = issuerSubject.getSub();
            if (sub == null || sub.isBlank() || !isLocalIssuer(issuerSubject.getIss(), tokenIssuer)) {
                return null;
            }
            return sub;
        }
        if (userSubject instanceof OpaqueSubjectId opaqueSubject) {
            String id = opaqueSubject.getId();
            return id == null || id.isBlank() ? null : id;
        }
        return null;
    }

    /**
     * Returns {@code true} if the issuer of an {@code iss_sub} subject
     * is this transmitter, which means {@code sub} is an internal user
     * ID. Natively emitted events reuse the issuer of the SET; subjects
     * supplied by a trusted emitter use the realm issuer.
     */
    protected boolean isLocalIssuer(String subjectIssuer, String tokenIssuer) {
        if (subjectIssuer == null) {
            return false;
        }
        return subjectIssuer.equals(tokenIssuer) || SubjectUserLookup.isRealmIssuer(session, subjectIssuer);
    }

    /**
     * Finds the pairwise subject identifier mappers defined directly on
     * the receiver client.
     */
    protected List<PairwiseMapper> findPairwiseMappers(ClientModel receiverClient) {
        KeycloakSessionFactory sessionFactory = session.getKeycloakSessionFactory();
        return receiverClient.getProtocolMappersStream()
                .map(mapperModel -> {
                    ProviderFactory<ProtocolMapper> factory =
                            sessionFactory.getProviderFactory(ProtocolMapper.class, mapperModel.getProtocolMapper());
                    return factory instanceof AbstractPairwiseSubMapper mapper
                            ? new PairwiseMapper(mapperModel, mapper)
                            : null;
                })
                .filter(Objects::nonNull)
                .toList();
    }

    /**
     * Computes the pairwise subject of the user for the receiver client.
     * All given mappers must agree on it.
     */
    protected String generatePairwiseSubject(List<PairwiseMapper> pairwiseMappers, ClientModel receiverClient,
                                             UserModel user, StreamConfig stream) {
        String pairwiseSubject = null;
        for (PairwiseMapper pairwiseMapper : pairwiseMappers) {
            String candidate = generatePairwiseSubject(pairwiseMapper, receiverClient, user, stream);
            if (pairwiseSubject != null && !pairwiseSubject.equals(candidate)) {
                throw new SsfException("Receiver client has multiple pairwise subject identifier mappers that "
                        + "yield different subjects. clientId=" + receiverClient.getClientId()
                        + " streamId=" + stream.getStreamId());
            }
            pairwiseSubject = candidate;
        }
        return pairwiseSubject;
    }

    protected String generatePairwiseSubject(PairwiseMapper pairwiseMapper, ClientModel receiverClient,
                                             UserModel user, StreamConfig stream) {
        String pairwiseSubject;
        try {
            pairwiseSubject = pairwiseMapper.mapper().generateSub(pairwiseMapper.model(), receiverClient, user);
        } catch (RuntimeException e) {
            throw new SsfException("Could not compute the pairwise subject identifier for the receiver client. "
                    + "clientId=" + receiverClient.getClientId() + " streamId=" + stream.getStreamId(), e);
        }
        if (pairwiseSubject == null || pairwiseSubject.isBlank()) {
            throw new SsfException("Pairwise subject identifier mapper returned no subject for the receiver client. "
                    + "clientId=" + receiverClient.getClientId() + " streamId=" + stream.getStreamId());
        }
        return pairwiseSubject;
    }

    /**
     * Returns a copy of the given user subject that carries
     * {@code identifier} instead of the internal user ID.
     */
    protected SubjectId withUserIdentifier(SubjectId userSubject, String identifier) {
        if (userSubject instanceof IssuerSubjectId issuerSubject) {
            IssuerSubjectId copy = new IssuerSubjectId();
            copy.setIss(issuerSubject.getIss());
            copy.setSub(identifier);
            copyAttributes(issuerSubject, copy);
            return copy;
        }
        OpaqueSubjectId copy = new OpaqueSubjectId();
        copy.setId(identifier);
        copyAttributes(userSubject, copy);
        return copy;
    }

    /**
     * Returns a copy of the given complex subject with the {@code user}
     * member replaced.
     */
    protected ComplexSubjectId withUser(ComplexSubjectId complex, SubjectId userSubject) {
        ComplexSubjectId copy = complex.copy();
        copy.setUser(userSubject);
        return copy;
    }

    protected void copyAttributes(SubjectId source, SubjectId target) {
        Map<String, Object> attributes = source.getAttributes();
        if (attributes != null) {
            target.setAttributes(new HashMap<>(attributes));
        }
    }

    /**
     * A pairwise subject identifier mapper together with its
     * configuration on the receiver client.
     */
    protected record PairwiseMapper(ProtocolMapperModel model, AbstractPairwiseSubMapper mapper) {
    }
}
