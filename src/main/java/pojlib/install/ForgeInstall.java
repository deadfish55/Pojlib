package pojlib.install;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.StringReader;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import pojlib.util.Logger;

/**
 * Shared state and helpers for a Forge installation. Everything here is plain
 * Java so it can be tested on a normal JVM as well.
 */
public class ForgeInstall {
    public static final String STATUS_FILE = ".forge-install-status";
    public static final String LOCK_FILE = ".forge-install.lock";
    private static final String PROFILE_NAME = "forge";

    public static File getStatusFile(File root) {
        return new File(root, STATUS_FILE);
    }

    public static File getLockFile(File root) {
        return new File(root, LOCK_FILE);
    }

    public static File getVersionJson(File root, String forgeId) {
        return new File(root, "versions/" + forgeId + "/" + forgeId + ".json");
    }

    /**
     * Prepares the files the Forge installer expects in the game directory:
     * a launcher profile and the vanilla client jar under its vanilla name.
     */
    public static void prepareInstallFiles(File root, String vanillaVersion) throws IOException {
        File profiles = new File(root, "launcher_profiles.json");
        File profilesMs = new File(root, "launcher_profiles_microsoft_store.json");
        if (!profiles.exists() && !profilesMs.exists()) {
            writeString(profiles, "{\"profiles\":{}}");
        }

        File clientJar = new File(root, "versions/" + vanillaVersion + "/client.jar");
        File vanillaJar = new File(root, "versions/" + vanillaVersion + "/" + vanillaVersion + ".jar");
        if (clientJar.exists() && !vanillaJar.exists()) {
            File parent = vanillaJar.getParentFile();
            if (parent != null) parent.mkdirs();
            Files.copy(clientJar.toPath(), vanillaJar.toPath());
        }
    }

    public static void clearInstallState(File root) {
        getStatusFile(root).delete();
        getLockFile(root).delete();
    }

    public static void writeStatus(File statusFile, String status) {
        try {
            writeString(statusFile, status);
        } catch (IOException ignored) {
        }
    }

    /**
     * The installer injects the Forge profile into the launcher profiles as its
     * last step. That entry is our proof that the installation finished.
     */
    public static boolean isProfileInstalled(File root, String forgeId) {
        String[] profileFiles = {"launcher_profiles.json", "launcher_profiles_microsoft_store.json"};
        for (String name : profileFiles) {
            JsonObject json = readJson(new File(root, name));
            if (json == null) continue;
            try {
                JsonObject profiles = json.getAsJsonObject("profiles");
                if (profiles == null) continue;
                JsonObject profile = profiles.getAsJsonObject(PROFILE_NAME);
                if (profile == null) continue;
                if (profile.has("lastVersionId") && forgeId.equals(profile.get("lastVersionId").getAsString())) {
                    return true;
                }
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    public static boolean isInstalled(File root, String forgeId) {
        return getVersionJson(root, forgeId).exists() && isProfileInstalled(root, forgeId);
    }

    public static boolean isLockFree(File lockFile) {
        try (RandomAccessFile raf = new RandomAccessFile(lockFile, "rw");
             FileChannel channel = raf.getChannel();
             FileLock lock = channel.tryLock()) {
            return lock != null;
        } catch (OverlappingFileLockException e) {
            return false;
        } catch (IOException e) {
            return !lockFile.exists();
        }
    }

    /**
     * Waits until the Forge installer service has finished.
     * The service holds a file lock while it runs; the OS releases that lock
     * when the installer JVM exits, even when it calls System.exit().
     */
    public static boolean awaitInstalled(File root, String forgeId, long timeoutMs) throws InterruptedException {
        File statusFile = getStatusFile(root);
        File lockFile = getLockFile(root);
        long start = System.currentTimeMillis();
        long deadline = start + timeoutMs;
        long startDeadline = start + 60_000L;

        while (System.currentTimeMillis() < deadline) {
            if (isInstalled(root, forgeId)) return true;

            if (statusFile.exists()) {
                String status = readString(statusFile);
                if (status != null && status.startsWith("FAILED")) return false;
                if (status != null && status.startsWith("STARTED") && isLockFree(lockFile)) {
                    // The installer process is gone, so check the result once more
                    return isInstalled(root, forgeId);
                }
            } else if (System.currentTimeMillis() > startDeadline) {
                Logger.getInstance().appendToLog("Forge installer service did not start.");
                return false;
            }
            Thread.sleep(500);
        }
        return isInstalled(root, forgeId);
    }

    /** Replaces the placeholders Forge uses in its JVM and game arguments. */
    public static String substitute(String argument, File root, String forgeId) {
        String libraryDirectory = new File(root, "libraries").getAbsolutePath();
        return argument
                .replace("${library_directory}", libraryDirectory)
                .replace("${classpath_separator}", File.pathSeparator)
                .replace("${version_name}", forgeId)
                .replace("${launcher_name}", "pojlib")
                .replace("${launcher_version}", "1");
    }

    public static String[] resolveJvmArgs(VersionInfo versionInfo, File root, String forgeId) {
        List<String> args = new ArrayList<>();
        if (versionInfo.arguments != null && versionInfo.arguments.jvm != null) {
            for (Object argument : versionInfo.arguments.jvm) {
                if (argument instanceof String) args.add(substitute((String) argument, root, forgeId));
            }
        }
        return args.toArray(new String[0]);
    }

    public static String[] resolveGameArgs(VersionInfo versionInfo, File root, String forgeId) {
        List<String> args = new ArrayList<>();
        if (versionInfo.arguments != null && versionInfo.arguments.game != null) {
            for (Object argument : versionInfo.arguments.game) {
                if (argument instanceof String) args.add(substitute((String) argument, root, forgeId));
            }
        }
        return args.toArray(new String[0]);
    }

    /**
     * Forge >= 1.17 opens its own early window (fmlearlydisplay) before the game
     * starts. That window needs a desktop GL context, so disable it on Android.
     */
    public static void prepareGameDir(File gameDir) {
        File configDir = new File(gameDir, "config");
        configDir.mkdirs();
        File fmlConfig = new File(configDir, "fml.toml");
        String content = fmlConfig.exists() ? readString(fmlConfig) : null;
        if (content == null || content.isEmpty()) {
            writeQuietly(fmlConfig, "earlyWindowControl = false\nsplashscreen = false\n");
            return;
        }

        String updated = content;
        if (updated.contains("earlyWindowControl = true")) {
            updated = updated.replace("earlyWindowControl = true", "earlyWindowControl = false");
        } else if (!updated.contains("earlyWindowControl")) {
            updated = updated + "\nearlyWindowControl = false\n";
        }
        if (updated.contains("splashscreen = true")) {
            updated = updated.replace("splashscreen = true", "splashscreen = false");
        }
        if (!updated.equals(content)) writeQuietly(fmlConfig, updated);
    }

    private static JsonObject readJson(File file) {
        String content = readString(file);
        if (content == null) return null;
        try {
            return JsonParser.parseReader(new StringReader(content)).getAsJsonObject();
        } catch (Exception e) {
            return null;
        }
    }

    private static String readString(File file) {
        try {
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    private static void writeQuietly(File file, String content) {
        try {
            writeString(file, content);
        } catch (IOException ignored) {
        }
    }

    private static void writeString(File file, String content) throws IOException {
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }
}
