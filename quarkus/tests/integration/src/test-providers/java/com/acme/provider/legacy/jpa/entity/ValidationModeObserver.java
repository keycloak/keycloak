package com.acme.provider.legacy.jpa.entity;

import jakarta.persistence.ValidationMode;

import org.hibernate.SessionFactory;
import org.hibernate.SessionFactoryObserver;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.tool.schema.ValidationConstraintDdlInfluence;
import org.jboss.logging.Logger;

public class ValidationModeObserver implements SessionFactoryObserver {

    @Override
    public void sessionFactoryCreated(SessionFactory factory) {
        Object mode = factory.getProperties().get(AvailableSettings.JAKARTA_VALIDATION_MODE);
        if (!ValidationMode.NONE.name().equals(String.valueOf(mode))) {
            throw new IllegalStateException("Expected validation mode NONE for the custom persistence unit, got " + mode);
        }
        Object ddlInfluence = factory.getProperties().get(AvailableSettings.APPLY_VALIDATION_CONSTRAINTS);
        if (!ValidationConstraintDdlInfluence.DISABLED.name().equalsIgnoreCase(String.valueOf(ddlInfluence))) {
            throw new IllegalStateException("Expected validation constraints to be disabled for schema generation, got " + ddlInfluence);
        }
        Logger.getLogger(ValidationModeObserver.class).infof("Custom persistence unit validation mode: %s", mode);
    }
}
