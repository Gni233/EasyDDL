//! Synthetic bytes and a per-test temporary directory only. Never read an
//! EasyDDL profile or any installed application's files.

use super::*;
use crate::{
    protect, read_draft, read_key, read_protected_text, unprotect, write_key, write_protected,
};
use std::{fs, os::windows::fs::OpenOptionsExt, path::PathBuf};
use windows::core::GUID;

struct Fixture(PathBuf);

impl Fixture {
    fn new() -> Self {
        let dir = std::env::temp_dir().join(format!(
            "easyddl-osbridge-{:032x}",
            GUID::new().unwrap().to_u128()
        ));
        fs::create_dir(&dir).unwrap();
        Self(dir.join("隔离目录").join("test.dpapi"))
    }

    fn call(&self, command: &str, mut input: &[u8]) -> (i32, Vec<u8>) {
        let args = [command.into(), self.0.to_str().unwrap().to_owned()];
        let mut output = Vec::new();
        let code = dispatch(&args, &mut input, &mut output).unwrap();
        (code, output)
    }
}

impl Drop for Fixture {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.0);
        let _ = fs::remove_dir(self.0.parent().unwrap());
        let _ = fs::remove_dir(self.0.parent().unwrap().parent().unwrap());
    }
}

#[test]
fn dpapi_draft_can_be_created_and_atomically_replaced_past_max_path() {
    use std::os::windows::ffi::OsStrExt;

    let fixture = Fixture::new();
    let root = fixture.0.parent().unwrap().parent().unwrap();
    let one = root.join(format!("manual-{}", "a".repeat(120)));
    let two = one.join(format!("\u{8bfe}\u{7a0b}-{}", "b".repeat(120)));
    let final_path = two.join("sample.dpapi");
    assert!(final_path.as_os_str().encode_wide().count() >= 260);

    let results = (|| -> Result<_, String> {
        let absent = read_draft(&final_path)?;
        crate::write_draft(&final_path, "synthetic first draft")?;
        let initial = read_draft(&final_path)?;
        crate::write_draft(&final_path, "synthetic revised draft")?;
        let revised = read_draft(&final_path)?;
        Ok((absent, initial, revised, fs::read_dir(&two).unwrap().count()))
    })();
    let _ = fs::remove_file(&final_path);
    let _ = fs::remove_dir(&two);
    let _ = fs::remove_dir(&one);

    let (absent, initial, revised, files) = results.unwrap();
    assert_eq!(absent, "");
    assert_eq!(initial, "synthetic first draft");
    assert_eq!(revised, "synthetic revised draft");
    assert_eq!(files, 1, "temporary rename files must not remain");
}

#[test]
fn foreign_commands_leave_streams_untouched_and_invalid_arity_is_usage() {
    let mut output = Vec::new();
    let mut input = b"unchanged".as_slice();
    for command in ["course-media", "chat-open", "editor-drafts-read"] {
        assert_eq!(dispatch(&[command.into()], &mut input, &mut output), None);
    }
    for command in ["key-read", "key-write", "draft-read", "draft-write"] {
        assert_eq!(
            dispatch(&[command.into()], &mut input, &mut output),
            Some(2)
        );
    }
    assert_eq!(
        dispatch(
            &["ui-animations".into(), "extra".into()],
            &mut input,
            &mut output
        ),
        Some(2)
    );
    assert_eq!(input, b"unchanged");
    assert!(output.is_empty());
}

#[test]
fn animation_results_use_crlf_and_do_not_assume_success() {
    for (value, code, line) in [
        (Some(true), 0, "1\r\n"),
        (Some(false), 0, "0\r\n"),
        (None, 1, ""),
    ] {
        let mut bytes = Vec::new();
        assert_eq!(report_animations(value, &mut bytes), code);
        assert_eq!(bytes, line.as_bytes());
    }
}

#[test]
fn oversized_key_is_drained_without_changing_the_file() {
    let fixture = Fixture::new();
    let marked = format!("\u{feff}{}", "x".repeat(2048));
    let max: Vec<_> = marked
        .chars()
        .flat_map(|c| (c as u32).to_be_bytes())
        .collect();
    assert_eq!(fixture.call("key-write", &max), (0, Vec::new()));
    let mut input = io::repeat(b'a').take(64 * 1024);
    let args = ["key-write".into(), fixture.0.to_str().unwrap().into()];
    assert_eq!(dispatch(&args, &mut input, &mut Vec::new()), Some(2));
    assert_eq!(input.limit(), 0);
    assert_eq!(read_key(&fixture.0).unwrap(), "x".repeat(2048));
}

#[test]
fn stream_reader_recognizes_windows_unicode_boms() {
    let expected = "a中🌱";
    let mut samples = vec![
        expected.as_bytes().to_vec(),
        format!("\u{feff}{expected}").into_bytes(),
    ];
    let marked = format!("\u{feff}{expected}");
    samples.push(marked.encode_utf16().flat_map(u16::to_le_bytes).collect());
    samples.push(marked.encode_utf16().flat_map(u16::to_be_bytes).collect());
    samples.push(
        marked
            .chars()
            .flat_map(|c| (c as u32).to_le_bytes())
            .collect(),
    );
    samples.push(
        marked
            .chars()
            .flat_map(|c| (c as u32).to_be_bytes())
            .collect(),
    );
    for sample in samples {
        assert_eq!(
            read_text(&mut sample.as_slice()).unwrap().as_str(),
            expected
        );
    }
}

