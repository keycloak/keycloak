package org.keycloak.ssf.transmitter.subject;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;

import org.keycloak.models.ClientModel;
import org.keycloak.models.KeycloakContext;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.KeycloakSessionFactory;
import org.keycloak.models.KeycloakUriInfo;
import org.keycloak.models.ProtocolMapperModel;
import org.keycloak.models.RealmModel;
import org.keycloak.models.UserModel;
import org.keycloak.models.UserProvider;
import org.keycloak.protocol.ProtocolMapper;
import org.keycloak.protocol.oidc.mappers.PairwiseSubMapperHelper;
import org.keycloak.protocol.oidc.mappers.SHA256PairwiseSubMapper;
import org.keycloak.protocol.oidc.mappers.UserAttributeMapper;
import org.keycloak.ssf.SsfException;
import org.keycloak.ssf.subject.ComplexSubjectId;
import org.keycloak.ssf.subject.EmailSubjectId;
import org.keycloak.ssf.subject.IssuerSubjectId;
import org.keycloak.ssf.subject.OpaqueSubjectId;
import org.keycloak.ssf.subject.SubjectId;
import org.keycloak.ssf.transmitter.stream.StreamConfig;
import org.keycloak.urls.UrlType;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link PairwiseSubjectRewriter}: which subjects are
 * rewritten to the receiver client's pairwise subject identifier, which
 * pass through, and that the internal user ID is never used as a
 * fallback.
 */
class PairwiseSubjectRewriterTest {

    static final String REALM_NAME = "test";
    static final String BASE_URI = "https://kc.example.test/";
    static final String ISSUER = "https://kc.example.test/realms/" + REALM_NAME;
    static final String FOREIGN_ISSUER = "https://idp.example.test";

    static final String CLIENT_UUID = "receiver-client-uuid";
    static final String USER_ID = "8f6b1a52-6f0b-4c0e-9d0c-2f1f8d1f7a11";

    static final String SECTOR_IDENTIFIER_URI = "https://receiver.example.test/sector.json";
    static final String SALT = "test-salt";

    static final String PAIRWISE_MAPPER_ID = "oidc-sha256-pairwise-sub-mapper";
    static final String OTHER_MAPPER_ID = UserAttributeMapper.PROVIDER_ID;

    KeycloakSession session;
    RealmModel realm;
    ClientModel receiverClient;
    UserProvider userProvider;
    UserModel user;
    StreamConfig stream;

    SHA256PairwiseSubMapper pairwiseMapper = new SHA256PairwiseSubMapper();
    PairwiseSubjectRewriter rewriter;

    @BeforeEach
    void setUp() {
        session = mock(KeycloakSession.class);
        realm = mock(RealmModel.class);
        receiverClient = mock(ClientModel.class);
        userProvider = mock(UserProvider.class);
        user = mock(UserModel.class);

        KeycloakContext context = mock(KeycloakContext.class);
        KeycloakUriInfo uriInfo = mock(KeycloakUriInfo.class);
        KeycloakSessionFactory sessionFactory = mock(KeycloakSessionFactory.class);

        lenient().when(session.getContext()).thenReturn(context);
        lenient().when(context.getRealm()).thenReturn(realm);
        lenient().when(context.getUri(UrlType.FRONTEND)).thenReturn(uriInfo);
        lenient().when(uriInfo.getBaseUri()).thenReturn(URI.create(BASE_URI));
        lenient().when(realm.getName()).thenReturn(REALM_NAME);
        lenient().when(realm.getClientById(CLIENT_UUID)).thenReturn(receiverClient);
        lenient().when(receiverClient.getClientId()).thenReturn("receiver");

        lenient().when(session.users()).thenReturn(userProvider);
        lenient().when(userProvider.getUserById(realm, USER_ID)).thenReturn(user);
        lenient().when(user.getId()).thenReturn(USER_ID);

        lenient().when(session.getKeycloakSessionFactory()).thenReturn(sessionFactory);
        lenient().when(sessionFactory.getProviderFactory(ProtocolMapper.class, PAIRWISE_MAPPER_ID))
                .thenReturn(pairwiseMapper);
        lenient().when(sessionFactory.getProviderFactory(ProtocolMapper.class, OTHER_MAPPER_ID))
                .thenReturn(new UserAttributeMapper());

        stream = new StreamConfig();
        stream.setStreamId("stream-1");
        stream.setClientId(CLIENT_UUID);

        rewriter = new PairwiseSubjectRewriter(session);
    }

