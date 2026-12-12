//! Wire format shared with Android's SyncEnvelope. The workspace UUID is
//! network byte order. Authenticate the entire public header as AES-GCM AAD.

use crate::KEY_MISMATCH;
use aes::Aes256;
use aes_gcm::aead::{consts::U12, AeadInPlace, KeyInit};
use aes_gcm::AesGcm;
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine};
use serde_json::Value;
use uuid::Uuid;
use zeroize::Zeroizing;

pub const MAX_BYTES: usize = 4 * 1024 * 1024;
const MAGIC: &[u8; 4] = b"QHS\x01";
const HEADER: usize = MAGIC.len() + 16;
const NONCE: usize = 12;
const TAG: usize = 16;
const PAYLOAD: usize = HEADER + NONCE;
const OVERHEAD: usize = PAYLOAD + TAG;
const BAD_KEY: &str = "恢复密钥格式无效。";
const BAD_HEADER: &str = "同步数据的工作区或格式不匹配。";
const RNG_FAILURE: &str = "暂时无法生成安全随机数。";

type Cipher = AesGcm<Aes256, U12>;

pub fn new_recovery_key() -> Result<String, String> {
    let mut key = Zeroizing::new([0u8; 32]);
    getrandom::fill(key.as_mut()).map_err(|_| RNG_FAILURE)?;
    Ok(URL_SAFE_NO_PAD.encode(key.as_ref()))
}

fn cipher(recovery_key: &str) -> Result<Cipher, String> {
    let text = recovery_key.trim();
    let mut key = Zeroizing::new([0u8; 32]);
    // Reject padding and non-canonical unused bits, just like the Java encoder.
    if text.len() != 43 || URL_SAFE_NO_PAD.decode_slice(text, key.as_mut()) != Ok(32) {
        return Err(BAD_KEY.into());
    }
    Ok(Cipher::new((&*key).into()))
}

fn header(workspace: &str) -> Result<[u8; HEADER], String> {
    let id = Uuid::parse_str(workspace).map_err(|_| BAD_HEADER)?;
    let mut header = [0u8; HEADER];
    header[..MAGIC.len()].copy_from_slice(MAGIC);
    header[MAGIC.len()..].copy_from_slice(id.as_bytes());
    Ok(header)
}

pub fn seal(workspace: &str, recovery_key: &str, state: &Value) -> Result<Vec<u8>, String> {
    let cipher = cipher(recovery_key)?;
    let aad = header(workspace)?;
    let mut data = Zeroizing::new(easyddl_syncstate::encode(state)?);
    if data.len() > MAX_BYTES - OVERHEAD {
        return Err("同步数据过大。".into());
    }
    let mut nonce = [0u8; NONCE];
    getrandom::fill(&mut nonce).map_err(|_| RNG_FAILURE)?;
    let tag = cipher
        .encrypt_in_place_detached((&nonce).into(), &aad, &mut data)
        .map_err(|_| "无法加密同步数据。")?;
    let mut result = Vec::with_capacity(OVERHEAD + data.len());
    result.extend_from_slice(&aad);
    result.extend_from_slice(&nonce);
    result.extend_from_slice(&data);
    result.extend_from_slice(&tag);
    Ok(result)
}

pub fn open(workspace: &str, recovery_key: &str, encoded: &[u8]) -> Result<Value, String> {
    if encoded.len() <= OVERHEAD || encoded.len() > MAX_BYTES {
        return Err("同步数据大小无效。".into());
    }
    let aad = header(workspace)?;
    if encoded[..HEADER] != aad {
        return Err(BAD_HEADER.into());
    }
    let nonce: &[u8; NONCE] = encoded[HEADER..PAYLOAD]
        .try_into()
        .map_err(|_| BAD_HEADER)?;
    let (body, tag) = encoded[PAYLOAD..].split_at(encoded.len() - OVERHEAD);
    let tag: &[u8; TAG] = tag.try_into().map_err(|_| BAD_HEADER)?;
    let cipher = cipher(recovery_key)?;
    let mut data = Zeroizing::new(body.to_vec());
    cipher
        .decrypt_in_place_detached(nonce.into(), &aad, &mut data, tag.into())
        .map_err(|_| KEY_MISMATCH)?;
    easyddl_syncstate::decode(&data)
}
