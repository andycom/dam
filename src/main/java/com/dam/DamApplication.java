package com.dam;

import com.dam.launcher.Launcher;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 入口：打包后由 Spring Boot JarLauncher 调用。
 * 默认进入桌面启动器（单实例/窗口/托盘）；带参数 --server 直接以前台服务运行（调试）。
 */
@SpringBootApplication
public class DamApplication {

    public static void main(String[] args) throws Exception {
        boolean serverMode = false;
        for (String a : args) {
            if ("--server".equals(a) || a.startsWith("--server=")) serverMode = true;
        }
        if (serverMode) {
            var ctx = org.springframework.boot.SpringApplication.run(DamApplication.class, args);
            // 启动恢复：继续生成上次会话未完成的缩略图（旧版重启后 pending 永久卡住的问题）
            ctx.getBean(com.dam.core.ThumbService.class).kick();
        } else {
            Launcher.main(args);
        }
    }
}
