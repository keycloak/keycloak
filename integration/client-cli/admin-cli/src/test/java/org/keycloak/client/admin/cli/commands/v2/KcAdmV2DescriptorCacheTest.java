package org.keycloak.client.admin.cli.commands.v2;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

import org.keycloak.client.admin.cli.v2.KcAdmV2CommandDescriptor;
import org.keycloak.client.admin.cli.v2.KcAdmV2CommandDescriptor.CommandDescriptor;
import org.keycloak.client.admin.cli.v2.KcAdmV2CommandDescriptor.ResourceDescriptor;
import org.keycloak.client.admin.cli.v2.KcAdmV2DescriptorCache;
import org.keycloak.client.cli.config.FileConfigHandler;
import org.keycloak.client.cli.util.ConfigUtil;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.keycloak.client.admin.cli.v2.KcAdmV2DescriptorCache.DESCRIPTOR_PREFIX;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class KcAdmV2DescriptorCacheTest {

    private Path tempDir;
    private KcAdmV2DescriptorCache cache;

    @Before
    public void setUp() throws IOException {
        ConfigUtil.setHandler(null);
        FileConfigHandler.setConfigFile(null);
        tempDir = Files.createTempDirectory("kcadm-cache-test");
        cache = new KcAdmV2DescriptorCache(tempDir);
    }

    @After
    public void tearDown() throws IOException {
        if (tempDir != null && Files.exists(tempDir)) {
            deleteRecursively(tempDir);
        }
        ConfigUtil.setHandler(null);
        FileConfigHandler.setConfigFile(null);
    }

    @Test
    public void loadReturnsNullForUnknownServer() {
        assertNull(cache.loadForServer("http://unknown:8080"));
    }

    @Test
    public void saveAndLoadRoundTrip() {
        KcAdmV2CommandDescriptor descriptor = descriptorWithVersion("26.0.0");

        cache.save("http://localhost:8080", descriptor);

        KcAdmV2CommandDescriptor loaded = cache.loadForServer("http://localhost:8080");
        assertNotNull(loaded);
        assertEquals("26.0.0", loaded.getVersion());
        assertEquals(1, loaded.getResources().size());
        assertEquals("client", loaded.getResources().get(0).getName());
    }

    @Test
    public void twoServersWithSameVersionUseSeparateDescriptorFiles() {
        KcAdmV2CommandDescriptor descriptorA = descriptorWithVersion("26.0.0");
        KcAdmV2CommandDescriptor descriptorB = descriptorWithVersion("26.0.0");
        descriptorB.getResources().get(0).getCommands().get(0).setPath("/other/{realmName}/clients");

        cache.save("http://server-a:8080", descriptorA);
        cache.save("http://server-b:8080", descriptorB);

        assertEquals("servers of the same version must not share a descriptor file", 2, countDescriptorFiles());
        assertEquals("/admin/api/{realmName}/clients/{version}",
                cache.loadForServer("http://server-a:8080").getResources().get(0).getCommands().get(0).getPath());
        assertEquals("/other/{realmName}/clients",
                cache.loadForServer("http://server-b:8080").getResources().get(0).getCommands().get(0).getPath());
    }

    @Test
    public void differentVersionsCreateSeparateDescriptorFiles() {
        cache.save("http://server-a:8080", descriptorWithVersion("26.0.0"));
        cache.save("http://server-b:8080", descriptorWithVersion("27.0.0-SNAPSHOT"));

        assertEquals(2, countDescriptorFiles());

        assertEquals("26.0.0", cache.loadForServer("http://server-a:8080").getVersion());
        assertEquals("27.0.0-SNAPSHOT", cache.loadForServer("http://server-b:8080").getVersion());
    }

    @Test
    public void saveUpdatesVersionWhenServerUpgraded() {
        cache.save("http://localhost:8080", descriptorWithVersion("26.0.0"));
        assertEquals("26.0.0", cache.loadForServer("http://localhost:8080").getVersion());
        assertEquals(1, countDescriptorFiles());

        cache.save("http://localhost:8080", descriptorWithVersion("27.0.0"));
        assertEquals("27.0.0", cache.loadForServer("http://localhost:8080").getVersion());
        assertEquals("old descriptor file should be removed", 1, countDescriptorFiles());
    }

    @Test
    public void upgradingOneServerKeepsOtherServersDescriptor() {
        cache.save("http://server-a:8080", descriptorWithVersion("26.0.0"));
        cache.save("http://server-b:8080", descriptorWithVersion("26.0.0"));
        assertEquals(2, countDescriptorFiles());

        cache.save("http://server-a:8080", descriptorWithVersion("27.0.0"));
        assertEquals("server-a's old descriptor removed, server-b's kept", 2, countDescriptorFiles());
        assertEquals("27.0.0", cache.loadForServer("http://server-a:8080").getVersion());
        assertEquals("26.0.0", cache.loadForServer("http://server-b:8080").getVersion());
    }

    @Test
    public void descriptorIsNotLoadedForAnotherServer() {
        cache.save("http://server-a:8080", descriptorWithVersion("26.0.0"));

        assertNull(cache.loadForServer("http://server-b:8080"));
    }

    @Test
    public void versionIsSanitizedInFilename() {
        String maliciousVersion = "../../etc/passwd";

        cache.save("http://localhost:8080", descriptorWithVersion(maliciousVersion));

        try (var files = Files.list(tempDir)) {
            assertTrue("descriptor should be saved with sanitized filename inside the cache dir",
                    files.anyMatch(p -> p.getFileName().toString().startsWith(DESCRIPTOR_PREFIX + "______etc_passwd-")));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        assertNotNull(cache.loadForServer("http://localhost:8080"));
    }

    @Test
    public void loadReturnsNullWhenCacheDirDoesNotExist() throws IOException {
        deleteRecursively(tempDir);

        assertNull(cache.loadForServer("http://localhost:8080"));
    }

    @Test
    public void saveCreatesDirectoryIfNeeded() {
        Path nested = tempDir.resolve("sub").resolve("dir");
        KcAdmV2DescriptorCache nestedCache = new KcAdmV2DescriptorCache(nested);

        nestedCache.save("http://localhost:8080", descriptorWithVersion("26.0.0"));

        assertTrue(Files.isDirectory(nested));
        assertNotNull(nestedCache.loadForServer("http://localhost:8080"));
    }

    @Test
    public void descriptorFileNameIsVersionFollowedByServerHash() {
        cache.save("http://localhost:8080", descriptorWithVersion("26.0.0"));

        assertEquals(List.of(), descriptorFileNames().stream()
                .filter(n -> !n.matches(DESCRIPTOR_PREFIX + "26_0_0-[0-9a-f]{32}\\.json")).toList());
        assertEquals(1, countDescriptorFiles());
    }

    @Test
    public void upgradeBetweenVersionsThatSanitizeToTheSameNameKeepsLiveDescriptor() {
        cache.save("http://localhost:8080", descriptorWithVersion("26.0"));

        cache.save("http://localhost:8080", descriptorWithVersion("26_0"));

        KcAdmV2CommandDescriptor loaded = cache.loadForServer("http://localhost:8080");
        assertNotNull("the old version's cleanup must not delete the file the new version was just written to", loaded);
        assertEquals("26_0", loaded.getVersion());
        assertEquals(1, countDescriptorFiles());
    }

    @Test
    public void resavingTheSameVersionKeepsDescriptor() {
        cache.save("http://localhost:8080", descriptorWithVersion("26.0.0"));

        cache.save("http://localhost:8080", descriptorWithVersion("26.0.0"));

        assertNotNull(cache.loadForServer("http://localhost:8080"));
        assertEquals(1, countDescriptorFiles());
    }

    @Test
    public void serverUrlsDifferingOnlyByTrailingSlashDoNotDeleteEachOthersDescriptor() {
        cache.save("http://localhost:8080", descriptorWithVersion("26.0.0"));
        cache.save("http://localhost:8080/", descriptorWithVersion("26.0.0"));

        cache.save("http://localhost:8080", descriptorWithVersion("27.0.0"));

        assertEquals("27.0.0", cache.loadForServer("http://localhost:8080").getVersion());
        assertEquals("26.0.0", cache.loadForServer("http://localhost:8080/").getVersion());
    }

    @Test
    public void upgradingOneServerKeepsOtherServerOnTheOldVersionLoadable() {
        cache.save("http://server-a:8080", descriptorWithVersion("26.0.0"));
        cache.save("http://server-b:8080", descriptorWithVersion("26.0.0"));

        cache.save("http://server-a:8080", descriptorWithVersion("27.0.0"));
        cache.save("http://server-a:8080", descriptorWithVersion("28.0.0"));

        assertEquals("26.0.0", cache.loadForServer("http://server-b:8080").getVersion());
        assertEquals("28.0.0", cache.loadForServer("http://server-a:8080").getVersion());
        assertEquals(2, countDescriptorFiles());
    }

    @Test
    public void descriptorWrittenByPreviousReleaseIsTreatedAsCacheMiss() throws IOException {
        // Before descriptors were keyed by server, the file was named after the version only.
        Files.writeString(tempDir.resolve(KcAdmV2DescriptorCache.REGISTRY_FILENAME),
                "{\"servers\":{\"http://localhost:8080\":{\"version\":\"26.0.0\"}}}");
        Files.writeString(tempDir.resolve(DESCRIPTOR_PREFIX + "26_0_0.json"), "{\"version\":\"26.0.0\",\"resources\":[]}");

        assertNull(cache.loadForServer("http://localhost:8080"));
    }

    @Test
    public void registryFromPreviousReleaseAcceptsNewSave() throws IOException {
        Files.writeString(tempDir.resolve(KcAdmV2DescriptorCache.REGISTRY_FILENAME),
                "{\"servers\":{\"http://localhost:8080\":{\"version\":\"26.0.0\"}}}");

        cache.save("http://localhost:8080", descriptorWithVersion("27.0.0"));

        assertEquals("27.0.0", cache.loadForServer("http://localhost:8080").getVersion());
    }

    @Test
    public void corruptRegistryIsTreatedAsEmptyAndRecoveredBySave() throws IOException {
        Files.writeString(tempDir.resolve(KcAdmV2DescriptorCache.REGISTRY_FILENAME), "{not json");

        assertNull(cache.loadForServer("http://localhost:8080"));

        cache.save("http://localhost:8080", descriptorWithVersion("26.0.0"));
        assertEquals("26.0.0", cache.loadForServer("http://localhost:8080").getVersion());
    }

    @Test
    public void corruptDescriptorFileIsTreatedAsCacheMiss() throws IOException {
        cache.save("http://localhost:8080", descriptorWithVersion("26.0.0"));
        Files.writeString(tempDir.resolve(descriptorFileNames().get(0)), "{not json");

        assertNull(cache.loadForServer("http://localhost:8080"));
    }

    @Test
    public void blankVersionIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> cache.save("http://localhost:8080", descriptorWithVersion(" ")));
    }

    private KcAdmV2CommandDescriptor descriptorWithVersion(String version) {
        CommandDescriptor cmd = new CommandDescriptor();
        cmd.setName("list");
        cmd.setResourceName("client");
        cmd.setHttpMethod("GET");
        cmd.setPath("/admin/api/{realmName}/clients/{version}");
        cmd.setDescription("List clients");
        cmd.setOptions(List.of());

        ResourceDescriptor resource = new ResourceDescriptor();
        resource.setName("client");
        resource.setCommands(List.of(cmd));

        KcAdmV2CommandDescriptor descriptor = new KcAdmV2CommandDescriptor();
        descriptor.setVersion(version);
        descriptor.setResources(List.of(resource));
        return descriptor;
    }

    private List<String> descriptorFileNames() {
        try (var files = Files.list(tempDir)) {
            return files.map(p -> p.getFileName().toString())
                    .filter(n -> n.startsWith(DESCRIPTOR_PREFIX))
                    .toList();
        } catch (IOException e) {
            throw new RuntimeException("Failed to list descriptor files", e);
        }
    }

    private long countDescriptorFiles() {
        try (var files = Files.list(tempDir)) {
            return files
                    .filter(p -> p.getFileName().toString().startsWith(DESCRIPTOR_PREFIX))
                    .count();
        } catch (IOException e) {
            throw new RuntimeException("Failed to list descriptor files", e);
        }
    }

    private static void deleteRecursively(Path dir) throws IOException {
        try (var paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try { Files.delete(p); } catch (IOException ignored) {}
                    });
        }
    }

}
