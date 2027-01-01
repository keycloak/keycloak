/*
 * Copyright 2016 Red Hat, Inc. and/or its affiliates
 * and other contributors as indicated by the @author tags.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.keycloak.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import org.keycloak.common.util.Base64Url;
import org.keycloak.crypto.KeyUse;
import org.keycloak.crypto.KeyWrapper;
import org.keycloak.crypto.PublicKeysWrapper;
import org.keycloak.jose.jwk.AKPPublicJWK;
import org.keycloak.jose.jwk.ECPublicJWK;
import org.keycloak.jose.jwk.JSONWebKeySet;
import org.keycloak.jose.jwk.JWK;
import org.keycloak.jose.jwk.OKPPublicJWK;
import org.keycloak.jose.jwk.RSAPublicJWK;
import org.keycloak.rule.CryptoInitRule;

import org.junit.ClassRule;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;


public abstract class JWKSUtilsTest {

    @ClassRule
    public static CryptoInitRule cryptoInitRule = new CryptoInitRule();

    private static final String RSA_N =
            "0vx7agoebGcQSuuPiLJXZptN9nndrQmbXEps2aiAFbWhM78LhWx4cbbfAAtVT86zwu1RK7aPFFxuhDR1L6tSoc_BJECPebWKRXjBZCiFV4n3oknjhMstn64tZ_2W-5JsGY4Hc5n9yBXArwl93lqt7_RN5w6Cf0h4QyQ5v-65YGjQR0_FDW2QvzqY368QQMicAtaSqzs8KJZgnYb9c7d0zgdAZHzu6qMQvRL5hajrn1n91CbOpbISD08qNLyrdkt-bFTWhAI4vMQFh6WeZu0fM4lFd2NcRwr3XPksINHaQ-G_xBniIqbw0Ls1jF44-csFCur-kEgU8awapJzKnqDKgw";
    private static final String RSA_E = "AQAB";
    private static final String EC_CRV = "P-384";
    private static final String EC_X =
            "KVZ5h_W0-8fXmUrxmyRpO_9vwwI7urXfyxGdxm1hpEuhPj2hhDxivnb2BhNvtC6O";
    private static final String EC_Y =
            "1J3JVw_zR3uB3biAE7fs3V_4tJy2M1JinzWj9a4je5GSoW6zgGV4bk85OcuyUAhj";

    @Test
    public void thumbprintRsa() throws Exception {
        RSAPublicJWK rsaJwk = new RSAPublicJWK();
        rsaJwk.setKeyType("RSA");
        rsaJwk.setAlgorithm("RS256");
        rsaJwk.setKeyId("2011-04-29");
        rsaJwk.setModulus(RSA_N);
        rsaJwk.setPublicExponent(RSA_E);

        JWK jwk = new JWK();
        jwk.setKeyType("RSA");
        jwk.setAlgorithm("RS256");
        jwk.setKeyId("2011-04-29");
        jwk.setOtherClaims(RSAPublicJWK.MODULUS, RSA_N);
        jwk.setOtherClaims(RSAPublicJWK.PUBLIC_EXPONENT, RSA_E);

        // RFC 7638 Section 3.1 expected thumbprint
        String expected = "NzbLsXh8uDCcd-6MNwXF4W_7noWXFZAfHkxZsRGC9Xs";
        assertEquals(expected, JWKSUtils.computeThumbprint(rsaJwk));
        assertEquals(expected, JWKSUtils.computeThumbprint(jwk));
    }

    @Test
    public void thumbprintEc() throws Exception {
        ECPublicJWK ecJwk = new ECPublicJWK();
        ecJwk.setKeyType("EC");
        ecJwk.setAlgorithm("ES384");
        ecJwk.setCrv(EC_CRV);
        ecJwk.setX(EC_X);
        ecJwk.setY(EC_Y);

        JWK jwk = new JWK();
        jwk.setKeyType("EC");
        jwk.setAlgorithm("ES384");
        jwk.setOtherClaims(ECPublicJWK.CRV, EC_CRV);
        jwk.setOtherClaims(ECPublicJWK.X, EC_X);
        jwk.setOtherClaims(ECPublicJWK.Y, EC_Y);

        String expected = expectedThumbprint(
                "{\"crv\":\"" + EC_CRV + "\",\"kty\":\"EC\","
                        + "\"x\":\"" + EC_X + "\","
                        + "\"y\":\"" + EC_Y + "\"}");
        assertEquals(expected, JWKSUtils.computeThumbprint(ecJwk));
        assertEquals(expected, JWKSUtils.computeThumbprint(jwk));
    }

    @Test
    public void thumbprintOkp() throws Exception {
        String x = "11qYAYKxCrfVS_7TyWQHOg7hcvPapiMlrwIaaPcHURo";

        OKPPublicJWK okpJwk = new OKPPublicJWK();
        okpJwk.setKeyType("OKP");
        okpJwk.setAlgorithm("EdDSA");
        okpJwk.setCrv("Ed25519");
        okpJwk.setX(x);

        JWK jwk = new JWK();
        jwk.setKeyType("OKP");
        jwk.setAlgorithm("EdDSA");
        jwk.setOtherClaims(OKPPublicJWK.CRV, "Ed25519");
        jwk.setOtherClaims(OKPPublicJWK.X, x);

        String expected = expectedThumbprint(
                "{\"crv\":\"Ed25519\",\"kty\":\"OKP\",\"x\":\"" + x + "\"}");
        assertEquals(expected, JWKSUtils.computeThumbprint(okpJwk));
        assertEquals(expected, JWKSUtils.computeThumbprint(jwk));
    }

    @Test
    public void thumbprintAkp() throws Exception {
        String pub = "dGVzdC1wdWJsaWMta2V5";

        AKPPublicJWK akpJwk = new AKPPublicJWK();
        akpJwk.setKeyType("AKP");
        akpJwk.setAlgorithm("ML-DSA-65");
        akpJwk.setPub(pub);

        JWK jwk = new JWK();
        jwk.setKeyType("AKP");
        jwk.setAlgorithm("ML-DSA-65");
        jwk.setOtherClaims(AKPPublicJWK.PUB, pub);

        String expected = expectedThumbprint(
                "{\"alg\":\"ML-DSA-65\",\"kty\":\"AKP\",\"pub\":\"" + pub + "\"}");
        assertEquals(expected, JWKSUtils.computeThumbprint(akpJwk));
        assertEquals(expected, JWKSUtils.computeThumbprint(jwk));
    }

    private static String expectedThumbprint(String canonicalJson) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(
                canonicalJson.getBytes(StandardCharsets.UTF_8));
        return Base64Url.encode(hash);
    }

    @Test
    public void unsupportedKeyType() {
        JWK jwk = new JWK();
        jwk.setKeyType("OCT");
        assertThrows(UnsupportedOperationException.class, () -> JWKSUtils.computeThumbprint(jwk));
    }

    @Test
    public void publicRs256() throws Exception {
        String kidRsa1 = "key1";
        String kidRsa2 = "key2";
        String kidInvalidKey = "ignored";
        String kidEC1 = "key3";
        String kidEC2 = "key4";

        String rsaN =
                "soFDjoZ5mQ8XAA7reQAFg90inKAHk0DXMTizo4JuOsgzUbhcplIeZ7ks83hsEjm8mP8lUVaHMPMAHEIp3gu6Xxsg-s73ofx1dtt_Fo7aj8j383MFQGl8-FvixTVobNeGeC0XBBQjN8lEl-lIwOa4ZoERNAShplTej0ntDp7TQm0=";

        RSAPublicJWK rsa1 = new RSAPublicJWK();
        rsa1.setKeyType("RSA");
        rsa1.setAlgorithm("RS256");
        rsa1.setPublicKeyUse("sig");
        rsa1.setKeyId(kidRsa1);
        rsa1.setModulus(rsaN);
        rsa1.setPublicExponent(RSA_E);

        RSAPublicJWK rsa2 = new RSAPublicJWK();
        rsa2.setKeyType("RSA");
        rsa2.setPublicKeyUse("sig");
        rsa2.setKeyId(kidRsa2);
        rsa2.setModulus(rsaN);
        rsa2.setPublicExponent(RSA_E);

        RSAPublicJWK rsa3 = new RSAPublicJWK();
        rsa3.setKeyType("RSA");
        rsa3.setAlgorithm("RS512");
        rsa3.setPublicKeyUse("sig");
        rsa3.setKeyId(kidRsa1);
        rsa3.setModulus(rsaN);
        rsa3.setPublicExponent(RSA_E);

        RSAPublicJWK rsaNoUse = new RSAPublicJWK();
        rsaNoUse.setKeyType("RSA");
        rsaNoUse.setKeyId(kidInvalidKey);
        rsaNoUse.setModulus(rsaN);
        rsaNoUse.setPublicExponent(RSA_E);

        ECPublicJWK ec1 = new ECPublicJWK();
        ec1.setKeyType("EC");
        ec1.setPublicKeyUse("sig");
        ec1.setAlgorithm("ES384");
        ec1.setKeyId(kidEC1);
        ec1.setCrv(EC_CRV);
        ec1.setX(EC_X);
        ec1.setY(EC_Y);

        ECPublicJWK ec2 = new ECPublicJWK();
        ec2.setKeyType("EC");
        ec2.setPublicKeyUse("sig");
        ec2.setKeyId(kidEC2);
        ec2.setCrv(EC_CRV);
        ec2.setX(EC_X);
        ec2.setY(EC_Y);

        JSONWebKeySet jsonWebKeySet = new JSONWebKeySet();
        jsonWebKeySet.setKeys(new JWK[] {rsa1, rsa2, rsa3, rsaNoUse, ec1, ec2});

        PublicKeysWrapper keyWrappersForUse = JWKSUtils.getKeyWrappersForUse(jsonWebKeySet, JWK.Use.SIG);
        assertEquals(5, keyWrappersForUse.getKeys().size());

        // get by both kid and alg
        KeyWrapper key = keyWrappersForUse.getKeyByKidAndAlg(kidRsa1, "RS256");
        assertNotNull(key);
        assertEquals("RS256", key.getAlgorithmOrDefault());
        assertEquals(KeyUse.SIG, key.getUse());
        assertEquals(kidRsa1, key.getKid());
        assertEquals("RSA", key.getType());

        // get by both kid and alg with RS512. It is same 'kid' as the previous, but should choose "RS512" key now
        key = keyWrappersForUse.getKeyByKidAndAlg(kidRsa1, "RS512");
        assertNotNull(key);
        assertEquals("RS512", key.getAlgorithmOrDefault());
        assertEquals(KeyUse.SIG, key.getUse());
        assertEquals(kidRsa1, key.getKid());
        assertEquals("RSA", key.getType());

        // Get by kid only. Should choose default algorithm, so RS256
        key = keyWrappersForUse.getKeyByKidAndAlg(kidRsa1, null);
        assertNotNull(key);
        assertEquals("RS256", key.getAlgorithmOrDefault());
        assertEquals(KeyUse.SIG, key.getUse());
        assertEquals(kidRsa1, key.getKid());
        assertEquals("RSA", key.getType());

        key = keyWrappersForUse.getKeyByKidAndAlg(kidRsa2, null);
        assertNotNull(key);
        assertEquals("RS256", key.getAlgorithmOrDefault());
        assertEquals(KeyUse.SIG, key.getUse());
        assertEquals(kidRsa2, key.getKid());
        assertEquals("RSA", key.getType());

        key = keyWrappersForUse.getKeyByKidAndAlg(kidEC1, null);
        assertNotNull(key);
        assertEquals("ES384", key.getAlgorithmOrDefault());
        assertEquals(KeyUse.SIG, key.getUse());
        assertEquals(kidEC1, key.getKid());
        assertEquals("EC", key.getType());

        key = keyWrappersForUse.getKeyByKidAndAlg(kidEC2, null);
        assertNotNull(key);
        assertEquals("ES384", key.getAlgorithmOrDefault());
        assertEquals(KeyUse.SIG, key.getUse());
        assertEquals(kidEC2, key.getKid());
        assertEquals("EC", key.getType());

        // Search by alg only
        key = keyWrappersForUse.getKeyByKidAndAlg(null, "ES384");
        assertNotNull(key);
        assertEquals("ES384", key.getAlgorithmOrDefault());
        assertEquals(KeyUse.SIG, key.getUse());
        assertEquals(kidEC1, key.getKid());
        assertEquals("EC", key.getType());
    }

}
