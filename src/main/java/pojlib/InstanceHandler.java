package pojlib;

import android.app.Activity;

import com.google.common.collect.Lists;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.FileVisitor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.function.Consumer;

import pojlib.account.MinecraftAccount;
import pojlib.install.FabricMeta;
import pojlib.install.ForgeInstall;
import pojlib.install.ForgeInstallService;
import pojlib.install.ForgeMeta;
import pojlib.install.Installer;
import pojlib.install.MinecraftMeta;
import pojlib.install.QuiltMeta;
import pojlib.install.VersionInfo;
import pojlib.util.Constants;
import pojlib.util.FileUtil;
import pojlib.util.VLoader;
import pojlib.util.download.DownloadManager;
import pojlib.util.json.MinecraftInstances;
import pojlib.util.json.ModsJson;
import pojlib.util.json.ProjectInfo;
import pojlib.util.GsonUtils;
import pojlib.util.JREUtils;
import pojlib.util.Logger;
import pojlib.util.json.ModrinthIndexJson;

public class InstanceHandler {
    public static final String MODS = "https://raw.githubusercontent.com/QuestCraftPlusPlus/Pojlib/refs/heads/" + Constants.GIT_BRANCH + "/mods.json";
    public static final String DEV_MODS = "https://raw.githubusercontent.com/QuestCraftPlusPlus/Pojlib/refs/heads/" + Constants.GIT_BRANCH + "/devmods.json";

    public static MinecraftInstances.Instance create(Activity activity, MinecraftInstances instances, String instanceName, String userHome, String modLoader, String mrpackFilePath, String imageURL) {
        File mrpackJson = new File(Constants.USER_HOME + "/instances/" + instanceName.toLowerCase(Locale.ROOT).replaceAll(" ", "_") + "/setup/modrinth.index.json");

        mrpackJson.getParentFile().mkdirs();
        File setupFile = new File(Constants.USER_HOME + "/instances/" + instanceName.toLowerCase(Locale.ROOT).replaceAll(" ", "_") + "/setup");
        FileUtil.unzipArchive(mrpackFilePath, setupFile.getPath());

        ModrinthIndexJson index = GsonUtils.jsonFileToObject(mrpackJson.getAbsolutePath(), ModrinthIndexJson.class);
        if(index == null) {
            Logger.getInstance().appendToLog("Couldn't install the modpack with path " + mrpackJson.getAbsolutePath());
            return null;
        }

        return create(activity, instances, instanceName, userHome, false, index.dependencies.minecraft, modLoader, imageURL, (instance) -> {
            if (instance.extProjects == null) {
                instance.extProjects = new ProjectInfo[0];
            }
            ArrayList<ProjectInfo> mods = Lists.newArrayList(instance.extProjects);
            for (ModrinthIndexJson.ModpackFile file : index.files) {
                if (file.path.contains("mods")) {
                    ProjectInfo info = new ProjectInfo();
                    info.slug = file.path
                            .replaceAll(".*/", "")
                            .replaceAll("\\..*", "");
                    info.version = "1.0.0";
                    info.download_link = file.downloads[0];
                    info.type = "mod";
                    if(isCoreMod(instance, info)) {
                        continue;
                    }

                    mods.add(info);
                }
            }
            instance.extProjects = mods.toArray(new ProjectInfo[0]);
            try {
                Files.walkFileTree(Paths.get(setupFile + "/overrides"), new FileVisitor<Path>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                        String filtered = file.toString().replaceAll(setupFile.getAbsolutePath() + "/overrides/", "");
                        File newFile = new File(setupFile.getParentFile().getAbsolutePath() + "/" + filtered);
                        newFile.getParentFile().mkdirs();

                        Files.copy(file, newFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException exc) throws IOException {
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                        return FileVisitResult.CONTINUE;
                    }
                });
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
            instance.updateMods(instances);
            GsonUtils.objectToJsonFile(userHome + "/instances.json", instances);
        });
    }

