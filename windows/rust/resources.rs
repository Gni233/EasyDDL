//! Shared by the desktop and the on-demand WebView/notification bridge.
//! Windows SDK resources are built here so a plain cargo build produces a
//! correctly styled, DPI-aware application, not just the release installer.
use sha2::{Digest, Sha256};
use std::{
    env, fs,
    path::{Path, PathBuf},
    process::Command,
};

const SCRIPTS: &[&str] = &[
    "chaoxing-assignments.js",
    "chaoxing-courses.js",
    "chaoxing-local-draft.js",
    "chaoxing-work-detail.js",
    "chaoxing-work-previews.js",
];

fn compiler() -> PathBuf {
    for name in ["EASYDDL_RC", "RC"] {
        if let Some(path) = env::var_os(name).map(PathBuf::from).filter(|v| v.is_file()) {
            return path;
        }
    }
    let mut roots = vec![];
    if let Some(sdk) = env::var_os("WindowsSdkDir") {
        roots.push(PathBuf::from(sdk));
    }
    if let Some(programs) = env::var_os("ProgramFiles(x86)") {
        roots.push(PathBuf::from(programs).join("Windows Kits/10"));
    }
    let host = if env::var("HOST").unwrap_or_default().starts_with("aarch64-") {
        "arm64"
    } else {
        "x64"
    };
    for sdk in roots {
        let mut rc: Vec<_> = fs::read_dir(sdk.join("bin"))
            .into_iter()
            .flatten()
            .flatten()
            .map(|e| e.path().join(host).join("rc.exe"))
            .filter(|p| p.is_file())
            .collect();
        rc.sort();
        if let Some(p) = rc.pop() {
            return p;
        }
    }
    "rc.exe".into()
}

fn track(path: &Path) {
    println!("cargo:rerun-if-changed={}", path.display());
}

fn main() {
    if env::var("CARGO_CFG_TARGET_OS").as_deref() != Ok("windows") {
        return;
    }
    for name in ["EASYDDL_RC", "RC", "WindowsSdkDir"] {
        println!("cargo:rerun-if-env-changed={name}");
    }
    let output = PathBuf::from(env::var_os("OUT_DIR").unwrap());
    let project = PathBuf::from(env::var_os("CARGO_MANIFEST_DIR").unwrap());
    let win = project.parent().unwrap();
    let core = win.join("../../core/src/main/assets");
    let mut sums = String::new();
    for script in SCRIPTS {
        let source = core.join(script);
        track(&source);
        let hash = Sha256::digest(fs::read(source).expect("read course script"));
        sums.push_str(&format!("{hash:x}  {script}\n"));
    }
    fs::write(output.join("scripts.sha256"), sums.as_bytes()).unwrap();
    for name in ["app.manifest", "EasyDDL.ico"] {
        let source = win.join("assets").join(name);
        track(&source);
        fs::copy(source, output.join(name)).unwrap();
    }
    // Embed readable third-party notices without adding a new portable ZIP
    // entry: the 0.6.1 updater deliberately accepts exactly seven files.
    let notices = win.join("../THIRD-PARTY-NOTICES.txt");
    track(&notices);
    fs::copy(notices, output.join("THIRD-PARTY-NOTICES.txt")).unwrap();
    track(&win.join("resources.rs"));
    let version = env!("CARGO_PKG_VERSION");
    let parts = version
        .split('.')
        .map(|s| s.parse::<u16>().unwrap().to_string())
        .collect::<Vec<_>>();
    assert_eq!(parts.len(), 3);
    let numeric = parts.join(",");
    let name = match env!("CARGO_PKG_NAME") {
        "easyddl-desktop" => "EasyDDL",
        "easyddl-bridge" => "EasyDDLBridge",
        n => panic!("unknown binary {n}"),
    };

    // Use local filenames so SDK tools do not need to round-trip the
    // developer's Unicode directory through the system ANSI code page.
    let rc = format!(
        r#"
#pragma code_page(65001)
LANGUAGE 0,0
1 ICON "EasyDDL.ico"
1 24 "app.manifest"
1421 RCDATA "scripts.sha256"
1422 RCDATA "THIRD-PARTY-NOTICES.txt"
1 VERSIONINFO
 FILEVERSION {numeric},0
 PRODUCTVERSION {numeric},0
 FILEFLAGSMASK 0x3FL
 FILEFLAGS 0x0L
 FILEOS 0x40004L
 FILETYPE 0x1L
 FILESUBTYPE 0x0L
BEGIN
  BLOCK "StringFileInfo"
  BEGIN
    BLOCK "040904B0"
    BEGIN
      VALUE "CompanyName", "EasyDDL\0"
      VALUE "FileDescription", "{name}\0"
      VALUE "FileVersion", "{version}.0\0"
      VALUE "InternalName", "{name}\0"
      VALUE "OriginalFilename", "{name}.exe\0"
      VALUE "ProductName", "EasyDDL\0"
      VALUE "ProductVersion", "{version}.0\0"
    END
  END
  BLOCK "VarFileInfo"
  BEGIN
    VALUE "Translation", 0x409, 1200
  END
END
"#
    );
    fs::write(output.join("windows.rc"), rc).unwrap();
    let result = Command::new(compiler())
        .current_dir(&output)
        .args(["/nologo", "/fo", "easyddl.res", "windows.rc"])
        .status()
        .expect("Windows SDK rc.exe");
    assert!(result.success(), "failed to build Windows resource");
    println!("cargo:rustc-link-arg-bins=/MANIFEST:NO");
    println!(
        "cargo:rustc-link-arg-bins={}",
        output.join("easyddl.res").display()
    );
}
