package com.dam.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** 统一管理数据目录：%LOCALAPPDATA%\DAM\ */
public final class AppPaths {
    private static final String DATA_DIR_PROP = "dam.home";

    private static volatile Path base;

    public static synchronized Path base() {
        if (base == null) {
            String prop = System.getProperty(DATA_DIR_PROP);
            Path dir;
            if (prop != null && !prop.isBlank()) {
                dir = Path.of(prop);
            } else {
                String la = System.getenv("LOCALAPPDATA");
                if (la == null || la.isBlank()) {
                    la = System.getProperty("user.home") + "/AppData/Local";
                }
                dir = Path.of(la, "DAM");
            }
            try {
                Files.createDirectories(dir.resolve("thumbs"));
                Files.createDirectories(dir.resolve("logs"));
            } catch (IOException e) {
                throw new IllegalStateException("无法创建数据目录: " + dir, e);
            }
            base = dir;
        }
        return base;
    }

    public static Path dbFile()      { return base().resolve("library.db"); }
    public static Path thumbsDir()   { return base().resolve("thumbs"); }
    public static Path appLock()     { return base().resolve("app.lock"); }
    public static Path logsDir()     { return base().resolve("logs"); }
}
