//! Minimal scrcpy client: runs the scrcpy server on a USB-connected Android
//! phone with the camera as video source, reads the H.264 stream over an adb
//! forward tunnel and decodes it to NV12 on a background thread.
//!
//! Protocol (scrcpy 5.x server, see doc/develop.md "Standalone server"):
//! `send_device_meta=false send_stream_meta=false` leaves, after the one
//! dummy byte of a forward tunnel, a sequence of packets
//! `[u64 BE pts|flags][u32 BE size][size bytes]`. Flag bit 62 marks config
//! packets (SPS/PPS). Each media packet is one complete access unit, so it
//! can be decoded immediately without waiting for the next start code.

use std::io::{BufRead, BufReader, ErrorKind, Read};
use std::net::{Ipv4Addr, SocketAddr, TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use openh264::decoder::Decoder;
use openh264::formats::YUVSource;

use crate::convert;

const PACKET_FLAG_CONFIG: u64 = 1 << 62;
const DEVICE_JAR: &str = "/data/local/tmp/pico-cam-bridge-server.jar";

#[derive(Clone, Debug)]
pub struct Options {
    /// Folder of the scrcpy Windows release (scrcpy.exe, adb.exe, scrcpy-server).
    pub dir: PathBuf,
    pub camera_id: Option<String>,
    pub size: String,
    pub fps: u32,
    pub high_speed: bool,
    pub orientation: Option<String>,
}

impl Options {
    fn adb(&self) -> PathBuf {
        let exe = if cfg!(windows) { "adb.exe" } else { "adb" };
        self.dir.join(exe)
    }
    fn scrcpy(&self) -> PathBuf {
        let exe = if cfg!(windows) { "scrcpy.exe" } else { "scrcpy" };
        self.dir.join(exe)
    }
    fn server(&self) -> PathBuf {
        self.dir.join("scrcpy-server")
    }

    /// Checks the folder and returns the server version string.
    pub fn validate(&self) -> Result<String, String> {
        for p in [self.adb(), self.scrcpy(), self.server()] {
            if !p.exists() {
                return Err(format!("scrcpy 文件夹里缺少 {}（文件夹: {}）", p.file_name().unwrap_or_default().to_string_lossy(), self.dir.display()));
            }
        }
        server_version(&self.scrcpy())
    }

    /// Server arguments after the version string.
    pub fn server_args(&self, scid: u32) -> Vec<String> {
        let mut args = vec![
            format!("scid={scid:08x}"),
            "log_level=info".into(),
            "tunnel_forward=true".into(),
            "audio=false".into(),
            "control=false".into(),
            "cleanup=true".into(),
            "video_codec=h264".into(),
            "video_source=camera".into(),
            format!("camera_size={}", self.size),
            format!("camera_fps={}", self.fps),
            "send_device_meta=false".into(),
            "send_stream_meta=false".into(),
            "send_frame_meta=true".into(),
        ];
        if self.high_speed {
            args.push("camera_high_speed=true".into());
        }
        if let Some(id) = &self.camera_id {
            args.push(format!("camera_id={id}"));
        }
        if let Some(o) = &self.orientation {
            args.push(format!("capture_orientation={o}"));
        }
        args
    }
}

/// Parses `scrcpy --version` ("scrcpy 5.0.1 <https://...>").
fn server_version(scrcpy: &Path) -> Result<String, String> {
    let out = Command::new(scrcpy).arg("--version").output().map_err(|e| format!("运行 scrcpy --version 失败: {e}"))?;
    let text = String::from_utf8_lossy(&out.stdout);
    parse_version(&text).ok_or_else(|| format!("看不懂 scrcpy --version 的输出: {}", text.lines().next().unwrap_or("")))
}

pub fn parse_version(text: &str) -> Option<String> {
    let first = text.lines().next()?;
    let mut words = first.split_whitespace();
    (words.next()? == "scrcpy").then_some(())?;
    let v = words.next()?;
    v.chars().next()?.is_ascii_digit().then(|| v.to_string())
}

/// Splits one frame-meta header.
pub fn parse_header(h: &[u8; 12]) -> (u64, usize) {
    let pts_flags = u64::from_be_bytes(h[..8].try_into().unwrap());
    let size = u32::from_be_bytes(h[8..].try_into().unwrap()) as usize;
    (pts_flags, size)
}

#[derive(Default)]
pub struct Latest {
    pub seq: u64,
    pub width: u32,
    pub height: u32,
    pub nv12: Vec<u8>,
    pub status: String,
}

pub struct ScrcpySource {
    shared: Arc<Mutex<Latest>>,
    stop: Arc<AtomicBool>,
    worker: Option<JoinHandle<()>>,
    last_seq: u64,
}

impl ScrcpySource {
    pub fn start(opts: Options, version: String) -> Self {
        let shared = Arc::new(Mutex::new(Latest {
            status: "正在连接手机…".into(),
            ..Default::default()
        }));
        let stop = Arc::new(AtomicBool::new(false));
        let worker = {
            let (shared, stop) = (shared.clone(), stop.clone());
            std::thread::spawn(move || worker(opts, version, shared, stop))
        };
        Self {
            shared,
            stop,
            worker: Some(worker),
            last_seq: 0,
        }
    }

    /// Copies the newest decoded frame into `out`; returns its size if new.
    pub fn poll(&mut self, out: &mut Vec<u8>) -> Option<(u32, u32)> {
        let latest = self.shared.lock().ok()?;
        if latest.seq == self.last_seq || latest.nv12.is_empty() {
            return None;
        }
        self.last_seq = latest.seq;
        out.clear();
        out.extend_from_slice(&latest.nv12);
        Some((latest.width, latest.height))
    }

    pub fn status(&self) -> String {
        self.shared.lock().map(|l| l.status.clone()).unwrap_or_default()
    }
}

impl Drop for ScrcpySource {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::SeqCst);
        if let Some(w) = self.worker.take() {
            let _ = w.join();
        }
    }
}