#[test]
fn missing_files_return_success_without_creating_anything() {
    let fixture = Fixture::new();
    for command in ["key-read", "draft-read"] {
        assert_eq!(fixture.call(command, &[]), (0, Vec::new()));
    }
    assert_eq!(read_key(&fixture.0).unwrap(), "");
    assert_eq!(read_draft(&fixture.0).unwrap(), "");
    assert!(read_protected_text(&fixture.0, b"example").is_err());
    assert!(!fixture.0.parent().unwrap().exists());
}

#[test]
fn binary_dpapi_handles_empty_and_non_text_input_and_checks_entropy() {
    for sample in [b"".as_slice(), b"\x00\xffabc\0", b"example"] {
        let encrypted = protect(sample, b"synthetic").unwrap();
        assert_ne!(encrypted, sample);
        assert_eq!(unprotect(&encrypted, b"synthetic").unwrap(), sample);
        assert!(unprotect(&encrypted, b"different").is_err());
    }
    assert!(unprotect(b"invalid", b"synthetic").is_err());
}

#[test]
fn keys_use_the_legacy_entropy_and_validate_utf16_before_replacement() {
    let fixture = Fixture::new();
    let valid = "🎓".repeat(1024);
    assert_eq!(fixture.call("key-write", valid.as_bytes()), (0, Vec::new()));
    let encrypted = fs::read(&fixture.0).unwrap();
    assert_eq!(
        unprotect(&encrypted, b"EasyDdl.Windows.Model.v1").unwrap(),
        valid.as_bytes()
    );
    assert!(read_draft(&fixture.0).is_err());
    for invalid in ["x\ry", "x\ny", &format!("{valid}x")] {
        assert_eq!(
            fixture.call("key-write", invalid.as_bytes()),
            (2, Vec::new())
        );
        assert!(write_key(&fixture.0, invalid).is_err());
        assert_eq!(fs::read(&fixture.0).unwrap(), encrypted);
    }
    assert_eq!(fixture.call("key-read", &[]), (0, valid.into_bytes()));
    assert_eq!(fixture.call("key-write", &[]), (0, Vec::new()));
    assert_eq!(read_key(&fixture.0).unwrap(), "");
}

#[test]
fn corrupt_and_oversized_files_are_distinct_and_silent() {
    let fixture = Fixture::new();
    fs::create_dir(fixture.0.parent().unwrap()).unwrap();
    fs::write(&fixture.0, vec![0; 16384]).unwrap();
    assert_eq!(fixture.call("key-read", &[]), (1, Vec::new()));
    fs::write(&fixture.0, vec![0; 16385]).unwrap();
    assert_eq!(fixture.call("key-read", &[]), (2, Vec::new()));
    assert_eq!(fixture.call("draft-read", &[]), (1, Vec::new()));
}

#[test]
fn multiline_drafts_have_distinct_entropy_and_no_key_size_limit() {
    let fixture = Fixture::new();
    let sample = "合成测试\r\nABC\u{0}🌱\n".repeat(2048);
    assert_eq!(
        fixture.call("draft-write", sample.as_bytes()),
        (0, Vec::new())
    );
    assert_eq!(
        read_protected_text(&fixture.0, b"EasyDDL.Windows.AssignmentDraft.v1").unwrap(),
        sample
    );
    assert_eq!(fixture.call("draft-read", &[]), (0, sample.into_bytes()));
    assert_eq!(fixture.call("key-read", &[]), (2, Vec::new()));
    write_protected(&fixture.0, b"EasyDDL.Windows.CourseEditor.v1", "{}").unwrap();
    assert_eq!(
        read_protected_text(&fixture.0, b"EasyDDL.Windows.CourseEditor.v1").unwrap(),
        "{}"
    );
    assert!(read_draft(&fixture.0).is_err());
}

#[test]
fn failed_atomic_replacement_keeps_old_file_and_cleans_temporary() {
    let fixture = Fixture::new();
    write_key(&fixture.0, "initial").unwrap();
    let lock = fs::OpenOptions::new()
        .read(true)
        .share_mode(0)
        .open(&fixture.0)
        .unwrap();
    assert!(write_key(&fixture.0, "next").is_err());
    drop(lock);
    assert_eq!(read_key(&fixture.0).unwrap(), "initial");
    assert_eq!(
        fs::read_dir(fixture.0.parent().unwrap()).unwrap().count(),
        1
    );
    write_key(&fixture.0, "next").unwrap();
    assert_eq!(read_key(&fixture.0).unwrap(), "next");
    assert_eq!(
        fs::read_dir(fixture.0.parent().unwrap()).unwrap().count(),
        1
    );
}
