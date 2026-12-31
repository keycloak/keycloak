package org.keycloak.ssf.event.token;

import java.util.LinkedHashMap;

import org.keycloak.ssf.subject.SubjectId;
import org.keycloak.ssf.subject.SubjectIdJsonDeserializer;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

/**
 * Represents a RFC8417 Security Event Token (SET).
 *
 * See: https://datatracker.ietf.org/doc/html/rfc8417
 */
public class SsfSecurityEventToken extends AbstractSecurityEventToken {

    @JsonProperty("sub_id")
    @JsonDeserialize(using = SubjectIdJsonDeserializer.class)
    protected SubjectId subjectId;

    @JsonProperty("txn")
    protected String txn;

    /**
     * Returns a shallow copy of this token: the copy has its own
     * claims, {@code aud} array and {@code events} map, but shares the
     * subject and the event payload objects with this token. Callers
     * that need a variant of a token copy it and then replace
     * individual claims.
     *
     * <p>Every claim added to this class or its superclass must be
     * copied here.
     */
    public SsfSecurityEventToken copy() {
        SsfSecurityEventToken copy = new SsfSecurityEventToken();
        copy.setJti(getJti());
        copy.setIss(getIss());
        copy.setIat(getIat());
        copy.setAud(getAud() != null ? getAud().clone() : null);
        copy.setEvents(new LinkedHashMap<>(getEvents()));
        copy.setSubjectId(subjectId);
        copy.setTxn(txn);
        return copy;
    }

    public SubjectId getSubjectId() {
        return subjectId;
    }

    public void setSubjectId(SubjectId subjectId) {
        this.subjectId = subjectId;
    }

    public SsfSecurityEventToken subjectId(SubjectId subjectId) {
        setSubjectId(subjectId);
        return this;
    }

    public SsfSecurityEventToken txn(String txn) {
        setTxn(txn);
        return this;
    }

    public String getTxn() {
        return txn;
    }

    public void setTxn(String txn) {
        this.txn = txn;
    }
}
