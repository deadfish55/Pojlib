package pojlib.install;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;

import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import pojlib.APIHandler;
import pojlib.util.Constants;
import pojlib.util.FileUtil;
import pojlib.util.Logger;
import pojlib.util.download.DownloadUtils;

/**
 * Minecraft Forge metadata and installer helpers.
 *
 * Forge does not publish a ready-made launcher profile like Fabric or Quilt do.
 * Its installer jar embeds the profile (version.json), downloads the Forge
 * libraries and runs its own processors to patch the vanilla client jar.
 * We run the official installer CLI (--installClient), which works headless.
 */
public class ForgeMeta {

    public static class Promotions {
        @SerializedName("promos")
        public Map<String, String> promos;
    }

    private static final Pattern MAVEN_VERSION_PATTERN = Pattern.compile("<version>([^<]+)</version>");

    /**
     * @return the recommended (or latest) Forge version for a Minecraft version, or null if none exists
     */
    public static String getLatestVersion(String minecraftVersion) {
        if (minecraftVersion == null) return null;

        Promotions promotions = getPromotions();
        if (promotions != null && promotions.promos != null) {
            String version = promotions.promos.get(minecraftVersion + "-recommended");
            if (version == null) version = promotions.promos.get(minecraftVersion + "-latest");
            if (version != null) return version;
        }

        String[] versions = getAllVersions(minecraftVersion);
        return versions.length > 0 ? versions[0] : null;
    }

    public static Promotions getPromotions() {
        String raw = APIHandler.getRaw(Constants.FORGE_PROMOTIONS_URL);
        if (raw == null || raw.isEmpty()) return null;
        try {
            return new Gson().fromJson(raw, Promotions.class);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Lists every Forge version for a Minecraft version, newest first.
     * The versions are read from the Forge Maven metadata, e.g. "47.4.32".
     */
    public static String[] getAllVersions(String minecraftVersion) {
        if (minecraftVersion == null) return new String[0];
        String xml = APIHandler.getRaw(Constants.FORGE_MAVEN_METADATA_URL);
        if (xml == null) return new String[0];

        String prefix = minecraftVersion + "-";
        LinkedHashSet<String> versions = new LinkedHashSet<>();
        Matcher matcher = MAVEN_VERSION_PATTERN.matcher(xml);
        while (matcher.find()) {
            String fullVersion = matcher.group(1).trim();
            if (!fullVersion.startsWith(prefix)) continue;
            String forgeVersion = fullVersion.substring(prefix.length());
            if (forgeVersion.isEmpty() || !Character.isDigit(forgeVersion.charAt(0))) continue;
            versions.add(forgeVersion);
        }

        List<String> sorted = new ArrayList<>(versions);
        Collections.sort(sorted, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                return compareForgeVersions(b, a); // newest first
            }
        });
        return sorted.toArray(new String[0]);
    }

    private static int compareForgeVersions(String a, String b) {
        String[] partsA = a.split("\\.");
        String[] partsB = b.split("\\.");
        int length = Math.max(partsA.length, partsB.length);
        for (int i = 0; i < length; i++) {
            int numberA = i < partsA.length ? leadingNumber(partsA[i]) : 0;
            int numberB = i < partsB.length ? leadingNumber(partsB[i]) : 0;
            if (numberA != numberB) return Integer.compare(numberA, numberB);
        }
        return a.compareTo(b);
    }

    private static int leadingNumber(String value) {
        int end = 0;
        while (end < value.length() && Character.isDigit(value.charAt(end))) end++;
        if (end == 0) return 0;
        try {
            return Integer.parseInt(value.substring(0, end));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * @param minecraftVersion e.g. "1.20.1"
     * @param forgeVersion e.g. "47.4.32"
     * @return the Maven version, e.g. "1.20.1-47.4.32"
     */
    public static String getFullVersion(String minecraftVersion, String forgeVersion) {
        return minecraftVersion + "-" + forgeVersion;
    }

    /**
     * @return the Forge version id used by the version json, e.g. "1.20.1-forge-47.4.32"
     */
    public static String getForgeId(String minecraftVersion, String forgeVersion) {
        return minecraftVersion + "-forge-" + forgeVersion;
    }

    public static File getInstallerFile(String forgeId) {
        return new File(Constants.USER_HOME, "cache/forge/forge-" + forgeId.replace("-forge-", "-") + "-installer.jar");
    }

    public static String getInstallerUrl(String forgeId) {
        String fullVersion = forgeId.replace("-forge-", "-");
        return Constants.FORGE_MAVEN_URL + "/net/minecraftforge/forge/" + fullVersion + "/forge-" + fullVersion + "-installer.jar";
    }

    /**
     * Downloads (if needed) the Forge installer jar and reads the launcher profile
     * (version.json) embedded in it. The installer service reuses the same jar later.
     *
     * @return the Forge profile, or null if it could not be read
     */
    public static VersionInfo getVersionInfo(String minecraftVersion, String forgeVersion) {
        if (minecraftVersion == null || forgeVersion == null) return null;
        String forgeId = getForgeId(minecraftVersion, forgeVersion);
        File installerFile = getInstallerFile(forgeId);

        try {
            if (!installerFile.exists() || installerFile.length() == 0) {
                Logger.getInstance().appendToLog("Downloading Forge installer: " + forgeId);
                DownloadUtils.downloadFile(getInstallerUrl(forgeId), installerFile);
            }

            try (ZipFile zip = new ZipFile(installerFile)) {
                ZipEntry entry = zip.getEntry("version.json");
                if (entry == null) {
                    Logger.getInstance().appendToLog("Unsupported Forge installer (missing version.json): " + forgeId);
                    return null;
                }
                String json;
                try (InputStream stream = zip.getInputStream(entry)) {
                    json = FileUtil.read(stream);
                }
                VersionInfo info = new Gson().fromJson(json, VersionInfo.class);
                if (info == null || info.mainClass == null) {
                    Logger.getInstance().appendToLog("Invalid Forge version.json for: " + forgeId);
                    return null;
                }
                return info;
            }
        } catch (Exception e) {
            Logger.getInstance().appendToLog("Failed to read Forge metadata: " + e);
            return null;
        }
    }
}
