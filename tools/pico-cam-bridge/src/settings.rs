//! Command-line options plus a small `key=value` settings file next to the
//! exe, so that after the first `scrcpy --dir ...` a double-click is enough.

use std::path::{Path, PathBuf};

use crate::scrcpy;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Mode {
    Obs,
    Scrcpy,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Settings {
    pub mode: Option<Mode>,
    pub scrcpy_dir: Option<PathBuf>,
    pub camera_id: Option<String>,
    pub size: String,
    pub fps: u32,
    pub high_speed: bool,
    pub orientation: Option<String>,
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            mode: None,
            scrcpy_dir: None,
            camera_id: None,
            size: "1280x720".into(),
            fps: 30,
            high_speed: false,
            orientation: None,
        }
    }
}

pub const HELP: &str = "\
用法:
  pico-cam-bridge                 按上次的设置运行（双击就是这个）
  pico-cam-bridge scrcpy [选项]   直接从 USB 连接的安卓手机摄像头取画面
  pico-cam-bridge obs             从 OBS 虚拟摄像机取画面
  pico-cam-bridge status          查看安装和注册情况
  pico-cam-bridge install         （管理员）安装摄像头组件
  pico-cam-bridge uninstall       （管理员）删除摄像头和组件

scrcpy 选项（会被记住）:
  --dir <文件夹>        scrcpy 的解压目录（里面有 scrcpy.exe、adb.exe、scrcpy-server）
  --camera-id <N>       手机摄像头编号（scrcpy --list-cameras 可查），默认由 scrcpy 选
  --size <宽x高>        默认 1280x720
  --fps <N>             默认 30
  --high-speed          高速模式（配合 --fps 120，延迟更低，画面偏暗）
  --normal-speed        关闭高速模式
  --orientation <角度>  画面旋转: 0 / 90 / 180 / 270";

impl Settings {
    pub fn file() -> PathBuf {
        std::env::current_exe()
            .ok()
            .and_then(|p| p.parent().map(Path::to_path_buf))
            .unwrap_or_default()
            .join("pico-cam-bridge.cfg")
    }

    pub fn load(path: &Path) -> Self {
        let mut s = Self::default();
        let Ok(text) = std::fs::read_to_string(path) else { return s };
        for line in text.lines() {
            let Some((k, v)) = line.split_once('=') else { continue };
            let v = v.trim().to_string();
            match k.trim() {
                "mode" => {
                    s.mode = match v.as_str() {
                        "obs" => Some(Mode::Obs),
                        "scrcpy" => Some(Mode::Scrcpy),
                        _ => None,
                    }
                }
                "scrcpy_dir" if !v.is_empty() => s.scrcpy_dir = Some(PathBuf::from(v)),
                "camera_id" if !v.is_empty() => s.camera_id = Some(v),
                "size" if !v.is_empty() => s.size = v,
                "fps" => s.fps = v.parse().unwrap_or(s.fps),
                "high_speed" => s.high_speed = v == "true",
                "orientation" if !v.is_empty() => s.orientation = Some(v),
                _ => {}
            }
        }
        s
    }

    pub fn save(&self, path: &Path) -> std::io::Result<()> {
        let mode = match self.mode {
            Some(Mode::Obs) => "obs",
            Some(Mode::Scrcpy) => "scrcpy",
            None => "",
        };
        let opt = |o: &Option<String>| o.clone().unwrap_or_default();
        let text = format!(
            "mode={mode}\nscrcpy_dir={}\ncamera_id={}\nsize={}\nfps={}\nhigh_speed={}\norientation={}\n",
            self.scrcpy_dir.as_ref().map(|p| p.display().to_string()).unwrap_or_default(),
            opt(&self.camera_id),
            self.size,
            self.fps,
            self.high_speed,
            opt(&self.orientation),
        );
        std::fs::write(path, text)
    }

    /// Applies `--key value` options.
    pub fn apply_args(&mut self, args: &[String]) -> Result<(), String> {
        let mut it = args.iter();
        while let Some(a) = it.next() {
            let mut val = || it.next().cloned().ok_or_else(|| format!("{a} 后面缺少值"));
            match a.as_str() {
                "--dir" => self.scrcpy_dir = Some(PathBuf::from(val()?)),
                "--camera-id" => self.camera_id = Some(val()?),
                "--size" => {
                    let v = val()?.replace('×', "x");
                    let ok = v.split_once('x').is_some_and(|(w, h)| w.parse::<u32>().is_ok() && h.parse::<u32>().is_ok());
                    if !ok {
                        return Err(format!("--size 格式应为 宽x高，例如 1280x720，收到 {v}"));
                    }
                    self.size = v;
                }
                "--fps" => self.fps = val()?.parse().map_err(|_| "--fps 需要一个数字".to_string())?,
                "--high-speed" => self.high_speed = true,
                "--normal-speed" => self.high_speed = false,
                "--orientation" => self.orientation = Some(val()?),
                other => return Err(format!("不认识的选项 {other}\n\n{HELP}")),
            }
        }
        Ok(())
    }

    /// scrcpy folder from the settings, else the first `scrcpy.exe` on PATH.
    pub fn resolve_scrcpy_dir(&self) -> Option<PathBuf> {
        if let Some(d) = &self.scrcpy_dir {
            return Some(d.clone());
        }
        let exe = if cfg!(windows) { "scrcpy.exe" } else { "scrcpy" };
        std::env::split_paths(&std::env::var_os("PATH")?).find(|d| d.join(exe).is_file())
    }

    pub fn scrcpy_options(&self, dir: PathBuf) -> scrcpy::Options {
        scrcpy::Options {
            dir,
            camera_id: self.camera_id.clone(),
            size: self.size.clone(),
            fps: self.fps,
            high_speed: self.high_speed,
            orientation: self.orientation.clone(),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn roundtrip_file() {
        let dir = std::env::temp_dir().join(format!("pcb-test-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let path = dir.join("x.cfg");
        let mut s = Settings::default();
        s.mode = Some(Mode::Scrcpy);
        s.apply_args(&["--dir".into(), r"D:\tools\scrcpy".into(), "--fps".into(), "120".into(), "--high-speed".into()]).unwrap();
        s.save(&path).unwrap();
        assert_eq!(Settings::load(&path), s);
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn size_accepts_multiplication_sign() {
        let mut s = Settings::default();
        s.apply_args(&["--size".into(), "1920×1080".into()]).unwrap();
        assert_eq!(s.size, "1920x1080");
        assert!(s.apply_args(&["--size".into(), "big".into()]).is_err());
    }
}
