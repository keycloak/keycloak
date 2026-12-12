package org.keycloak.testframework.server;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.KeycloakBuilder;
import org.keycloak.common.Version;
import org.keycloak.it.utils.Maven;
import org.keycloak.quarkus.runtime.Environment;
import org.keycloak.representations.info.ServerInfoRepresentation;
import org.keycloak.testframework.util.FileUtils;
import org.keycloak.testframework.util.ProcessUtils;
import org.keycloak.testframework.util.TmpDir;

import io.quarkus.fs.util.ZipUtils;
import org.jboss.logging.Logger;

public class DistributionKeycloakServer implements KeycloakServer {

    private static final Logger log = Logger.getLogger(DistributionKeycloakServer.class);

    private static final File INSTALL_DIR = Path.of(TmpDir.resolveTmpDir().getAbsolutePath(), "kc-test-framework", "keycloak").toFile();
    private static final String CMD = "kc" + (Environment.isWindows() ? ".bat" : ".sh");

    private File keycloakHomeDir;
    private Process keycloakProcess;

    private final boolean debug;
    private final boolean reuse;
    private final long startTimeout;
    private final StringBuilder errorOutput = new StringBuilder();
    private Thread stderrDrainer;
    private boolean tlsEnabled = false;

    public DistributionKeycloakServer(boolean debug, boolean reuse, long startTimeout) {
        this.debug = debug;
        this.reuse = reuse;
        this.startTimeout = startTimeout;
    }

