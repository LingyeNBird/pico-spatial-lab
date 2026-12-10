//! pico-cam-bridge: publishes a camera image as a Windows 11 Media
//! Foundation camera ("PICO Cam Bridge"), so MF-only apps such as the PICO
//! Emulator can use it. Image sources: an Android phone camera streamed
//! directly with the scrcpy server over USB, or the OBS Virtual Camera.
//!
//! Run without arguments (double-click) to reuse the last settings; see
//! `settings::HELP` for the commands.

#![cfg_attr(not(windows), allow(dead_code))]

mod convert;
#[cfg(windows)]
mod obs;
mod scrcpy;
mod settings;

#[cfg(windows)]
fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let (cmd, rest) = match args.first().map(String::as_str) {
        Some(c @ ("run" | "obs" | "scrcpy" | "install" | "uninstall" | "status" | "help" | "-h" | "--help")) => (c.to_string(), &args[1..]),
        _ => ("run".to_string(), &args[..]),
    };
    let result = match cmd.as_str() {
        "run" | "obs" | "scrcpy" => app::run(&cmd, rest),
        "install" => app::install(),
        "uninstall" => app::uninstall(),
        "status" => app::status(),
        _ => {
            println!("{}", settings::HELP);
            Ok(())
        }
    };
    if let Err(e) = result {
        println!("\n出错: {e}");
        app::pause();
        std::process::exit(1);
    }
}

#[cfg(not(windows))]
fn main() {
    eprintln!("pico-cam-bridge only runs on Windows 11.");
}

#[cfg(windows)]
mod app {
    use std::error::Error;
    use std::io::Write;
    use std::path::PathBuf;
    use std::time::{Duration, Instant};

    use virtualcam::{
        AppId, FrameRate, ManagedCameraId, ManagedCameraManager, MediaFoundationRegistration, PixelFormat, RegistrationHealth, VideoFormat, VirtualCamera,
        WriteStatus,
    };

    use crate::convert;
    use crate::obs::{ObsQueue, Read};
    use crate::scrcpy::ScrcpySource;
    use crate::settings::{HELP, Mode, Settings};

    type Res<T = ()> = Result<T, Box<dyn Error>>;

    const APP_ID: &str = "pico.cam.bridge";
    const CAM_NAME: &str = "PICO Cam Bridge";
    const WIDTH: u32 = 1280;
    const HEIGHT: u32 = 720;
    const FPS: u32 = 30;
    const DLL_NAME: &str = "virtualcam_mf.dll";

    fn manager() -> Res<ManagedCameraManager> {
        Ok(ManagedCameraManager::for_app(AppId::new(APP_ID)?))
    }

    fn default_format() -> VideoFormat {
        VideoFormat::new(PixelFormat::Nv12, WIDTH, HEIGHT, FrameRate::fps(FPS))
    }

    fn install_dir() -> PathBuf {
        let base = std::env::var_os("ProgramFiles").map(PathBuf::from).unwrap_or_else(|| PathBuf::from(r"C:\Program Files"));
        base.join("PicoCamBridge")
    }

    pub fn pause() {
        print!("\n按回车键关闭窗口…");
        let _ = std::io::stdout().flush();
        let mut s = String::new();
        let _ = std::io::stdin().read_line(&mut s);
    }

    fn source_installed() -> bool {
        ManagedCameraManager::media_foundation_source().is_some_and(|p| p.exists())
    }

    // ---------- install / uninstall / status ----------

    pub fn install() -> Res {
        if !elevation::is_admin() {
            println!("需要管理员权限，正在请求授权…");
            let code = elevation::run_self_elevated("install")?;
            if code != 0 {
                return Err(format!("管理员窗口里的安装失败（退出码 {code}），请看那个窗口里的报错").into());
            }
            return Ok(());
        }
        let exe_dir = std::env::current_exe()?.parent().ok_or("找不到程序所在目录")?.to_path_buf();
        let src = exe_dir.join(DLL_NAME);
        if !src.exists() {
            return Err(format!("{DLL_NAME} 不在 {} 里，请把它和 exe 放在同一个文件夹", exe_dir.display()).into());
        }
        let dir = install_dir();
        std::fs::create_dir_all(&dir)?;
        let dst = dir.join(DLL_NAME);
        // Frame Server may still hold an old copy; installing over it is fine
        // only when it is not loaded.
        if let Err(e) = std::fs::copy(&src, &dst) {
            if !dst.exists() {
                return Err(format!("复制 {DLL_NAME} 到 {} 失败: {e}", dir.display()).into());
            }
            println!("提示: 旧的 {DLL_NAME} 正在被系统使用，继续用旧文件（{e}）");
        }
        ManagedCameraManager::install_media_foundation_source(&dst)?;
        println!("已安装摄像头组件: {}", dst.display());
        println!("完成。现在可以直接双击 pico-cam-bridge.exe 运行。");
        pause();
        Ok(())
    }