    //creates a new instance of a minecraft version, install game + mod loader, stores non login related launch info to json
    public static MinecraftInstances.Instance create(Activity activity, MinecraftInstances instances, String instanceName, String gameDir, boolean useDefaultMods, String minecraftVersion, String modLoader, String imageURL, Consumer<MinecraftInstances.Instance> postInstall) {
        File instancesFile = new File(gameDir + "/instances.json");
        if (instancesFile.exists()) {
            for (MinecraftInstances.Instance instance : instances.instances) {
                if (instance.instanceName.equals(instanceName)) {
                    Logger.getInstance().appendToLog("Instance " + instanceName + " already exists! Using original instance.");
                    return instance;
                }
            }
        }

        Logger.getInstance().appendToLog("Creating new instance: " + instanceName);

        MinecraftInstances.Instance instance = new MinecraftInstances.Instance();
        instance.instanceName = instanceName;
        instance.instanceImageURL = imageURL;
        instance.versionName = minecraftVersion;
        instance.gameDir = Constants.USER_HOME + "/instances/" + instanceName.toLowerCase(Locale.ROOT).replaceAll(" ", "_");
        instance.defaultMods = useDefaultMods;

        File gameDirFile = new File(instance.gameDir);
        if(!gameDirFile.exists()) {
            gameDirFile.mkdirs();
        }

        VersionInfo modLoaderVersionInfo = null;
        String forgeId = null;
        switch (modLoader == null ? "" : modLoader) {
            case "Fabric": {
                FabricMeta.FabricVersion fabricVersion = FabricMeta.getLatestVersion();
                assert fabricVersion != null;
                modLoaderVersionInfo = FabricMeta.getVersionInfo(fabricVersion, minecraftVersion);
                break;
            }
            case "Quilt": {
                QuiltMeta.QuiltVersion quiltVersion = QuiltMeta.getLatestVersion();
                assert quiltVersion != null;
                modLoaderVersionInfo = QuiltMeta.getVersionInfo(quiltVersion, minecraftVersion);
                break;
            }
            case "Forge": {
                String forgeVersion = ForgeMeta.getLatestVersion(minecraftVersion);
                if (forgeVersion == null) {
                    Logger.getInstance().appendToLog("No Forge build found for Minecraft " + minecraftVersion);
                    return null;
                }
                modLoaderVersionInfo = ForgeMeta.getVersionInfo(minecraftVersion, forgeVersion);
                if (modLoaderVersionInfo == null) {
                    Logger.getInstance().appendToLog("Failed to prepare Forge " + forgeVersion + " for Minecraft " + minecraftVersion);
                    return null;
                }
                forgeId = modLoaderVersionInfo.id;
                break;
            }
            default: {
                Logger.getInstance().appendToLog("Unsupported mod loader: " + modLoader);
                return null;
            }
        }

        VersionInfo minecraftVersionInfo = MinecraftMeta.getVersionInfo(minecraftVersion);
        instance.versionType = minecraftVersionInfo.type;
        instance.mainClass = modLoaderVersionInfo.mainClass;
        instance.modLoader = modLoader;
        instance.versionId = forgeId;

        // Install minecraft
        VersionInfo finalModLoaderVersionInfo = modLoaderVersionInfo;
        String finalForgeId = forgeId;

        if(instances.instances == null) {
            instances.instances = new MinecraftInstances.Instance[0];
        }

        ArrayList<MinecraftInstances.Instance> instances1 = Lists.newArrayList(instances.instances);
        instances1.add(instance);
        instances.instances = instances1.toArray(new MinecraftInstances.Instance[0]);

        CompletableFuture.supplyAsync(() ->
        {
            try {
                if (finalForgeId != null) {
                    installForge(activity, instance, minecraftVersionInfo, finalModLoaderVersionInfo, finalForgeId, gameDir);
                } else {
                    CompletableFuture<String> clientClasspath = Installer.installClient(minecraftVersionInfo, gameDir);
                    CompletableFuture<String> minecraftClasspath = Installer.installLibraries(minecraftVersionInfo, gameDir);
                    CompletableFuture<String> modLoaderClasspath = Installer.installLibraries(finalModLoaderVersionInfo, gameDir);
                    CompletableFuture<String> assetsFuture = Installer.installAssets(minecraftVersionInfo, gameDir);
                    String lwjgl = UnityPlayerActivity.installLWJGL(activity);

                    CompletableFuture<Void> installFuture = CompletableFuture.allOf(clientClasspath, minecraftClasspath, modLoaderClasspath, assetsFuture);
                    installFuture.get();

                    instance.classpath = joinClasspath(clientClasspath.get(), minecraftClasspath.get(), modLoaderClasspath.get(), lwjgl);

                    instance.assetsDir = assetsFuture.get();
                    Installer.moveLocalAssets(activity, instance);
                }
            } catch (Exception e) {
                Logger.getInstance().appendToLog("Instance setup failed: " + e);
                e.printStackTrace();
            }
            instance.assetIndex = minecraftVersionInfo.assetIndex.id;

            // Write instance to json file
            instance.updateMods(instances);
            GsonUtils.objectToJsonFile(gameDir + "/instances.json", instances);

            if(postInstall != null)
                postInstall.accept(instance);

            DownloadManager.reset();
            Logger.getInstance().appendToLog("Finished Creating Instance!");
            return null;
        });

        return instance;
    }