    @Override
    public void start(KeycloakServerConfigBuilder keycloakServerConfigBuilder, boolean tlsEnabled) {
        this.tlsEnabled = tlsEnabled;

        List<String> args = keycloakServerConfigBuilder.toArgs();

        try {
            boolean installationCreated = createInstallation();
            if (!reuse) {
                killPreviousProcess();
            }

            ProviderDeployer providerDeployer = new ProviderDeployer(log, keycloakHomeDir, keycloakServerConfigBuilder.toDependencies(), KeycloakServer.getDependencyHotDeployEnabled());

            if (!installationCreated && reuse && ping()) {
                checkRunning();

                File startupArgsFile = getServerArgsFile();
                String startedWithArgs = startupArgsFile.isFile() ? FileUtils.readStringFromFile(startupArgsFile) : null;
                String requestedArgs = String.join(" ", args);

                boolean dependenciesChanged = providerDeployer.updateDependencies();
                if (requestedArgs.equals(startedWithArgs) && !dependenciesChanged) {
                    log.trace("Re-using already running Keycloak");
                    return;
                } else {
                    if (killPreviousProcess()) {
                        log.trace("Killed existing Keycloak");
                    } else {
                        throw new RuntimeException("Running Keycloak not started with required arguments or providers, and could not kill the current process");
                    }
                }
            } else {
                providerDeployer.updateDependencies();
            }

            OutputHandler outputHandler = startKeycloak(args);

            try {
                waitForStart(outputHandler);
                ReadinessProbe.waitUntilReady(this, startTimeout);
            } catch (Exception e) {
                // Must run before the process is killed, as it inspects the still running server
                log.error(StartupDiagnostics.collect(keycloakProcess, outputHandler.output(), getErrorOutput()));
                ProcessUtils.killRunningProcess(keycloakProcess);
                throw e;
            } finally {
                outputHandler.stopRecording();
                stderrDrainer.interrupt();
            }

            if (!Environment.isWindows()) {
                FileUtils.writeToFile(getPidFile(), ProcessUtils.getKeycloakPid(keycloakProcess));
            }
            FileUtils.writeToFile(getServerArgsFile(), String.join(" ", args));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private void checkRunning() {
        if (!Environment.isWindows()) {
            ProcessBuilder pb = new ProcessBuilder("fuser", "-n", "tcp", tlsEnabled ? "8443" : "8080");
            try {
                Process process = pb.start();
                process.waitFor(1, TimeUnit.SECONDS);
                String pid = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                String expectedPid = FileUtils.readStringFromFile(getPidFile());
                if (!pid.equals(expectedPid)) {
                    throw new RuntimeException("Process running on port is not a managed Keycloak server");
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        } else {
            ServerInfoRepresentation serverInfo;
            try {
                serverInfo = getServerInfo();
            } catch (Throwable t) {
                throw new RuntimeException("Non-managed Keycloak server or other process running on " + getBaseUrl());
            }
            File userDir = new File(serverInfo.getSystemInfo().getUserDir()).getParentFile();
            if (!userDir.equals(keycloakHomeDir)) {
                throw new RuntimeException("Non-managed Keycloak server running from " + userDir);
            }
        }
    }

    private DistributionKeycloakServer.OutputHandler startKeycloak(List<String> args) {
        log.trace("Starting Keycloak");
        List<String> cmd = new LinkedList<>();
        if (Environment.isWindows()) {
            cmd.add(keycloakHomeDir.toPath().resolve("bin").resolve(CMD).toString());
            args.stream().map(DistributionKeycloakServer::quoteWindowsBatchArgument).forEach(cmd::add);
        } else {
            cmd.add("./" + CMD);
            cmd.addAll(args);
        }

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(new File(keycloakHomeDir, "bin"));
        // The output handler requires ECS JSON records, so don't allow overriding these from the environment
        pb.environment().put("KC_LOG_CONSOLE_OUTPUT", "json");
        pb.environment().put("KC_LOG_CONSOLE_JSON_FORMAT", "ecs");

        if (debug) {
            pb.environment().put("DEBUG", "true");
        }

        OutputHandler outputHandler;
        try {
            keycloakProcess = pb.start();

            errorOutput.setLength(0);
            // Uses ready()+read() polling instead of blocking readLine() because
            // blocking readBytes() on process pipes is not interruptible via Thread.interrupt()
            stderrDrainer = new Thread(() -> {
                try (InputStreamReader isr = new InputStreamReader(keycloakProcess.getErrorStream(), StandardCharsets.UTF_8)) {
                    char[] buf = new char[1024];
                    while (!Thread.currentThread().isInterrupted()) {
                        if (isr.ready()) {
                            int n = isr.read(buf);
                            if (n < 0) break;
                            errorOutput.append(buf, 0, n);
                        } else {
                            Thread.sleep(100);
                        }
                    }
                } catch (InterruptedException e) {
                    // Interrupted after startup
                } catch (IOException e) {
                    // Ignored
                }
            });
            stderrDrainer.start();

            outputHandler = new OutputHandler(keycloakProcess);
            new Thread(outputHandler).start();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        return outputHandler;
    }

    // cmd.exe splits unquoted batch file arguments on commas, which breaks list values such as --features=a,b.
    // kc.bat passes the quoted argument on to java, which removes the quotes again.
    static String quoteWindowsBatchArgument(String argument) {
        return argument.indexOf(',') >= 0 ? '"' + argument + '"' : argument;
    }

    @Override
    public void stop() {
        if (!reuse) {
            ProcessUtils.killRunningProcess(keycloakProcess);

            File pidFile = getPidFile();
            if (pidFile.exists()) {
                FileUtils.delete(pidFile);
            }
        }
    }

    private boolean killPreviousProcess() {
        if (!Environment.isWindows()) {
            File pidFile = getPidFile();
            if (pidFile.exists()) {
                try {
                    String previousPid = FileUtils.readStringFromFile(pidFile);
                    if (ProcessUtils.killProcess(previousPid)) {
                        log.trace("Killed running managed Keycloak: " + previousPid);
                        FileUtils.delete(pidFile);
                        return true;
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }
        }
        return false;
    }

    @Override
    public String getBaseUrl() {
        if (tlsEnabled) {
            return "https://localhost:8443";
        } else {
            return "http://localhost:8080";
        }
    }

    @Override
    public String getManagementBaseUrl() {
        if (tlsEnabled) {
            return "https://localhost:9000";
        } else {
            return "http://localhost:9000";
        }
    }

    private boolean createInstallation() throws IOException {
        File dist = resolveKeycloakDist();

        if (INSTALL_DIR.isDirectory()) {
            File[] f = INSTALL_DIR.listFiles();
            if (f != null && f.length == 1) {
                long fromZipLastModified = FileUtils.readLongFromFile(getZipLastModifiedFile(f[0]));
                if (fromZipLastModified != dist.lastModified()) {
                    log.trace("Deleting installation from a previous distribution");
                    FileUtils.delete(INSTALL_DIR);
                } else {
                    log.trace("Re-using previous installation");
                    keycloakHomeDir = f[0];
                    return false;
                }
            }
        }

        if (INSTALL_DIR.isDirectory()) {
            FileUtils.delete(INSTALL_DIR);
        }
        if (!INSTALL_DIR.mkdirs()) {
            throw new IOException("Failed to create directory " + INSTALL_DIR);
        }

        ZipUtils.unzip(dist.toPath(), INSTALL_DIR.toPath());

        File[] files = INSTALL_DIR.listFiles();
        if (files == null || files.length != 1) {
            throw new RuntimeException("Expected " + INSTALL_DIR.getAbsolutePath() + " to contain a single directory");
        }
        keycloakHomeDir = files[0];

        if (!Path.of(keycloakHomeDir.getPath(), "bin", CMD).toFile().setExecutable(true)) {
            throw new RuntimeException("Failed to make startup script executable");
        }

        FileUtils.writeToFile(getZipLastModifiedFile(keycloakHomeDir), dist.lastModified());
        return true;
    }

    private boolean ping() {
        try {
            HttpURLConnection urlConnection = (HttpURLConnection) new URL(getBaseUrl()).openConnection();
            urlConnection.setConnectTimeout(1000);
            urlConnection.setReadTimeout(1000);
            if(urlConnection instanceof HttpsURLConnection httpsURLConnection) {
                SSLContext sslContext = SSLContext.getInstance("TLS");
                sslContext.init(null, new TrustManager[] { new NullTrustManager() }, new SecureRandom());
                SSLSocketFactory socketFactory = sslContext.getSocketFactory();
                httpsURLConnection.setSSLSocketFactory(socketFactory);
            }
            urlConnection.connect();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void waitForStart(OutputHandler outputHandler) {
        boolean processAlive = outputHandler.waitForStarted();
        if (!processAlive) {
            throw new RuntimeException("Keycloak process exited during startup: " + getErrorOutput());
        }
    }

    private String getErrorOutput() {
        return errorOutput.toString();
    }

    private File getZipLastModifiedFile(File dir) {
        return new File(dir, "zip-last-modified");
    }

    private File getPidFile() {
        return new File(keycloakHomeDir, "pid");
    }

    private File getServerArgsFile() {
        return new File(keycloakHomeDir, "startup-args");
    }

    private ServerInfoRepresentation getServerInfo() {
        KeycloakBuilder kcb = KeycloakBuilder.builder()
                .serverUrl(getBaseUrl())
                .realm("master")
                .clientId("temp-admin")
                .clientSecret("mysecret")
                .grantType("client_credentials");

        Keycloak kc = kcb.build();
        ServerInfoRepresentation info = kc.serverInfo().getInfo();
        kc.close();
        return info;
    }

    private static File resolveKeycloakDist() {
        Path p = Path.of(System.getProperty("user.dir"));
        String dist = "quarkus/dist/target/" + "keycloak-" + Version.VERSION + ".zip";
        while (p.resolve("pom.xml").toFile().isFile()) {
            File zip = p.resolve(dist).toFile();
            if (zip.isFile()) {
                return zip;
            }
            p = p.getParent();
        }

        return Maven.resolveArtifact("org.keycloak", "keycloak-quarkus-dist").toFile();
    }

    private class OutputHandler implements Runnable {

        private static final String LOGGER_NAME = "managed.keycloak";
        private static final Logger LOGGER = Logger.getLogger(LOGGER_NAME);

        private boolean startedInPrinted = false;
        private final Process process;

        private CountDownLatch startupLatch = new CountDownLatch(1);

        // Raw lines regardless of the configured log level, to be reported if the startup fails
        private final List<String> output = new ArrayList<>();
        private boolean recording = true;

        private OutputHandler(Process process) {
            this.process = process;
        }

        @Override
        public void run() {
            InputStream is = process.getInputStream();
            BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
            try {
                for (String line = br.readLine(); line != null; line = br.readLine()) {
                    remember(line);
                    logLine(line);
                }
            } catch (IOException e) {
                // Ignored
            } finally {
                if (startupLatch.getCount() != 0) {
                    startupLatch.countDown();
                }
            }
        }

        private void remember(String line) {
            synchronized (output) {
                if (recording) {
                    output.add(line);
                }
            }
        }

        // Only the startup output is of interest, don't keep growing for the lifetime of the server
        void stopRecording() {
            synchronized (output) {
                recording = false;
                output.clear();
            }
        }

        List<String> output() {
            synchronized (output) {
                return List.copyOf(output);
            }
        }

        private void detectStartup(String text) {
            if (!startedInPrinted && text.matches(".*Keycloak.* started in.*")) {
                startupLatch.countDown();
            }
        }

        private void logLine(String line) {
            Optional<EcsLogRecord> record = line.startsWith("{") ? EcsLogRecord.parse(line) : Optional.empty();
            if (record.isEmpty()) {
                // Output that is not an ECS log record is forwarded unchanged
                detectStartup(line);
                LOGGER.info(line);
                return;
            }

            detectStartup(record.get().message());
            // Nested under the managed logger to keep its configured level, while preserving the original logger name
            Logger.getLogger(LOGGER_NAME + "." + record.get().loggerName()).log(record.get().level(), record.get().fullMessage());
        }

        public boolean waitForStarted() {
            try {
                startupLatch.await(startTimeout, TimeUnit.SECONDS);
                return process.isAlive();
            } catch (InterruptedException e) {
                return false;
            }
        }

    }

    private static class NullTrustManager implements X509TrustManager {

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

}