    pub fn uninstall() -> Res {
        if !elevation::is_admin() {
            println!("需要管理员权限，正在请求授权…");
            elevation::run_self_elevated("uninstall")?;
            return Ok(());
        }
        let mgr = manager()?;
        for cam in mgr.list().unwrap_or_default() {
            match mgr.unregister(cam.id) {
                Ok(()) => println!("已删除摄像头: {}", cam.name),
                Err(e) => println!("删除摄像头 {} 失败: {e}", cam.name),
            }
        }
        match ManagedCameraManager::uninstall_media_foundation_source(false) {
            Ok(()) => println!("已卸载摄像头组件"),
            Err(e) => println!("卸载摄像头组件失败: {e}"),
        }
        if let Err(e) = std::fs::remove_dir_all(install_dir()) {
            println!("提示: {} 没能删除（{e}），重启电脑后可手动删除", install_dir().display());
        }
        pause();
        Ok(())
    }

    pub fn status() -> Res {
        match ManagedCameraManager::media_foundation_source() {
            Some(p) => println!("摄像头组件: {}{}", p.display(), if p.exists() { "" } else { "（文件不存在！）" }),
            None => println!("摄像头组件: 未安装"),
        }
        let cams = manager()?.list()?;
        if cams.is_empty() {
            println!("已注册的摄像头: 无");
        }
        for c in cams {
            println!("摄像头: {} id={} 状态={:?} 格式={:?}", c.name, c.id, c.health, c.pixel_formats);
        }
        println!("OBS 虚拟摄像机: {}", if ObsQueue::open().is_some() { "正在输出" } else { "未启动" });
        let path = Settings::file();
        match std::fs::read_to_string(&path) {
            Ok(text) => println!("\n设置文件 {}:\n{text}", path.display()),
            Err(_) => println!("\n还没有设置文件（{}）", path.display()),
        }
        pause();
        Ok(())
    }

    // ---------- run ----------

    fn ensure_camera(mgr: &ManagedCameraManager) -> Res<ManagedCameraId> {
        for cam in mgr.list()? {
            if cam.name == CAM_NAME {
                if cam.health == RegistrationHealth::Healthy {
                    return Ok(cam.id);
                }
                println!("摄像头注册已损坏，重新注册…");
                mgr.unregister(cam.id)?;
            }
        }
        let reg = MediaFoundationRegistration::new(CAM_NAME, default_format(), [PixelFormat::Nv12, PixelFormat::Yuy2, PixelFormat::I420]);
        let info = mgr.register(reg)?;
        println!("已注册摄像头 \"{CAM_NAME}\"（Windows 里显示为 \"{CAM_NAME} (Windows Virtual Camera)\" 一类的名字）");
        Ok(info.id)
    }

    /// Converts the bridge's NV12 frame into whatever the consumer picked.
    fn encode(nv12: &[u8], fmt: PixelFormat, out: &mut Vec<u8>) -> Res<()> {
        match fmt {
            PixelFormat::Nv12 => {
                out.clear();
                out.extend_from_slice(nv12);
            }
            PixelFormat::Yuy2 => {
                out.resize((WIDTH * HEIGHT * 2) as usize, 0);
                convert::nv12_to_yuy2(nv12, WIDTH, HEIGHT, out);
            }
            PixelFormat::I420 => {
                out.resize(convert::nv12_size(WIDTH, HEIGHT), 0);
                convert::nv12_to_i420(nv12, WIDTH, HEIGHT, out);
            }
            other => return Err(format!("使用方要求了不支持的格式 {other:?}").into()),
        }
        Ok(())
    }

    /// Test pattern shown while OBS is not running: grey background with a
    /// moving white bar, so the camera can be checked without OBS.
    fn test_pattern(frame: &mut [u8], t: f32) {
        let (w, h) = (WIDTH as usize, HEIGHT as usize);
        let bar = ((t * 0.5).fract() * w as f32) as usize;
        for y in 0..h {
            for x in 0..w {
                let on_bar = x >= bar && x < bar + 40;
                frame[y * w + x] = if on_bar { 235 } else { 60 + (y * 80 / h) as u8 };
            }
        }
        frame[w * h..].fill(128);
    }

    /// Where frames come from.
    enum Source {
        Obs { queue: Option<ObsQueue>, last_try: Instant, info: String },
        Scrcpy(ScrcpySource),
    }