    // Load an instance from json
    public static MinecraftInstances load(String gameDir) {
        MinecraftInstances instances;
        try {
            instances = GsonUtils.jsonFileToObject(gameDir + "/instances.json", MinecraftInstances.class);
        } catch (Exception e) {
            instances = new MinecraftInstances();
            instances.instances = new MinecraftInstances.Instance[0];
        }
        if(instances == null) {
            instances = new MinecraftInstances();
            instances.instances = new MinecraftInstances.Instance[0];
            GsonUtils.objectToJsonFile(gameDir + "/instances.json", instances);
        }

        return instances;
    }

    public static void addExtraProject(MinecraftInstances instances, MinecraftInstances.Instance instance, String name, String fileName, String version, String url, String type) {
        ProjectInfo info = new ProjectInfo();
        info.slug = name;
        info.fileName = fileName;
        info.download_link = url;
        info.version = version;
        info.type = type;

        if(instance.extProjects == null) {
            instance.extProjects = new ProjectInfo[0];
        }

        ArrayList<ProjectInfo> mods = Lists.newArrayList(instance.extProjects);
        mods.add(info);
        instance.extProjects = mods.toArray(mods.toArray(new ProjectInfo[0]));

        GsonUtils.objectToJsonFile(Constants.USER_HOME + "/instances.json", instances);
    }

    public static boolean hasExtraProject(MinecraftInstances.Instance instance, String name) {
        for(ProjectInfo info : instance.extProjects) {
            if(info.slug.equalsIgnoreCase(name)) {
                return true;
            }
        }

        return false;
    }

    private static final long FORGE_INSTALL_TIMEOUT_MS = 15 * 60 * 1000L;

    // Sets up a Forge instance: vanilla files, the official Forge installer (run in its own process) and launch data
    private static void installForge(Activity activity, MinecraftInstances.Instance instance, VersionInfo minecraftVersionInfo, VersionInfo forgeVersionInfo, String forgeId, String gameDir) throws Exception {
        Logger logger = Logger.getInstance();
        logger.appendToLog("Installing Forge " + forgeId);

        CompletableFuture<String> clientFuture = Installer.installClient(minecraftVersionInfo, gameDir);
        CompletableFuture<String> vanillaLibsFuture = Installer.installLibraries(minecraftVersionInfo, gameDir);
        CompletableFuture<String> assetsFuture = Installer.installAssets(minecraftVersionInfo, gameDir);
        UnityPlayerActivity.installLWJGL(activity);

        clientFuture.get();
        String vanillaLibs = vanillaLibsFuture.get();
        String assetsDir = assetsFuture.get();

        File root = new File(gameDir);
        ForgeInstall.prepareInstallFiles(root, minecraftVersionInfo.id);

        if (!ForgeInstall.isInstalled(root, forgeId)) {
            ForgeInstall.clearInstallState(root);
            File installerFile = ForgeMeta.getInstallerFile(forgeId);
            if (!ForgeInstallService.start(activity, installerFile, forgeId)) {
                logger.appendToLog("Could not start the Forge installer service");
                return;
            }
            logger.appendToLog("Running the Forge installer. This can take a few minutes...");
            if (!ForgeInstall.awaitInstalled(root, forgeId, FORGE_INSTALL_TIMEOUT_MS)) {
                logger.appendToLog("Forge installation failed. See the log above for details.");
                return;
            }
        }
        logger.appendToLog("Forge installed");

        // The patched Forge client jar replaces the vanilla client jar, so the vanilla jar stays off the classpath
        String forgeLibs = Installer.installLibraries(forgeVersionInfo, gameDir).get();
        instance.classpath = joinClasspath(vanillaLibs, forgeLibs);
        instance.mainClass = forgeVersionInfo.mainClass;
        instance.versionId = forgeId;
        instance.modLoader = "Forge";
        instance.jvmArgs = ForgeInstall.resolveJvmArgs(forgeVersionInfo, root, forgeId);
        instance.gameArgs = ForgeInstall.resolveGameArgs(forgeVersionInfo, root, forgeId);
        instance.assetsDir = assetsDir;

        Installer.moveLocalAssets(activity, instance);
        ForgeInstall.prepareGameDir(new File(instance.gameDir));
    }