    @Test
    void issSubWithLocalIssuer_isRewrittenToPairwiseSubject() {
        receiverHasMappers(otherMapper(), pairwiseMapper());
        IssuerSubjectId subject = issSub(ISSUER, USER_ID);

        SubjectId result = rewriter.rewrite(subject, stream, ISSUER);

        IssuerSubjectId rewritten = assertInstanceOf(IssuerSubjectId.class, result);
        assertNotSame(subject, rewritten, "the original subject must not be reused");
        assertEquals(ISSUER, rewritten.getIss());
        assertEquals(expectedPairwiseSubject(), rewritten.getSub());
        assertNotEquals(USER_ID, rewritten.getSub());
        assertEquals(USER_ID, subject.getSub(), "the original subject must not be modified");
    }

    @Test
    void issSubWithRealmIssuerDifferentFromTokenIssuer_isRewritten() {
        // A trusted emitter names the user with the realm issuer; the SET
        // itself may be issued under a different (SSF-specific) issuer URL.
        receiverHasMappers(pairwiseMapper());

        SubjectId result = rewriter.rewrite(issSub(ISSUER, USER_ID), stream, "https://ssf.example.test/issuer");

        assertEquals(expectedPairwiseSubject(), assertInstanceOf(IssuerSubjectId.class, result).getSub());
    }

    @Test
    void complexSubject_onlyUserMemberIsRewritten() {
        receiverHasMappers(pairwiseMapper());
        ComplexSubjectId complex = new ComplexSubjectId();
        complex.setUser(issSub(ISSUER, USER_ID));
        OpaqueSubjectId sessionSubject = opaque("session-1");
        complex.setSession(sessionSubject);
        OpaqueSubjectId tenantSubject = opaque("tenant-1");
        complex.setTenant(tenantSubject);

        SubjectId result = rewriter.rewrite(complex, stream, ISSUER);

        ComplexSubjectId rewritten = assertInstanceOf(ComplexSubjectId.class, result);
        assertNotSame(complex, rewritten);
        assertEquals(expectedPairwiseSubject(), assertInstanceOf(IssuerSubjectId.class, rewritten.getUser()).getSub());
        assertSame(sessionSubject, rewritten.getSession());
        assertSame(tenantSubject, rewritten.getTenant());
        assertEquals(USER_ID, ((IssuerSubjectId) complex.getUser()).getSub(),
                "the original subject must not be modified");
    }

    @Test
    void opaqueSubjectResolvingToUser_isRewritten() {
        receiverHasMappers(pairwiseMapper());

        SubjectId result = rewriter.rewrite(opaque(USER_ID), stream, ISSUER);

        assertEquals(expectedPairwiseSubject(), assertInstanceOf(OpaqueSubjectId.class, result).getId());
    }

    @Test
    void opaqueSubjectNotResolvingToUser_passesThrough() {
        // e.g. the stream ID subject of a verification event
        receiverHasMappers(pairwiseMapper());
        OpaqueSubjectId subject = opaque("stream-1");

        assertSame(subject, rewriter.rewrite(subject, stream, ISSUER));
    }

    @Test
    void receiverWithoutPairwiseMapper_passesThrough() {
        receiverHasMappers(otherMapper());
        IssuerSubjectId subject = issSub(ISSUER, USER_ID);

        assertSame(subject, rewriter.rewrite(subject, stream, ISSUER));
    }

    @Test
    void issSubWithForeignIssuer_passesThrough() {
        receiverHasMappers(pairwiseMapper());
        IssuerSubjectId subject = issSub(FOREIGN_ISSUER, "external-subject");

        assertSame(subject, rewriter.rewrite(subject, stream, ISSUER));
    }

