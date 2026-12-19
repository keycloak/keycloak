package org.keycloak.it.cli.dist;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A persistence unit as Hibernate ORM logs it at startup with the {@code HHH008541} message when the
 * {@code org.hibernate.orm.jpa} log category is at the debug level.
 *
 * @param managedClasses the names of the managed classes and packages
 * @param properties the properties, with the text {@code null} for a property whose value is not a string
 */
record PersistenceUnitInfo(Set<String> managedClasses, Map<String, String> properties) {

    private static final String MARKER = "HHH008541: PersistenceUnitInfo [";

    /**
     * The persistence units in the output, by name. The first message of a persistence unit wins.
     */
    static Map<String, PersistenceUnitInfo> parse(String output) {
        Map<String, PersistenceUnitInfo> units = new LinkedHashMap<>();
        List<String> lines = output.lines().toList();
        for (int i = 0; i < lines.size(); i++) {
            if (!lines.get(i).contains(MARKER)) {
                continue;
            }
            // the fields of the message follow on lines of their own, indented with a tab, and the entries of a list
            // field with two tabs
            Map<String, List<String>> fields = new LinkedHashMap<>();
            List<String> entries = null;
            for (int j = i + 1; j < lines.size() && lines.get(j).startsWith("\t"); j++) {
                String line = lines.get(j);
                if (line.startsWith("\t\t")) {
                    entries.add(line.substring(2));
                } else {
                    entries = new ArrayList<>();
                    fields.put(line.substring(1), entries);
                }
            }
            String name = fields.keySet().stream().filter(field -> field.startsWith("name: ")).findFirst()
                    .map(field -> field.substring("name: ".length())).orElseThrow(() -> new AssertionError("No name in " + fields.keySet()));
            Map<String, String> properties = new LinkedHashMap<>();
            for (String property : listEntries(fields, "Properties")) {
                int separator = property.indexOf(": ");
                properties.put(property.substring(0, separator), property.substring(separator + 2));
            }
            units.putIfAbsent(name, new PersistenceUnitInfo(new LinkedHashSet<>(listEntries(fields, "Managed classes names")), properties));
        }
        return units;
    }

    private static List<String> listEntries(Map<String, List<String>> fields, String field) {
        if (fields.containsKey(field + " []")) {
            return List.of();
        }
        List<String> entries = new ArrayList<>(fields.getOrDefault(field + " [", List.of()));
        if (!entries.isEmpty()) {
            // the list ends on the line of its last entry
            String last = entries.remove(entries.size() - 1);
            entries.add(last.substring(0, last.length() - 1));
        }
        return entries;
    }
}
