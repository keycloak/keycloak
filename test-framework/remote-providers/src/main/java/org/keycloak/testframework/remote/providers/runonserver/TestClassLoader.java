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
        // If the test-class server cannot serve the class (403/404), keep the parent-loaded class. That covers
        // system-classpath libraries such as jboss-logging, while still reloading any permitted package
        // (including external consumers' packages configured via @InjectRunOnServer#permittedPackages).
        if (loadClass != null && loadClass.getClassLoader() != null && loadClass.getClassLoader().equals(ClassLoader.getSystemClassLoader())) {
            try {
                return findClass(name);
            } catch (ClassNotFoundException e) {
                // Not served by the test class server (403 or 404), for example Quarkus boot libraries: keep the parent's class.
                return loadClass;
            }
        } else {
            return loadClass;
        }
    }
}
