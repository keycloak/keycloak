package org.keycloak.services.error;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.Path;

import org.keycloak.admin.api.AdminRootV2;

/**
 * Computes the HTTP methods supported by a path of the Admin API v2 from the JAX-RS annotations of its resource
 * interfaces.
 * <p>
 * RESTEasy does not provide the allowed methods when it rejects a request with 405, but RFC 9110 §15.5.6 requires them
 * in the {@code Allow} header.
 */
final class AllowedMethods {

    private static final Pattern TEMPLATE_VARIABLE = Pattern.compile("\\{\\s*[^/{}:]+\\s*(?::\\s*([^{}]*(?:\\{[^{}]*}[^{}]*)*))?}");

    private AllowedMethods() {
    }

    /**
     * @param requestPath the request path relative to the root of the server, with or without a leading slash
     * @return the methods supported by the path, empty if the path is unknown
     */
    static Set<String> forPath(String requestPath) {
        Set<String> methods = new TreeSet<>();
        if (requestPath != null) {
            String rootPath = trimSlashes(AdminRootV2.class.getAnnotation(Path.class).value());
            String path = trimSlashes(requestPath);
            if (path.equals(rootPath) || path.startsWith(rootPath + "/")) {
                path = trimSlashes(path.substring(rootPath.length()));
            }
            collect(AdminRootV2.class, path, methods);
        }
        if (methods.contains(HttpMethod.GET)) {
            // the router answers HEAD for every resource that supports GET
            methods.add(HttpMethod.HEAD);
        }
        return methods;
    }

    private static void collect(Class<?> type, String path, Set<String> methods) {
        for (Method method : type.getMethods()) {
            Path pathAnnotation = method.getAnnotation(Path.class);
            String httpMethod = httpMethod(method);
            if (httpMethod == null && pathAnnotation == null) {
                continue;
            }
            String template = pathAnnotation == null ? "" : trimSlashes(pathAnnotation.value());
            if (httpMethod != null) {
                if (path.matches(toRegex(template))) {
                    methods.add(httpMethod);
                }
            } else {
                // a sub-resource locator: continue with the remaining path in the returned type
                Matcher matcher = Pattern.compile("(?:" + toRegex(template) + ")(?:/(?<rest>.*))?").matcher(path);
                if (matcher.matches()) {
                    String rest = matcher.group("rest");
                    collect(method.getReturnType(), rest == null ? "" : rest, methods);
                }
            }
        }
    }

    private static String httpMethod(Method method) {
        for (Annotation annotation : method.getAnnotations()) {
            HttpMethod httpMethod = annotation.annotationType().getAnnotation(HttpMethod.class);
            if (httpMethod != null) {
                return httpMethod.value();
            }
        }
        return null;
    }

    private static String toRegex(String template) {
        StringBuilder regex = new StringBuilder();
        Matcher matcher = TEMPLATE_VARIABLE.matcher(template);
        int last = 0;
        while (matcher.find()) {
            regex.append(Pattern.quote(template.substring(last, matcher.start())));
            String variableRegex = matcher.group(1);
            regex.append(variableRegex == null ? "[^/]+" : "(?:" + variableRegex.trim() + ")");
            last = matcher.end();
        }
        regex.append(Pattern.quote(template.substring(last)));
        return regex.toString();
    }

    private static String trimSlashes(String path) {
        int start = 0;
        int end = path.length();
        while (start < end && path.charAt(start) == '/') {
            start++;
        }
        while (end > start && path.charAt(end - 1) == '/') {
            end--;
        }
        return path.substring(start, end);
    }
}
