package com.dam.launcher;

import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 桌面启动器：单实例检测 → 找空闲端口 → 启动 Spring Boot → 打开独立窗口（Edge 应用模式）
 * → 系统托盘（打开界面 / 数据目录 / 退出）。jpackage 的 --main-class 指向 Spring Boot JarLauncher
 * 而真正的启动入口是本类的 main（由 DamApplication.main 委托）。
 */
public final class Launcher {

    private static final int BASE_PORT = 8642;
    private static volatile ConfigurableApplicationContext ctx;
    private static TrayIcon trayIcon;

    public static void main(String[] args) throws Exception {
        // AWT 需要非 headless 才能弹原生对话框/托盘
        System.setProperty("java.awt.headless", "false");

        // 1. 单实例：已有实例在运行则只打开窗口
        Integer runningPort = findRunningInstance();
        if (runningPort != null) {
            openWindow(runningPort);
            System.exit(0);
            return;
        }

        // 2. 端口
        int port = BASE_PORT;
        while (portBusy(port) && port < BASE_PORT + 20) port++;

        // 3. 启动 Spring Boot
        System.out.println("[DAM] starting on 127.0.0.1:" + port);
        SpringApplication app = new SpringApplication(com.dam.DamApplication.class);
        app.setHeadless(false);
        List<String> fullArgs = new ArrayList<>(List.of(args));
        fullArgs.add("--server.port=" + port);
        ctx = app.run(fullArgs.toArray(new String[0]));

        // 4. 写锁
        Files.writeString(lockFile(), String.valueOf(port), StandardCharsets.UTF_8);

        // 5. 窗口
        Thread.sleep(400);
        openWindow(port);

        // 6. 托盘
        setupTray(port);

        // 7. 优雅退出
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try { if (ctx != null) ctx.close(); } catch (Exception ignored) {}
            try { if (trayIcon != null) SystemTray.getSystemTray().remove(trayIcon); } catch (Exception ignored) {}
        }));
    }

    /* ---------- 单实例 ---------- */

    private static Path lockFile() { return com.dam.core.AppPaths.appLock(); }

    private static Integer findRunningInstance() {
        try {
            if (!Files.isRegularFile(lockFile())) return null;
            int port = Integer.parseInt(Files.readString(lockFile()).trim());
            String body = httpGet("http://127.0.0.1:" + port + "/api/ping", 700);
            if (body != null && body.contains("\"app\":\"dam\"")) return port;
            Files.deleteIfExists(lockFile());
        } catch (Exception ignored) {}
        return null;
    }

    private static String httpGet(String url, int timeout) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(timeout);
            c.setReadTimeout(timeout);
            if (c.getResponseCode() != 200) return null;
            try (InputStream in = c.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] b = new byte[512]; int n;
                while ((n = in.read(b)) > 0) out.write(b, 0, n);
                return out.toString(StandardCharsets.UTF_8);
            }
        } catch (Exception e) { return null; }
    }

    /* ---------- 端口 ---------- */

    private static boolean portBusy(int port) {
        try (java.net.ServerSocket ss = new java.net.ServerSocket(port, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            return false;
        } catch (Exception e) { return true; }
    }

    /* ---------- 窗口 ---------- */

    private static void openWindow(int port) {
        String url = "http://127.0.0.1:" + port + "/";
        String edge = findEdge();
        try {
            if (edge != null) {
                new ProcessBuilder(edge, "--app=" + url, "--window-size=1440,900").start();
            } else {
                Desktop.getDesktop().browse(URI.create(url));
            }
        } catch (Exception e) {
            try { Runtime.getRuntime().exec(new String[]{"cmd", "/c", "start", "", url}); } catch (Exception ignored) {}
        }
    }

    private static String findEdge() {
        List<String> cands = new ArrayList<>(List.of(
                "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe",
                "C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe"));
        String la = System.getenv("LOCALAPPDATA");
        if (la != null) cands.add(la + "\\Microsoft\\Edge\\Application\\msedge.exe");
        for (String c : cands) if (new java.io.File(c).isFile()) return c;
        return null;
    }

    /* ---------- 托盘 ---------- */

    private static void setupTray(int port) {
        try {
            if (!SystemTray.isSupported()) return;
            PopupMenu menu = new PopupMenu();
            MenuItem open = new MenuItem("打开界面");
            MenuItem data = new MenuItem("打开数据目录");
            MenuItem quit = new MenuItem("退出");
            menu.add(open); menu.add(data); menu.addSeparator(); menu.add(quit);

            trayIcon = new TrayIcon(makeIcon(), "DAM 素材管家 - 本地素材库", menu);
            trayIcon.setImageAutoSize(true);
            trayIcon.addActionListener(e -> openWindow(port));
            open.addActionListener(e -> openWindow(port));
            data.addActionListener(e -> {
                try { Desktop.getDesktop().open(com.dam.core.AppPaths.base().toFile()); }
                catch (Exception ex) { JOptionPane.showMessageDialog(null, "目录: " + com.dam.core.AppPaths.base()); }
            });
            quit.addActionListener(e -> {
                new Thread(() -> {
                    try { if (ctx != null) ctx.close(); } catch (Exception ignored) {}
                    System.exit(0);
                }).start();
            });
            SystemTray.getSystemTray().add(trayIcon);
        } catch (Throwable t) {
            System.out.println("[DAM] tray unavailable: " + t);
        }
    }

    /** 生成托盘图标（蓝底白色图形） */
    private static Image makeIcon() {
        int s = 32;
        BufferedImage img = new BufferedImage(s, s, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(47, 124, 246));
        g.fillRoundRect(1, 1, s - 2, s - 2, 8, 8);
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(2.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.drawRect(7, 10, 18, 13);
        g.drawLine(7, 20, 13, 14);
        g.drawLine(19, 18, 25, 14);
        g.fillOval(11, 12, 3, 3);
        g.dispose();
        return img;
    }

    private Launcher() {}
}