    impl Source {
        /// Copies a new frame into `buf` if there is one.
        fn poll(&mut self, buf: &mut Vec<u8>) -> Option<(u32, u32)> {
            match self {
                Source::Obs { queue, last_try, info } => {
                    if queue.is_none() && last_try.elapsed() > Duration::from_millis(500) {
                        *last_try = Instant::now();
                        *queue = ObsQueue::open();
                        if queue.is_none() {
                            *info = "OBS 虚拟摄像机未启动".into();
                        }
                    }
                    match queue.as_mut()?.read_latest(buf) {
                        Read::Frame { width, height, interval_100ns } => {
                            let fps = if interval_100ns > 0 { 10_000_000.0 / interval_100ns as f64 } else { 0.0 };
                            *info = format!("OBS {width}x{height} {fps:.0}fps");
                            Some((width, height))
                        }
                        Read::NoNewFrame => None,
                        Read::Stopped => {
                            *queue = None; // release the mapping so OBS can restart
                            *info = "OBS 虚拟摄像机已停止".into();
                            None
                        }
                    }
                }
                Source::Scrcpy(s) => s.poll(buf),
            }
        }

        fn status(&self) -> String {
            match self {
                Source::Obs { info, .. } => info.clone(),
                Source::Scrcpy(s) => format!("手机 {}", s.status()),
            }
        }
    }

    fn open_source(cmd: &str, rest: &[String]) -> Res<Source> {
        let path = Settings::file();
        let mut settings = Settings::load(&path);
        match cmd {
            "obs" => settings.mode = Some(Mode::Obs),
            "scrcpy" => settings.mode = Some(Mode::Scrcpy),
            _ => {}
        }
        if !rest.is_empty() {
            settings.apply_args(rest)?;
            if settings.mode.is_none() {
                settings.mode = Some(Mode::Scrcpy);
            }
        }
        let mode = settings.mode.unwrap_or(if settings.resolve_scrcpy_dir().is_some() { Mode::Scrcpy } else { Mode::Obs });
        let source = match mode {
            Mode::Obs => {
                println!("画面来源: OBS 虚拟摄像机");
                Source::Obs {
                    queue: None,
                    last_try: Instant::now() - Duration::from_secs(10),
                    info: "等待 OBS…".into(),
                }
            }
            Mode::Scrcpy => {
                let dir = settings
                    .resolve_scrcpy_dir()
                    .ok_or_else(|| format!("找不到 scrcpy。第一次请用 --dir 指定 scrcpy 的解压目录，例如:\n  pico-cam-bridge scrcpy --dir D:\\tools\\scrcpy-win64-v5.0.1\n\n{HELP}"))?;
                settings.scrcpy_dir = Some(dir.clone());
                let opts = settings.scrcpy_options(dir);
                let version = opts.validate()?;
                println!(
                    "画面来源: 手机摄像头（scrcpy {version}，{} {}fps{}{}）",
                    opts.size,
                    opts.fps,
                    if opts.high_speed { "，高速模式" } else { "" },
                    opts.camera_id.as_ref().map(|c| format!("，摄像头 {c}")).unwrap_or_default()
                );
                println!("请确认手机已用 USB 连接并允许了 USB 调试。scrcpy 窗口和 OBS 都不需要再开。");
                Source::Scrcpy(ScrcpySource::start(opts, version))
            }
        };
        settings.mode = Some(mode);
        if let Err(e) = settings.save(&path) {
            println!("提示: 没能保存设置到 {}（{e}）", path.display());
        }
        Ok(source)
    }

