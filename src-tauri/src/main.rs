// DAM 素材管家 · Tauri 壳
// 职责：定位打包进去的 jlink 运行时与 Spring Boot jar → 拉起 Java 后端
//       → 等端口就绪 → 打开应用窗口；退出时结束 Java 子进程。
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use std::net::TcpListener;
use std::os::windows::process::CommandExt;
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::Mutex;
use std::time::Duration;

use tauri::{Manager, RunEvent, WebviewUrl, WebviewWindowBuilder};

mod thumb;

struct Backend(Mutex<Option<Child>>);

/// 还原 Windows 扩展长度前缀（`\\?\`）为普通 Win32 路径。
/// Tauri 的 resource_dir() 返回 verbatim 路径，CreateProcess 能接受，
/// 但 JVM 启动器打开 -jar 文件时会失败（"尝试打开文件…时出现意外错误"）。
fn plain_path(p: &Path) -> PathBuf {
    let s = p.to_string_lossy();
    if let Some(rest) = s.strip_prefix(r"\\?\UNC\") {
        return PathBuf::from(format!(r"\\{}", rest));
    }
    if let Some(rest) = s.strip_prefix(r"\\?\") {
        return PathBuf::from(rest.to_string());
    }
    p.to_path_buf()
}

/// 在多个候选路径里定位文件（兼容打包后 resources 布局与开发模式回退）
fn find_first(resource_dir: &Path, bundled: [&str; 2], dev_fallback: &str) -> Option<PathBuf> {
    let mut candidates: Vec<PathBuf> = bundled
        .iter()
        .map(|p| resource_dir.join(p))
        .collect();
    // 开发模式：直接用工程 build 目录的产物
    candidates.push(PathBuf::from(env!("CARGO_MANIFEST_DIR")).join(dev_fallback));
    candidates
        .into_iter()
        .find(|p| p.is_file())
        .map(|p| plain_path(&p))
}

fn pick_port() -> u16 {
    for p in 8642..=8661 {
        if TcpListener::bind(("127.0.0.1", p)).is_ok() {
            return p;
        }
    }
    8642
}

fn main() {
    tauri::Builder::default()
        .setup(|app| {
            let resource_dir = app.path().resource_dir()?;

            let java = find_first(
                &resource_dir,
                ["resources/runtime/bin/java.exe", "runtime/bin/java.exe"],
                "../build/runtime/bin/java.exe",
            )
            .expect("找不到 Java 运行时（resources/runtime/bin/java.exe）");

            let jar = find_first(
                &resource_dir,
                ["resources/app/dam-server.jar", "app/dam-server.jar"],
                "../build/app/dam-server.jar",
            )
            .expect("找不到后端 app/dam-server.jar");

            let port = pick_port();

            // 原生缩略图服务（WIC/MF）：先启监听再拉起 Java，端口无竞态
            let thumb_port = thumb::start();

            let mut cmd = Command::new(&java);
            cmd.arg("-Djava.awt.headless=false")
                .arg("-Dfile.encoding=UTF-8")
                .arg("-jar")
                .arg(&jar)
                .arg("--server")
                .arg(format!("--server.port={}", port))
                .arg(format!(
                    "--dam.thumb-port={}",
                    thumb_port.map(|p| p.to_string()).unwrap_or_else(|| "0".into())
                ));
            // CREATE_NO_WINDOW：不弹出控制台黑窗
            cmd.creation_flags(0x0800_0000);

            // 关键：本进程是 GUI 子系统（无控制台），默认 inherit 会把 NULL 标准句柄
            // 传给 java.exe，JVM 启动器写 stdout 失败会立即退出（表现为"点击没反应"）。
            // 显式重定向到日志文件：既提供有效句柄，又留下可诊断的后端日志。
            let log_dir = std::env::var_os("LOCALAPPDATA")
                .map(PathBuf::from)
                .unwrap_or_else(|| PathBuf::from("."))
                .join("DAM")
                .join("logs");
            let _ = std::fs::create_dir_all(&log_dir);
            let log_open = std::fs::OpenOptions::new()
                .create(true)
                .append(true)
                .open(log_dir.join("backend-tauri.log"));
            match log_open {
                Ok(f) => match f.try_clone() {
                    Ok(f2) => {
                        cmd.stdout(Stdio::from(f)).stderr(Stdio::from(f2));
                    }
                    Err(_) => {
                        cmd.stdout(Stdio::null()).stderr(Stdio::null());
                    }
                },
                Err(_) => {
                    cmd.stdout(Stdio::null()).stderr(Stdio::null());
                }
            }

            let child = cmd.spawn().expect("启动 Java 后端失败");
            app.manage(Backend(Mutex::new(Some(child))));

            // 等待后端监听（端口被占用即说明 Tomcat 已起），最多 60 秒
            for _ in 0..300 {
                if TcpListener::bind(("127.0.0.1", port)).is_err() {
                    break;
                }
                std::thread::sleep(Duration::from_millis(200));
            }
            // 再给 Spring 一点完成上下文的时间
            std::thread::sleep(Duration::from_millis(1200));

            let url = tauri::Url::parse(&format!("http://127.0.0.1:{}/", port)).unwrap();
            WebviewWindowBuilder::new(app, "main", WebviewUrl::External(url))
                .title("DAM 素材管家")
                .inner_size(1440.0, 900.0)
                .min_inner_size(1000.0, 680.0)
                .build()?;
            Ok(())
        })
        .build(tauri::generate_context!())
        .expect("Tauri 启动失败")
        .run(|app_handle, event| {
            if matches!(event, RunEvent::ExitRequested { .. } | RunEvent::Exit) {
                // 同步清理 Java 子进程（SQLite WAL 可安全承受硬终止）
                if let Some(b) = app_handle.try_state::<Backend>() {
                    if let Some(mut child) = b.0.lock().unwrap().take() {
                        let _ = child.kill();
                        let _ = child.wait();
                    }
                }
                // 本进程是启动器：清理完成后直接退出，避免 WebView2/tao
                // 收尾阶段的偶发死锁导致进程残留（曾观察到一次 30s+ 挂起）
                std::process::exit(0);
            }
        });
}
