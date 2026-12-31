package com.xenoamess.cyan_potion.laevateinn.provider.workspace;

import com.xenoamess.cyan_potion.laevateinn.network.NetworkProxy;
import com.xenoamess.cyan_potion.laevateinn.recovery.RecoveryFiles;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

/** Replacement environment for author commands. User tools may still read their own configuration. */
final class AuthorEnvironment {
    private static final boolean WINDOWS = File.separatorChar == '\\';

    private AuthorEnvironment() { }

    static Map<String, String> build(Path root, NetworkProxy proxy) throws IOException {
        return build(root, proxy, null);
    }

    static Map<String, String> build(Path root, NetworkProxy proxy, Path leanBin) throws IOException {
        Map<String, String> env = WINDOWS ? new TreeMap<>(String.CASE_INSENSITIVE_ORDER) : new TreeMap<>();
        if (proxy != null) {
            for (String pair : ResearchNetwork.environment(proxy)) {
                int equals = pair.indexOf('=');
                env.put(pair.substring(0, equals), pair.substring(equals + 1));
            }
        }

        // Ask only for named tool and profile settings. Never enumerate the launcher's environment.
        copy(env, "HOME", "PATH", "LANG");
        if (WINDOWS) {
            copy(env, "SystemRoot", "windir", "COMSPEC", "PATHEXT", "ProgramFiles", "ProgramFiles(x86)",
                    "ProgramW6432", "ProgramData", "USERPROFILE", "HOMEDRIVE", "HOMEPATH", "APPDATA", "LOCALAPPDATA");
            String system = env.getOrDefault("SystemRoot", env.get("windir"));
            if (system == null) throw new IOException("无法确定 Windows 系统目录。");
            env.putIfAbsent("SystemRoot", system);
            env.putIfAbsent("windir", system);
            String bin = system + "\\System32";
            env.putIfAbsent("COMSPEC", bin + "\\cmd.exe");
            env.putIfAbsent("PATHEXT", ".COM;.EXE;.BAT;.CMD");
            env.putIfAbsent("PATH", bin + ";" + system + ";" + bin + "\\WindowsPowerShell\\v1.0");
            if (env.containsKey("USERPROFILE")) env.putIfAbsent("HOME", env.get("USERPROFILE"));
        } else {
            copy(env, "USER", "LOGNAME", "SHELL", "LC_ALL", "LC_CTYPE", "XDG_CONFIG_HOME",
                    "XDG_DATA_HOME", "XDG_CACHE_HOME", "XDG_STATE_HOME");
            env.putIfAbsent("PATH", "/usr/local/bin:/usr/bin:/bin");
            env.putIfAbsent("LANG", "C.UTF-8");
        }
        if (leanBin != null) {
            String bin = leanBin.toAbsolutePath().normalize().toString();
            if (bin.indexOf(File.pathSeparatorChar) >= 0) throw new IOException("无法将 Lean 目录加入命令搜索路径。");
            env.put("PATH", bin + File.pathSeparator + env.get("PATH"));
        }
        Path workspace = root.toAbsolutePath().normalize();
        String temp = temporaryDirectory(workspace).toString();
        // Git consults ceilings only when ascending. Using the workspace itself would still let
        // commands started at its root discover the paper's .git. Leave explicit Git targets alone.
        if (workspace.getParent() != null) {
            String ceiling = workspace.getParent().toRealPath().toString();
            if (ceiling.indexOf(File.pathSeparatorChar) >= 0) {
                throw new IOException("工作目录的上级路径含有 Git 路径分隔符，无法隔离论文仓库。");
            }
            env.put("GIT_CEILING_DIRECTORIES", ceiling);
        }
        env.put("TEMP", temp);
        env.put("TMP", temp);
        env.put("TMPDIR", temp);
        return Collections.unmodifiableMap(env);
    }

    private static void copy(Map<String, String> env, String... keys) {
        for (String key : keys) {
            String value = System.getenv(key);
            if (value != null && !value.isBlank()) env.put(key, value);
        }
    }

    private static Path temporaryDirectory(Path root) throws IOException {
        Path temp = root.resolve(".author-tmp");
        try {
            Object key = RecoveryFiles.fileKey(root);
            try {
                Files.createDirectory(temp);
            } catch (FileAlreadyExistsException existing) {
                // Concurrent commands in this paper share the same directory. Check it below.
            }
            if (!RecoveryFiles.attributes(temp).isDirectory() || !key.equals(RecoveryFiles.fileKey(root))) {
                throw new IOException();
            }
            return temp;
        } catch (IOException | SecurityException invalid) {
            throw new IOException("无法在本篇工作目录中准备临时文件夹。");
        }
    }
}
