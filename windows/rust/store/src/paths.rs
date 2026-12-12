use std::env;
use std::ffi::OsString;
use std::path::{Path, PathBuf};

/// Resolve only the location. The desktop instance lock must be acquired
/// before reading or migrating the inbox. The legacy override keeps isolated
/// Windows installs and Java QA profiles in the same data directory.
pub fn data_directory() -> Result<PathBuf, String> {
    resolve(env::args_os().skip(1), |name| env::var_os(name))
}

fn resolve(
    args: impl IntoIterator<Item = OsString>,
    lookup: impl Fn(&str) -> Option<OsString>,
) -> Result<PathBuf, String> {
    let mut args = args.into_iter();
    while let Some(arg) = args.next() {
        if arg == "--" {
            break;
        }
        if arg == "--data-dir" {
            return explicit(args.next().ok_or("缺少数据目录。")?);
        }
        for flag in ["-Deasyddl.data=", "--data-dir="] {
            if arg.as_encoded_bytes().starts_with(flag.as_bytes()) {
                let value = arg.to_str().ok_or("无法识别指定的数据目录。")?;
                return explicit(value[flag.len()..].into());
            }
        }
    }
    if let Some(path) = lookup("EASYDDL_DATA") {
        return explicit(path);
    }
    if let Some(appdata) = lookup("LOCALAPPDATA").filter(|s| !s.is_empty()) {
        return Ok(Path::new(&appdata).join("EasyDdl"));
    }
    let home = lookup("USERPROFILE")
        .filter(|s| !s.is_empty())
        .or_else(|| lookup("HOME").filter(|s| !s.is_empty()))
        .ok_or("无法确定本机数据目录。")?;
    Ok(Path::new(&home).join(".easyddl"))
}

fn explicit(path: OsString) -> Result<PathBuf, String> {
    if path.is_empty() {
        return Err("数据目录不能为空。".into());
    }
    Ok(PathBuf::from(path))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn path(args: &[&str], env: &[(&str, &str)]) -> Result<PathBuf, String> {
        resolve(args.iter().map(OsString::from), |key| {
            env.iter()
                .find(|(k, _)| *k == key)
                .map(|(_, v)| OsString::from(v))
        })
    }

    #[test]
    fn old_java_path_and_isolated_overrides_precede_default() {
        let env = [
            ("EASYDDL_DATA", "custom"),
            ("LOCALAPPDATA", "local"),
            ("USERPROFILE", "profile"),
        ];
        assert_eq!(
            path(&["-Deasyddl.data=测试 目录"], &env).unwrap(),
            Path::new("测试 目录")
        );
        assert_eq!(
            path(&["--data-dir", "offline"], &env).unwrap(),
            Path::new("offline")
        );
        assert_eq!(path(&["--data-dir=qa"], &env).unwrap(), Path::new("qa"));
        assert_eq!(path(&[], &env).unwrap(), Path::new("custom"));
        assert_eq!(
            path(&[], &env[1..]).unwrap(),
            Path::new("local").join("EasyDdl")
        );
        assert_eq!(
            path(&[], &env[2..]).unwrap(),
            Path::new("profile").join(".easyddl")
        );
        assert!(path(&[], &[]).is_err());
        assert!(path(&["--data-dir"], &env).is_err());
        assert!(path(&["--data-dir="], &env).is_err());
        assert!(path(&[], &[("EASYDDL_DATA", ""), ("LOCALAPPDATA", "local")]).is_err());
    }
}
