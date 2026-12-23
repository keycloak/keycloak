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

package org.keycloak.authentication.authenticators.client;

import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

import org.keycloak.events.Errors;
import org.keycloak.events.Event;
import org.keycloak.events.EventBuilder;
import org.keycloak.models.KeycloakSession;
import org.keycloak.models.RealmModel;
import org.keycloak.models.utils.KeycloakModelUtils;
import org.keycloak.representations.idm.OAuth2ErrorRepresentation;

import org.jboss.logging.Logger;

/**
 * @author <a href="mailto:mposolda@redhat.com">Marek Posolda</a>
 */
public class ClientAuthUtil {

    private static final Logger logger = Logger.getLogger(ClientAuthUtil.class);


    public static Response errorResponse(int status, String error, String errorDescription) {
        OAuth2ErrorRepresentation errorRep = new OAuth2ErrorRepresentation(error, errorDescription);
        return Response.status(status).entity(errorRep).type(MediaType.APPLICATION_JSON_TYPE).build();
    }

    /**
     * Whether the failure was caused by the database, as opposed to a problem with the request or the credentials.
     * <p>
     * A failure of the data itself is not one: SQLSTATE class 22 (data exception, for example a value that is too long
     * for its column) and class 23 (integrity constraint violation) are caused by what was sent to the database, which
     * may come from the request.
     */
    public static boolean isDatabaseFailure(Throwable failure) {
        // Stops when the cause chain ends or repeats
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable t = failure; t != null && visited.add(t); t = t.getCause()) {
            if (t instanceof SQLException sqlException) {
                String sqlState = sqlException.getSQLState();
                return sqlState == null || !(sqlState.startsWith("22") || sqlState.startsWith("23"));
            }
        }
        return false;
    }

    /**
     * Records a {@link Errors#SERVER_ERROR} event for a client authentication that failed because of the database, on a
     * best-effort basis. It is recorded in a new session and transaction, as the connection of the current one may be
     * broken, and even reading the event settings of the realm can need the database.
     * <p>
     * A failure to record the event is only logged, as it must not replace the error response.
     */
    public static void recordServerError(KeycloakSession session, EventBuilder event) {
        try {
            Event snapshot = event.getEvent().clone();
            KeycloakModelUtils.runJobInTransaction(session.getKeycloakSessionFactory(), session.getContext(), newSession -> {
                RealmModel realm = newSession.realms().getRealm(snapshot.getRealmId());
                new EventBuilder(realm, newSession, snapshot).storeImmediately(false).error(Errors.SERVER_ERROR);
            });
        } catch (RuntimeException e) {
            logger.warn("Failed to record the server error event", e);
        }
    }

}