fn set_status(shared: &Mutex<Latest>, s: impl Into<String>) {
    if let Ok(mut l) = shared.lock() {
        l.status = s.into();
    }
}

fn worker(opts: Options, version: String, shared: Arc<Mutex<Latest>>, stop: Arc<AtomicBool>) {
    while !stop.load(Ordering::SeqCst) {
        match session(&opts, &version, &shared, &stop) {
            Ok(()) => {}
            Err(e) => {
                println!("\n[scrcpy] {e}，2 秒后重试…");
                set_status(&shared, format!("断开: {e}"));
            }
        }
        let until = Instant::now() + Duration::from_secs(2);
        while Instant::now() < until && !stop.load(Ordering::SeqCst) {
            std::thread::sleep(Duration::from_millis(100));
        }
    }
}

/// Kills the server and removes the tunnel however a session ends.
struct SessionGuard {
    adb: PathBuf,
    port: u16,
    child: Option<Child>,
}

impl Drop for SessionGuard {
    fn drop(&mut self) {
        if let Some(mut c) = self.child.take() {
            let _ = c.kill();
            let _ = c.wait();
        }
        let _ = Command::new(&self.adb).args(["-d", "forward", "--remove", &format!("tcp:{}", self.port)]).output();
    }
}

fn adb(adb: &Path, args: &[&str]) -> Result<(), String> {
    let out = Command::new(adb).arg("-d").args(args).output().map_err(|e| format!("运行 adb 失败: {e}"))?;
    if out.status.success() {
        Ok(())
    } else {
        let msg = String::from_utf8_lossy(&out.stderr);
        Err(format!("adb {} 失败: {}", args.first().unwrap_or(&""), msg.trim()))
    }
}

fn free_port() -> Result<u16, String> {
    let l = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).map_err(|e| e.to_string())?;
    Ok(l.local_addr().map_err(|e| e.to_string())?.port())
}

fn session(opts: &Options, version: &str, shared: &Mutex<Latest>, stop: &AtomicBool) -> Result<(), String> {
    let adb_path = opts.adb();
    set_status(shared, "上传服务端到手机…");
    adb(&adb_path, &["push", &opts.server().to_string_lossy(), DEVICE_JAR])?;

    let nanos = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.subsec_nanos()).unwrap_or(0);
    let scid = (std::process::id().rotate_left(16) ^ nanos) & 0x7fff_ffff;
    let port = free_port()?;
    adb(&adb_path, &["forward", &format!("tcp:{port}"), &format!("localabstract:scrcpy_{scid:08x}")])?;
    let mut guard = SessionGuard {
        adb: adb_path.clone(),
        port,
        child: None,
    };

    let mut cmd = Command::new(&adb_path);
    cmd.args(["-d", "shell", &format!("CLASSPATH={DEVICE_JAR}"), "app_process", "/", "com.genymobile.scrcpy.Server", version]);
    cmd.args(opts.server_args(scid));
    cmd.stdin(Stdio::null()).stdout(Stdio::piped()).stderr(Stdio::piped());
    let mut child = cmd.spawn().map_err(|e| format!("启动手机端服务失败: {e}"))?;
    for pipe in [child.stdout.take().map(|p| Box::new(p) as Box<dyn Read + Send>), child.stderr.take().map(|p| Box::new(p) as Box<dyn Read + Send>)]
        .into_iter()
        .flatten()
    {
        std::thread::spawn(move || {
            for line in BufReader::new(pipe).lines().map_while(Result::ok) {
                if !line.trim().is_empty() {
                    println!("\n[手机] {line}");
                }
            }
        });
    }
    guard.child = Some(child);

    set_status(shared, "等待手机端服务启动…");
    let mut stream = connect(port, stop, &mut guard)?;
    set_status(shared, "已连接，等待画面…");

    let mut decoder = Decoder::new().map_err(|e| format!("创建解码器失败: {e}"))?;
    let mut header = [0u8; 12];
    let mut packet = Vec::new();
    let mut nv12 = Vec::new();
    let (mut frames, mut window_start) = (0u32, Instant::now());
    loop {
        if !read_full(&mut stream, &mut header, stop)? {
            return Ok(()); // stopping
        }
        let (pts_flags, size) = parse_header(&header);
        if size == 0 || size > 16 * 1024 * 1024 {
            return Err(format!("数据包大小异常: {size}"));
        }
        packet.resize(size, 0);
        if !read_full(&mut stream, &mut packet, stop)? {
            return Ok(());
        }
        let decoded = decoder.decode(&packet).map_err(|e| format!("解码失败: {e}"))?;
        if pts_flags & PACKET_FLAG_CONFIG != 0 {
            continue;
        }
        let Some(yuv) = decoded else { continue };
        let (w, h) = yuv.dimensions();
        let (w, h) = ((w & !1) as u32, (h & !1) as u32);
        let (ys, us, vs) = yuv.strides();
        nv12.resize(convert::nv12_size(w, h), 0);
        convert::i420_strided_to_nv12(yuv.y(), yuv.u(), yuv.v(), ys, us, vs, w, h, &mut nv12);

        frames += 1;
        let elapsed = window_start.elapsed();
        let mut latest = shared.lock().map_err(|_| "内部锁错误".to_string())?;
        std::mem::swap(&mut latest.nv12, &mut nv12);
        latest.width = w;
        latest.height = h;
        latest.seq += 1;
        if elapsed >= Duration::from_secs(2) {
            latest.status = format!("{w}x{h} {:.0} 帧/秒", frames as f32 / elapsed.as_secs_f32());
            frames = 0;
            window_start = Instant::now();
        } else if latest.seq == 1 {
            latest.status = format!("{w}x{h}");
        }
    }
}