    @Test
    void emailSubject_passesThrough() {
        receiverHasMappers(pairwiseMapper());
        EmailSubjectId subject = new EmailSubjectId();
        subject.setEmail("user@example.test");

        assertSame(subject, rewriter.rewrite(subject, stream, ISSUER));
    }

    @Test
    void nullSubject_passesThrough() {
        assertSame(null, rewriter.rewrite(null, stream, ISSUER));
    }

    @Test
    void issSubWithUnresolvableUser_failsInsteadOfLeakingTheUserId() {
        receiverHasMappers(pairwiseMapper());

        assertThrows(SsfException.class,
                () -> rewriter.rewrite(issSub(ISSUER, "unknown-user-id"), stream, ISSUER));
    }

    @Test
    void pairwiseSubjectNotComputable_failsInsteadOfLeakingTheUserId() {
        // No salt: the mapper cannot compute a subject.
        ProtocolMapperModel broken = pairwiseMapper();
        broken.getConfig().remove(PairwiseSubMapperHelper.PAIRWISE_SUB_ALGORITHM_SALT);
        receiverHasMappers(broken);

        assertThrows(SsfException.class,
                () -> rewriter.rewrite(issSub(ISSUER, USER_ID), stream, ISSUER));
    }

    @Test
    void multiplePairwiseMappersYieldingDifferentSubjects_fail() {
        // Which of the two sets the sub of an OIDC token is not defined,
        // so there is no subject the receiver is known to correlate on.
        ProtocolMapperModel otherSalt = pairwiseMapper();
        otherSalt.getConfig().put(PairwiseSubMapperHelper.PAIRWISE_SUB_ALGORITHM_SALT, "other-salt");
        receiverHasMappers(pairwiseMapper(), otherSalt);

        assertThrows(SsfException.class,
                () -> rewriter.rewrite(issSub(ISSUER, USER_ID), stream, ISSUER));
    }

    @Test
    void multiplePairwiseMappersYieldingTheSameSubject_isRewritten() {
        receiverHasMappers(pairwiseMapper(), pairwiseMapper());

        SubjectId result = rewriter.rewrite(issSub(ISSUER, USER_ID), stream, ISSUER);

        assertEquals(expectedPairwiseSubject(), assertInstanceOf(IssuerSubjectId.class, result).getSub());
    }

    // --- helpers -----------------------------------------------------------

    /** The value the same client would see as {@code sub} in its tokens. */
    String expectedPairwiseSubject() {
        return pairwiseMapper.generateSub(pairwiseMapper(), receiverClient, user);
    }

    void receiverHasMappers(ProtocolMapperModel... mappers) {
        when(receiverClient.getProtocolMappersStream()).thenAnswer(invocation -> Stream.of(mappers));
    }

    static ProtocolMapperModel pairwiseMapper() {
        ProtocolMapperModel model = new ProtocolMapperModel();
        model.setName("pairwise");
        model.setProtocolMapper(PAIRWISE_MAPPER_ID);
        Map<String, String> config = new HashMap<>();
        config.put(PairwiseSubMapperHelper.SECTOR_IDENTIFIER_URI, SECTOR_IDENTIFIER_URI);
        config.put(PairwiseSubMapperHelper.PAIRWISE_SUB_ALGORITHM_SALT, SALT);
        model.setConfig(config);
        return model;
    }

    static ProtocolMapperModel otherMapper() {
        ProtocolMapperModel model = new ProtocolMapperModel();
        model.setName("other");
        model.setProtocolMapper(OTHER_MAPPER_ID);
        model.setConfig(new HashMap<>());
        return model;
    }

    static IssuerSubjectId issSub(String iss, String sub) {
        IssuerSubjectId subject = new IssuerSubjectId();
        subject.setIss(iss);
        subject.setSub(sub);
        return subject;
    }

    static OpaqueSubjectId opaque(String id) {
        OpaqueSubjectId subject = new OpaqueSubjectId();
        subject.setId(id);
        return subject;
    }
}