    pub fn run(cmd: &str, rest: &[String]) -> Res {
        println!("PICO Cam Bridge —— 把手机摄像头 / OBS 画面变成 Windows 新接口摄像头");
        println!("关闭这个窗口即停止。\n");

        if !source_installed() {
            println!("首次使用，需要安装摄像头组件（会弹出管理员授权）…");
            let code = elevation::run_self_elevated("install")?;
            if code != 0 || !source_installed() {
                return Err("摄像头组件没有装好，请看管理员窗口里的报错".into());
            }
        }

        let mut source = open_source(cmd, rest)?;
        let mgr = manager()?;
        let id = ensure_camera(&mgr)?;
        let mut cam_fmt = default_format();
        let mut cam: VirtualCamera = mgr.open(id, cam_fmt)?;

        let mut src_buf: Vec<u8> = Vec::new();
        let mut bridge = vec![0u8; convert::nv12_size(WIDTH, HEIGHT)];
        let mut out: Vec<u8> = Vec::new();

        let started = Instant::now();
        let mut last_frame = Instant::now() - Duration::from_secs(10);
        let mut last_pattern = Instant::now() - Duration::from_secs(10);
        let mut last_report = Instant::now();
        let (mut frames_in, mut frames_out) = (0u32, 0u32);

        loop {
            // Follow the consumer's format choice.
            if let Some(req) = cam.requested_format() {
                println!("\n使用方选择了 {:?} 格式，切换中…", req.pixel_format);
                let _ = cam.close();
                cam = mgr.open(id, req)?;
                cam_fmt = req;
            }

            let mut have_frame = false;
            if let Some((width, height)) = source.poll(&mut src_buf) {
                frames_in += 1;
                last_frame = Instant::now();
                if width == WIDTH && height == HEIGHT {
                    bridge.copy_from_slice(&src_buf);
                } else {
                    convert::scale_nv12(&src_buf, width, height, &mut bridge, WIDTH, HEIGHT);
                }
                have_frame = true;
            } else if last_frame.elapsed() > Duration::from_secs(1) && last_pattern.elapsed() >= Duration::from_millis(1000 / FPS as u64) {
                // No live image: show the test pattern so the camera is visibly alive.
                last_pattern = Instant::now();
                test_pattern(&mut bridge, started.elapsed().as_secs_f32());
                have_frame = true;
            }

            if have_frame {
                encode(&bridge, cam_fmt.pixel_format, &mut out)?;
                match cam.write_host(&out) {
                    Ok(WriteStatus::Written) => frames_out += 1,
                    Ok(_) => {}
                    Err(e) => {
                        println!("\n写入摄像头出错: {e}，1 秒后重连…");
                        std::thread::sleep(Duration::from_secs(1));
                        let _ = cam.close();
                        cam = mgr.open(id, cam_fmt)?;
                    }
                }
            } else {
                std::thread::sleep(Duration::from_millis(1));
            }

            if last_report.elapsed() >= Duration::from_secs(2) {
                let secs = last_report.elapsed().as_secs_f32();
                let consumer = if cam.is_ready().unwrap_or(false) { "有程序正在使用" } else { "暂无程序使用" };
                let live = if last_frame.elapsed() > Duration::from_secs(1) { "（无画面，输出测试图）" } else { "" };
                print!(
                    "\r{}{live} | 收 {:.0} 帧/秒 | 发 {:.0} 帧/秒 | 摄像头: {consumer} ({:?})        ",
                    source.status(),
                    frames_in as f32 / secs,
                    frames_out as f32 / secs,
                    cam_fmt.pixel_format
                );
                let _ = std::io::stdout().flush();
                frames_in = 0;
                frames_out = 0;
                last_report = Instant::now();
            }
        }
    }

    mod elevation {
        use core::mem::{size_of, zeroed};

        use windows_sys::Win32::Foundation::CloseHandle;
        use windows_sys::Win32::System::Threading::{GetExitCodeProcess, INFINITE, WaitForSingleObject};
        use windows_sys::Win32::UI::Shell::{IsUserAnAdmin, SEE_MASK_NOCLOSEPROCESS, SHELLEXECUTEINFOW, ShellExecuteExW};
        use windows_sys::Win32::UI::WindowsAndMessaging::SW_SHOWNORMAL;

        pub fn is_admin() -> bool {
            // SAFETY: no arguments.
            unsafe { IsUserAnAdmin() != 0 }
        }

        fn wide(s: &str) -> Vec<u16> {
            s.encode_utf16().chain(Some(0)).collect()
        }

        /// Starts this exe elevated with `arg`, waits, returns its exit code.
        pub fn run_self_elevated(arg: &str) -> Result<u32, Box<dyn std::error::Error>> {
            let exe = std::env::current_exe()?;
            let (verb, file, params) = (wide("runas"), wide(&exe.to_string_lossy()), wide(arg));
            // SAFETY: zeroed SHELLEXECUTEINFOW is valid; strings outlive the call.
            let mut info: SHELLEXECUTEINFOW = unsafe { zeroed() };
            info.cbSize = size_of::<SHELLEXECUTEINFOW>() as u32;
            info.fMask = SEE_MASK_NOCLOSEPROCESS;
            info.lpVerb = verb.as_ptr();
            info.lpFile = file.as_ptr();
            info.lpParameters = params.as_ptr();
            info.nShow = SW_SHOWNORMAL;
            // SAFETY: `info` is fully initialised for ShellExecuteExW.
            if unsafe { ShellExecuteExW(&mut info) } == 0 || info.hProcess.is_null() {
                return Err("没有获得管理员授权".into());
            }
            let mut code = 1u32;
            // SAFETY: hProcess is a live process handle we own.
            unsafe {
                WaitForSingleObject(info.hProcess, INFINITE);
                GetExitCodeProcess(info.hProcess, &mut code);
                CloseHandle(info.hProcess);
            }
            Ok(code)
        }
    }
}
