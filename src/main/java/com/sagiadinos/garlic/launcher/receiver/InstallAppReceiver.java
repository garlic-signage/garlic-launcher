/*
 garlic-launcher: Android Launcher for the Digital Signage Software garlic-player

 Copyright (C) 2020 Nikolaos Sagiadinos <ns@smil-control.com>
 This file is part of the garlic-launcher source code

 This program is free software: you can redistribute it and/or  modify
 it under the terms of the GNU Affero General Public License, version 3,
 as published by the Free Software Foundation.

 This program is distributed in the hope that it will be useful,
 but WITHOUT ANY WARRANTY; without even the implied warranty of
 MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 GNU Affero General Public License for more details.

 You should have received a copy of the GNU Affero General Public License
 along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package com.sagiadinos.garlic.launcher.receiver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Environment;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import com.sagiadinos.garlic.launcher.configuration.MainConfiguration;
import com.sagiadinos.garlic.launcher.configuration.SharedPreferencesModel;
import com.sagiadinos.garlic.launcher.helper.DeviceOwner;
import com.sagiadinos.garlic.launcher.helper.Installer;
import com.sagiadinos.garlic.launcher.helper.ShellExecute;
import com.sagiadinos.garlic.launcher.helper.SignatureVerifier;
import com.sagiadinos.garlic.launcher.helper.TaskExecutionReport;


/**
 * This receiver is responsible for signal to install
 * a software.
 *
 * Only APKs signed with the certificate of the launcher are installed.
 * Launcher and player share the signing key, so this covers updates of both.
 *
 */
public class InstallAppReceiver extends BroadcastReceiver
{
    private static final String TAG          = "InstallAppReceiver";
    private static final String INSTALL_DIR  = "install";
    private static final String INSTALL_FILE = "install.apk";
    private static final String PLAYER_CACHE = "garlic-player/cache";
    private static final String PLAYER_DATA  = "Android/data/" + DeviceOwner.PLAYER_PACKAGE_NAME;
    MainConfiguration MyMainConfiguration;
    @Override
    public void onReceive(Context ctx, Intent intent)
    {
        if (intent == null || intent.getAction() == null)
        {
            return;
        }
        if (!intent.getAction().equals("com.sagiadinos.garlic.launcher.receiver.InstallAppReceiver") ||
                !ctx.getPackageName().equals(DeviceOwner.LAUNCHER_PACKAGE_NAME))
        {
            return;
        }

        MyMainConfiguration      = new MainConfiguration(new SharedPreferencesModel(ctx));
        Installer MyInstaller    = new Installer(ctx);
        String file_path         = intent.getStringExtra("apk_path");
        String task_id           = "";
        if (intent.getStringExtra("task_id") != null)
        {
            task_id = intent.getStringExtra("task_id");
        }
        if (file_path == null)
        {
            TaskExecutionReport.append(task_id, "aborted");
            return;
        }

        // The sender controls file_path and could replace the file between the
        // signature check and the installation. So check and install a private copy.
        File private_copy = new File(new File(ctx.getCacheDir(), INSTALL_DIR), INSTALL_FILE);
        try
        {
            copyApk(new File(file_path), private_copy);
        }
        catch (IOException e)
        {
            Log.w(TAG, "Could not copy " + file_path + ": " + e.getMessage());
            TaskExecutionReport.append(task_id, "aborted");
            deleteFile(private_copy);
            deleteFromPlayerCache(ctx, file_path);
            return;
        }
        String install_path = private_copy.getAbsolutePath();

        SignatureVerifier MyVerifier = new SignatureVerifier(ctx.getPackageManager(), ctx.getPackageName());
        if (!MyVerifier.isSignedLikeReference(install_path))
        {
            Log.w(TAG, "Rejected installation of " + file_path + ": signature does not match the launcher");
            TaskExecutionReport.append(task_id, "aborted");
            deleteFile(private_copy);
            deleteFromPlayerCache(ctx, file_path);
            return;
        }

        try
        {
            if (MyMainConfiguration.isDeviceRooted())
            {
                if (MyInstaller.installViaRootedShell(new ShellExecute(Runtime.getRuntime()), install_path))
                {
                    TaskExecutionReport.append(task_id, "completed");
                }
                else
                {
                    TaskExecutionReport.append(task_id, "aborted");
                }
            }
            else
            {
                // reads the copy completely into the installer session before it returns
                MyInstaller.installPackage(task_id, install_path);
            }
        }
        catch (IOException e)
        {
            TaskExecutionReport.append(task_id, "aborted");
        }

        deleteFile(private_copy);
        deleteFromPlayerCache(ctx, file_path);
    }

    private void copyApk(File source, File destination) throws IOException
    {
        try
        {
            copyToPrivateDir(source, destination);
        }
        catch (IOException e)
        {
            if (!MyMainConfiguration.isDeviceRooted() || !copyAsRoot(source, destination))
                throw e;
        }
    }

    /**
     * From Android 11 on the launcher cannot read the data directory of the player, where
     * player 1.0 puts its update. Root can.
     *
     * The sender controls the path, so root reads only inside this directory, and only paths
     * without characters that have a meaning for the shell.
     */
    private boolean copyAsRoot(File source, File destination) throws IOException
    {
        String path = source.getCanonicalPath();
        if (!isInside(new File(Environment.getExternalStorageDirectory(), PLAYER_DATA), source) ||
                !path.matches("[A-Za-z0-9._/-]+"))
            return false;

        // created by the launcher, so it stays the owner of the file root writes into
        new FileOutputStream(destination, false).close();
        return new ShellExecute(Runtime.getRuntime()).executeAsRoot(
                "[ -f '" + path + "' ] && cat '" + path + "' > '" + destination.getAbsolutePath() + "'");
    }

    private void copyToPrivateDir(File source, File destination) throws IOException
    {
        File dir = destination.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs())
            throw new IOException(dir.getAbsolutePath() + " could not be created");

        try (InputStream in = new FileInputStream(source);
             OutputStream out = new FileOutputStream(destination, false))
        {
            byte[] buffer = new byte[16384];
            int len;
            while ((len = in.read(buffer)) != -1)
            {
                out.write(buffer, 0, len);
            }
        }
    }

    private void deleteFile(File file)
    {
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    /**
     * delete downloaded files in all cases which are in player cache
     * important! No delete - No further updates
     *
     * The sender controls file_path, so only files whose canonical path is inside
     * the player cache or the download cache of the launcher are deleted.
     * Otherwise a path like .../cache/../shared_prefs/x.xml would delete launcher data.
     */
    private void deleteFromPlayerCache(Context ctx, String file_path)
    {
        File file = new File(file_path);
        if (!isInside(new File(Environment.getExternalStorageDirectory(), PLAYER_CACHE), file) &&
            !isInside(ctx.getExternalCacheDir(), file))
        {
            return;
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private boolean isInside(File dir, File file)
    {
        if (dir == null)
            return false;

        try
        {
            String canonical_dir = dir.getCanonicalPath() + File.separator;
            return file.getCanonicalPath().startsWith(canonical_dir);
        }
        catch (IOException e)
        {
            return false;
        }
    }
}
