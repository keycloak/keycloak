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

import org.keycloak.config.OptionCategory;
import org.keycloak.exportimport.ExportImportConfig;

import picocli.CommandLine.Command;

import static org.keycloak.exportimport.ExportImportConfig.ACTION_IMPORT;

@Command(name = Import.NAME,
        header = "Import data from a directory or a file.",
        description = "%nImport data from a directory or a file.")
public final class Import extends AbstractNonServerCommand {

    public static final String NAME = "import";

    @Override
    @SuppressWarnings("required.method.not.called")
    protected void doBeforeRun() {
        if (System.getProperty(ExportImportConfig.REPLACE_PLACEHOLDERS) == null) {
            ExportImportConfig.setReplacePlaceholders(true);
        }
        ExportImportConfig.setAction(ACTION_IMPORT);
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public boolean isHiddenCategory(OptionCategory category) {
        if (category == OptionCategory.IMPORT) {
            return false;
        }
        return super.isHiddenCategory(category);
    }

}