    private static String joinClasspath(String... parts) {
        LinkedHashSet<String> entries = new LinkedHashSet<>();
        for (String part : parts) {
            if (part == null || part.isEmpty()) continue;
            entries.addAll(Arrays.asList(part.split(File.pathSeparator)));
        }
        return String.join(File.pathSeparator, entries);
    }

    private static boolean isCoreMod(MinecraftInstances.Instance instance, ProjectInfo oldInfo) {
        // The mod list in mods.json only holds Fabric mods
        if (!instance.isFabricLike()) {
            return false;
        }
        // Check if its a coremod
        ModsJson oldMods = instance.parseModsJson(Constants.USER_HOME + "/mods.json");
        if(oldMods != null) {
            Optional<ModsJson.Version> ver = Arrays.stream(oldMods.versions).filter((v) -> v.name.equals(instance.versionName)).findFirst();
            if(ver.isPresent()) {
                ModsJson.Version version = ver.get();
                Optional<ProjectInfo> info = Arrays.stream(version.coreMods).filter((mod) -> mod.slug.equals(oldInfo.slug)).findFirst();
                return info.isPresent();
            }
        }

        return false;
    }

    public static boolean removeExtraProject(MinecraftInstances instances, MinecraftInstances.Instance instance, String name) {
        ProjectInfo oldInfo = Arrays.stream(instance.extProjects).filter(info -> info.slug.equalsIgnoreCase(name)).findFirst().orElse(null);

        if(oldInfo != null) {
            boolean isMod = oldInfo.type.equals("mod");
            boolean legacyMod = oldInfo.fileName == null;

            if(isCoreMod(instance, oldInfo)) {
                return false;
            }

            // Delete the mod
            File modFile = new File(instance.gameDir + (isMod ? "/mods/" : "/resourcepacks/") + (legacyMod ? oldInfo.slug : oldInfo.fileName) + (isMod ? ".jar" : ".zip"));
            modFile.delete();

            ArrayList<ProjectInfo> mods = Lists.newArrayList(instance.extProjects);
            mods.remove(oldInfo);
            instance.extProjects = mods.toArray(mods.toArray(new ProjectInfo[0]));
            GsonUtils.objectToJsonFile(Constants.USER_HOME + "/instances.json", instances);
            return true;
        }

        return false;
    }

    // Return true if instance was deleted
    public static boolean delete(MinecraftInstances instances, MinecraftInstances.Instance instance) throws IOException {
        File instanceDir = new File(instance.gameDir);
        Files.walkFileTree(instanceDir.toPath(), new FileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) throws IOException {
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });

        ArrayList<MinecraftInstances.Instance> instances1 = Lists.newArrayList(instances.instances);
        instances1.remove(instance);
        instances.instances = instances1.toArray(new MinecraftInstances.Instance[0]);
        GsonUtils.objectToJsonFile(Constants.USER_HOME + "/instances.json", instances);

        return instanceDir.delete();
    }

    public static void launchInstance(Activity activity, MinecraftAccount account, MinecraftInstances.Instance instance) {
        try {
            API.currentInstance = instance;
            JREUtils.redirectAndPrintJRELog();
            VLoader.setAndroidInitInfo(activity);
            JREUtils.launchJavaVM(activity, instance.generateLaunchArgs(account), instance);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }
}