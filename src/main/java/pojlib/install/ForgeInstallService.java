package pojlib.install;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;

import androidx.annotation.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.util.ArrayList;
import java.util.List;

import pojlib.util.Constants;
import pojlib.util.FileUtil;
import pojlib.util.JREUtils;
import pojlib.util.Logger;
import pojlib.util.json.MinecraftInstances;

/**
 * Runs the official Minecraft Forge installer (SimpleInstaller --installClient)
 * in its own process. Starting the game JVM takes over the whole process, so
 * the installer can not run in the launcher process.
 */
public class ForgeInstallService extends Service {
    public static final String EXTRA_INSTALLER = "pojlib.forge.INSTALLER";
    public static final String EXTRA_FORGE_ID = "pojlib.forge.FORGE_ID";

    public static boolean start(Context context, File installer, String forgeId) {
        try {
            Intent intent = new Intent(context, ForgeInstallService.class);
            intent.putExtra(EXTRA_INSTALLER, installer.getAbsolutePath());
            intent.putExtra(EXTRA_FORGE_ID, forgeId);
            context.startService(intent);
            return true;
        } catch (Throwable t) {
            Logger.getInstance().appendToLog("Could not start the Forge installer: " + t);
            return false;
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        final String installer = intent.getStringExtra(EXTRA_INSTALLER);
        final String forgeId = intent.getStringExtra(EXTRA_FORGE_ID);
        Thread thread = new Thread(() -> runInstaller(installer, forgeId), "pojlib-forge-install");
        thread.start();
        return START_NOT_STICKY;
    }

    private void runInstaller(String installerPath, String forgeId) {
        RandomAccessFile lockFile = null;
        FileLock lock = null;
        File statusFile = null;
        try {
            Constants.initConstants(this);
            File root = new File(Constants.USER_HOME);
            statusFile = ForgeInstall.getStatusFile(root);

            // Hold this lock for the lifetime of the installer process
            lockFile = new RandomAccessFile(ForgeInstall.getLockFile(root), "rw");
            lock = lockFile.getChannel().lock();
            ForgeInstall.writeStatus(statusFile, "STARTED\n" + forgeId + "\n");

            Installer.installJVM(this);

            File resConfHack = new File(Constants.USER_HOME, "hacks/ResConfHack.jar");
            if (!resConfHack.exists()) {
                byte[] data = FileUtil.loadFromAssetToByte(this, "hacks/ResConfHack.jar");
                if (data != null) FileUtil.write(resConfHack.getAbsolutePath(), data);
            }

            List<String> jvmArgs = new ArrayList<>();
            jvmArgs.add("-Djava.awt.headless=true");
            jvmArgs.add("-cp");
            jvmArgs.add(resConfHack.exists()
                    ? resConfHack.getAbsolutePath() + File.pathSeparator + installerPath
                    : installerPath);
            jvmArgs.add("net.minecraftforge.installer.SimpleInstaller");
            jvmArgs.add("--installClient");
            jvmArgs.add(Constants.USER_HOME);

            JREUtils.redirectAndPrintJRELog();
            Logger.getInstance().appendToLog("Running Forge installer for " + forgeId);

            MinecraftInstances.Instance installerInstance = new MinecraftInstances.Instance();
            installerInstance.gameDir = Constants.USER_HOME;
            JREUtils.launchJavaVM(this, jvmArgs, installerInstance);

            // SimpleInstaller ends with System.exit(), so reaching this line means it returned early
            ForgeInstall.writeStatus(statusFile, "FAILED\nInstaller exited before finishing\n");
        } catch (Throwable t) {
            if (statusFile != null) ForgeInstall.writeStatus(statusFile, "FAILED\n" + t + "\n");
            try {
                Logger.getInstance().appendToLog("Forge installer error: " + t);
            } catch (Throwable ignored) {
            }
        } finally {
            try {
                if (lock != null) lock.release();
            } catch (IOException ignored) {
            }
            try {
                if (lockFile != null) lockFile.close();
            } catch (IOException ignored) {
            }
            stopSelf();
        }
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
