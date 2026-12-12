use super::service::*;
use crate::envelope::{new_recovery_key, open, seal, MAX_BYTES};
use crate::KEY_MISMATCH;
use base64::{
    engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD},
    Engine,
};

// Produced once with the shared Java SyncEnvelope.seal and a synthetic all-zero
// test key. Keep this vector independent of the Rust encryption implementation.
const JAVA: &str = concat!(
    "UUhTAegh+uVTz0tztdais/C6dqw0WrZolsgzbDmdOAvOmxWeZf8iAnsrFjv13ttjA1+tc/o0If0v5JrgRUes",
    "en2j8gcovS99BV4b6XoBeeTg3OWvPdom7S5ix0/3AUG5LnCaHBclVMJb0ICkNZWYL5DEqjS5P1eDn5rix7lD",
    "8G+obMadCfGFJ6edbftihAUtWATb7qqKA75nkSEFjfD8oblpZHBpnhAMhIKqP2pcgY7dgtHqG1vIpcWxpgn+",
    "260tB/vtDcqPaCc3MqEal6BfBrydFS2l4kwyO9P2hDdijWn2FsMDJdq6JF3xn4USsnjIo+RR3xuPlJ+/ppOA",
    "CcinI1oOGVwyAe4IcWaRZdmIYTmeljqdkovbqmVu25uvoPfBXkKXyIDlkTO8ZCnslq+LJCPQVC5CHzu0ImJJ",
    "QkIcRMy75trC4IvT3faD7XF97utO+OhSbHolXrIsWOASgkgKRZunaw3WlTgyRRNTkEv8dGom1dQZfauI+Lj7",
    "oXc+i30iuqgWS+lhAfXzsziPClHP8J1mzWF4lRU89w5C5qPLC800txnkG+GobiKTAhbf767WI98JBYeY6PeH",
    "fU/mOGiGK5A=",
);

#[test]
fn android_ciphertext_opens_and_every_byte_is_authenticated() {
    let key = URL_SAFE_NO_PAD.encode([0u8; 32]);
    let data = STANDARD.decode(JAVA).unwrap();
    let state = open(WORKSPACE, &key, &data).unwrap();
    assert!(easyddl_syncstate::same_revision(&state, &initial()).unwrap());
    for offset in 0..data.len() {
        let mut changed = data.clone();
        changed[offset] ^= 1;
        let failure = open(WORKSPACE, &key, &changed).unwrap_err();
        if offset >= 20 {
            assert_eq!(failure, KEY_MISMATCH)
        } else {
            assert_ne!(failure, KEY_MISMATCH)
        }
    }
    assert!(open(A, &key, &data).is_err());
    assert!(open(WORKSPACE, &key, &data[..48]).is_err());
    assert!(open(WORKSPACE, &key, &vec![0; MAX_BYTES + 1]).is_err());
    assert!(open("invalid", &key, &data).is_err());
    assert_eq!(
        open(WORKSPACE, &new_recovery_key().unwrap(), &data).unwrap_err(),
        KEY_MISMATCH
    );
}

#[test]
fn recovery_key_and_nonce_are_fresh_and_canonical() {
    let key = new_recovery_key().unwrap();
    assert!(key != new_recovery_key().unwrap());
    assert_eq!(key.len(), 43);
    assert_eq!(URL_SAFE_NO_PAD.decode(&key).unwrap().len(), 32);
    let first = seal(WORKSPACE, &key, &initial()).unwrap();
    let second = seal(WORKSPACE, &key, &initial()).unwrap();
    assert_eq!(&first[..4], b"QHS\x01");
    assert_eq!(
        &first[4..20],
        uuid::Uuid::parse_str(WORKSPACE).unwrap().as_bytes()
    );
    assert_ne!(&first[20..32], &second[20..32]);
    assert!(!String::from_utf8_lossy(&first).contains(TITLE));
    assert!(open(WORKSPACE, &format!(" {key}\n"), &first).is_ok());
    let trailing_bits = "A".repeat(42) + "B";
    for invalid in [
        "",
        &"a".repeat(42),
        &trailing_bits,
        &format!("{key}="),
        &"+".repeat(43),
    ] {
        assert_eq!(
            open(WORKSPACE, invalid, &first).unwrap_err(),
            "恢复密钥格式无效。"
        );
        assert!(seal(WORKSPACE, invalid, &initial()).is_err());
    }
}

#[test]
fn authenticated_newer_format_requires_an_update_before_any_write() {
    // Java SyncStateCases.verifyFutureVersion, encrypted with the test key.
    let bytes = STANDARD.decode(
        "UUhTAegh+uVTz0tztdais/C6dqwAAAAAAAAAAAAAAAC1hSZSPw0KGiV0/OqD3797Hg9goRWcGljzy4HrGHUXtIYXzF4stQT4HCn/LImOlJiZA/g="
    ).unwrap();
    let key = URL_SAFE_NO_PAD.encode([0u8; 32]);
    assert!(open(WORKSPACE, &key, &bytes).unwrap_err().contains("更新"));
    assert_eq!(
        open(WORKSPACE, &new_recovery_key().unwrap(), &bytes).unwrap_err(),
        KEY_MISMATCH
    );
    let site = Site::default();
    let vault = Memory::default();
    site.server().repo = Some(repository("EasyDDL-sync", WORKSPACE));
    let mut session = site.connected(&vault);
    let mut saved = vault.snapshot();
    saved["key"] = serde_json::json!(key);
    vault.set(saved.to_string());
    site.server().file = Some(bytes);
    let mut local = Local::new(initial());
    assert!(session
        .sync(FRESH, &mut local)
        .unwrap_err()
        .contains("更新"));
    assert_eq!(site.server().count("PUT", STATE), 0);
    assert_eq!(local.applied, 0);
}
