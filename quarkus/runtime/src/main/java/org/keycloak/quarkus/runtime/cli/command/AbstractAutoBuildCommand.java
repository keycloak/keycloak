/*
 * Copyright 2020 Red Hat, Inc. and/or its affiliates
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

package org.keycloak.quarkus.runtime.cli.command;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import org.keycloak.quarkus.runtime.Environment;
import org.keycloak.quarkus.runtime.cli.Picocli;
import org.keycloak.quarkus.runtime.configuration.Configuration;

import picocli.CommandLine;

import static org.keycloak.quarkus.runtime.Environment.isDevMode;
import static org.keycloak.quarkus.runtime.Environment.isDevProfile;
import static org.keycloak.quarkus.runtime.Environment.isRebuildCheck;

public abstract class AbstractAutoBuildCommand extends AbstractCommand {

    public static final String OPTIMIZED_BUILD_OPTION_LONG = "--optimized";

    public static final int FEATURE_DISABLED_EXIT_CODE = 4;
    public static final int REBUILT_EXIT_CODE = 10;

    @CommandLine.Mixin
    DryRunMixin dryRunMixin = new DryRunMixin();

    @CommandLine.Mixin
    HelpAllMixin helpAllMixin;

    @Override
    protected Optional<Integer> callCommand() {
        if (isRebuildCheck()) {
            if (requiresReAugmentation()) {
                runReAugmentation();
                return Optional.of(REBUILT_EXIT_CODE);
            }
            Environment.setRebuildCheck(false);
        }
        return Optional.empty();
    }

    boolean requiresReAugmentation() {
        if (picocli.isAutoBuildDisabled()) {
            return false; // will be validated by validateConfig
        }
        Map<String, String> rawPersistedProperties = Configuration.getRawPersistedProperties();
        if (rawPersistedProperties.isEmpty()) {
            return true; // no build yet
        }

        // check to see if we're trying to switch into or out of the dev profile - no other profile
        // is expected to influence build time options
        boolean isDev = isDevMode();
        boolean persistedDev = org.keycloak.common.util.Environment.DEV_PROFILE_VALUE
                .equals(Configuration.getRawPersistedProperties().get(org.keycloak.common.util.Environment.PROFILE));
        if (isDev ^ persistedDev) {
            return true;
        }

        // everything not ignored must match
        AtomicBoolean changed = new AtomicBoolean();
        picocli.checkChangesInBuildOptions((key, oldValue, newValue) -> {
            if (Picocli.isIgnoredPersistedOption(key)) {
                return;
            }
            if (key.startsWith(Picocli.KC_PROVIDER_FILE_PREFIX) && oldValue != null && newValue != null
                    && !Picocli.timestampChanged(oldValue, newValue) && Configuration.isOptimized()) {
                return;
            }
            changed.set(true);
        });
        return changed.get();
    }

    private void runReAugmentation() {
        String buildProfile = org.keycloak.common.util.Environment.DEV_PROFILE_VALUE;
        if(!isDevMode()) {
            spec.commandLine().getOut().println("Changes detected in configuration. Updating the server image.");
            if (Configuration.isOptimized()) {
                picocli.checkChangesInBuildOptionsDuringAutoBuild(spec.commandLine().getOut());
            }
            buildProfile = Environment.PROD_PROFILE_VALUE;
        }

        // clear the check, and change to the command runtime profile
        String currentProfile = org.keycloak.common.util.Environment.getProfile();
        if (!Objects.equals(buildProfile, currentProfile)) {
            Environment.setProfile(buildProfile);
            Configuration.resetConfig();
        }

        directBuild();

        if(!isDevMode()) {
            spec.commandLine().getOut().println("See the 'Creating an optimized Keycloak build' section of the configuration guide on how to create an optimized build.");
        }
    }

    void directBuild() {
        Build build = new Build();
        build.dryRunMixin = this.dryRunMixin;
        build.setPicocli(picocli);
        build.spec = spec;
        build.runCommand();
    }

    @Override
    protected void runCommand() {
        if (isServing() && Environment.isRunInContainer() && Environment.getScriptPid().filter(v -> !v.equals("1")).isPresent()) {
            picocli.warn("Keycloak is running inside a container, but is not PID 1. Graceful shutdown may not work. Use 'exec' in your entrypoint script to ensure signals are forwarded correctly. See https://www.keycloak.org/server/containers for more details.");
        }
        doBeforeRun();
        validateConfig();

        if (isDevProfile()) {
            picocli.getOutWriter().println(picocli.getColorMode().string(
                    "@|bold,red Running the server in development mode. DO NOT use this configuration in production.|@"));
        }
        if (shouldStart() && !Boolean.TRUE.equals(dryRunMixin.dryRun)) {
            picocli.start();
        }
    }

    protected void doBeforeRun() {

    }

    @Override
    public boolean isHelpAll() {
        return helpAllMixin != null ? helpAllMixin.allOptions : false;
    }

    abstract protected OptimizedMixin getOptimizedMixin();

    @Override
    public boolean isOptimized() {
        return Optional.ofNullable(getOptimizedMixin()).map(o -> o.optimized).orElse(false);
    }

    @Override
    public boolean shouldStart() {
        return true;
    }

    @Override
    public boolean usesPropertyMapperOptions() {
        return true;
    }

}
