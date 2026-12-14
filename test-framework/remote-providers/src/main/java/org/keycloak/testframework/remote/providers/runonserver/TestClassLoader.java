package org.keycloak.testframework.remote.providers.runonserver;

import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;

public class TestClassLoader extends URLClassLoader {

    public static final String DEFAULT_TEST_CLASS_URL = "http://localhost:8500/test-classes/";

    public TestClassLoader() throws MalformedURLException {
        this(DEFAULT_TEST_CLASS_URL);
    }

    public TestClassLoader(String testClassUrl) throws MalformedURLException {
        super(new URL[] { new URL(testClassUrl)}, TestClassLoader.class.getClassLoader());
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        Class<?> loadClass = super.loadClass(name, resolve);

        // When running in embedded mode all classes available on the test side are available in the system classloader.
        // However, these will also load classes from the system classloader instead of the Quarkus classloader. To
        // prevent this we are detecting if a class was loaded by the system classloader, and if it was we're forcing
        // it to load the class from the remote test class provider.
        //
        // Only redirect classes that the test-class server may serve. Library classes that happen to sit on the
        // system classpath in distribution/Docker (e.g. org.jboss.logging.Logger) must stay on the parent loader;
        // findClass would 403/404 them and break RunOnServer when a test class static-initializes such a dependency.
        if (loadClass != null && loadClass.getClassLoader() != null && loadClass.getClassLoader().equals(ClassLoader.getSystemClassLoader())
                && isTestClasspathClass(name)) {
            return findClass(name);
        } else {
            return loadClass;
        }
    }

    private static boolean isTestClasspathClass(String name) {
        return name.startsWith("org.keycloak.tests")
                || name.startsWith("org.keycloak.testsuite")
                || name.startsWith("org.keycloak.testframework")
                || name.startsWith("org.keycloak.test.")
                || name.startsWith("org.junit.")
                || name.startsWith("org.opentest4j.")
                || name.startsWith("org.hamcrest.")
                || name.startsWith("org.awaitility.");
    }
}