/// Connects through the adb tunnel. adb accepts the TCP connection even
/// before the device listens, so a connection only counts once the server's
/// dummy byte arrives.
fn connect(port: u16, stop: &AtomicBool, guard: &mut SessionGuard) -> Result<TcpStream, String> {
    let addr = SocketAddr::from((Ipv4Addr::LOCALHOST, port));
    let deadline = Instant::now() + Duration::from_secs(15);
    while Instant::now() < deadline {
        if stop.load(Ordering::SeqCst) {
            return Err("已停止".into());
        }
        if let Some(c) = guard.child.as_mut()
            && let Ok(Some(status)) = c.try_wait()
        {
            return Err(format!("手机端服务退出了（{status}），看上面 [手机] 开头的报错"));
        }
        if let Ok(mut s) = TcpStream::connect_timeout(&addr, Duration::from_secs(1)) {
            let _ = s.set_nodelay(true);
            let _ = s.set_read_timeout(Some(Duration::from_millis(500)));
            let mut dummy = [0u8; 1];
            if let Ok(1) = s.read(&mut dummy) {
                return Ok(s);
            } // else: the device is not listening yet
        }
        std::thread::sleep(Duration::from_millis(100));
    }
    Err("15 秒内没连上手机端服务".into())
}

/// Reads exactly `buf.len()` bytes. Returns Ok(false) if asked to stop.
fn read_full(s: &mut TcpStream, buf: &mut [u8], stop: &AtomicBool) -> Result<bool, String> {
    let mut filled = 0;
    while filled < buf.len() {
        if stop.load(Ordering::SeqCst) {
            return Ok(false);
        }
        match s.read(&mut buf[filled..]) {
            Ok(0) => return Err("手机端断开了连接".into()),
            Ok(n) => filled += n,
            Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut | ErrorKind::Interrupted) => {}
            Err(e) => return Err(format!("读取失败: {e}")),
        }
    }
    Ok(true)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn version_line() {
        assert_eq!(parse_version("scrcpy 5.0.1 <https://github.com/Genymobile/scrcpy>\n\nDependencies"), Some("5.0.1".into()));
        assert_eq!(parse_version("something else"), None);
    }

    #[test]
    fn header_fields() {
        let mut h = [0u8; 12];
        h[..8].copy_from_slice(&(PACKET_FLAG_CONFIG | 5).to_be_bytes());
        h[8..].copy_from_slice(&1234u32.to_be_bytes());
        let (flags, size) = parse_header(&h);
        assert!(flags & PACKET_FLAG_CONFIG != 0);
        assert_eq!(size, 1234);
    }

    #[test]
    fn server_args_contain_camera_options() {
        let o = Options {
            dir: PathBuf::from("x"),
            camera_id: Some("0".into()),
            size: "1280x720".into(),
            fps: 120,
            high_speed: true,
            orientation: None,
        };
        let a = o.server_args(0xab);
        assert!(a.contains(&"scid=000000ab".to_string()));
        assert!(a.contains(&"camera_high_speed=true".to_string()));
        assert!(a.contains(&"send_stream_meta=false".to_string()));
    }
}
