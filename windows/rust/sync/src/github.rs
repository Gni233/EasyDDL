//! Restricted GitHub repository transport. Bind by numeric owner, repository
//! ID and random workspace marker. Never infer an empty remote from a bare 404.

use crate::envelope::MAX_BYTES;
use crate::exchange::{self, Head, Repository};
use crate::transport::{verify_target, Reply, Request, Transport, API};
use crate::{check, Failure, Inbox, SyncResult};
use base64::{
    engine::general_purpose::{STANDARD, STANDARD_NO_PAD},
    Engine,
};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sha1::{Digest, Sha1};
use std::collections::HashSet;
use std::sync::atomic::AtomicBool;
use url::Url;
use uuid::Uuid;

const REPOSITORY: &str = "EasyDDL-sync";
const MARKER: &str = "Qingsonghui encrypted sync v1 ";
const FILE: &str = "qingsonghui.state";
const JSON: &str = "application/vnd.github+json";
const CONTENT: &str = "application/vnd.github.object+json";
const MAX_METADATA: usize = 96 * 1024;
const REPOS_PER_PAGE: usize = 25;
const MAX_PAGE: usize = 512 * 1024;
const MAX_CONTENT: usize = 2 * MAX_BYTES;
const INVALID_REPOSITORY: &str = "同步仓库信息无效。";
const WRONG_REPOSITORY: &str = "当前仓库不符合EasyDDL私有同步仓库的绑定条件。";
const INVALID_LIST: &str = "GitHub 返回的仓库列表无法读取。";
const INVALID_FILE: &str = "同步文件元数据无效。";
const INVALID_ROOT: &str = "无法核对同步仓库的文件列表。";
const INVALID_BLOB: &str = "同步文件与读取的仓库版本不一致。";

#[derive(Clone, Serialize, Deserialize)]
pub(super) struct Binding {
    account: i64,
    id: i64,
    name: String,
    pub workspace: Uuid,
}

impl Binding {
    pub fn valid(&self) -> bool {
        self.account > 0
            && self.id > 0
            && (1..=100).contains(&self.name.len())
            && self.name != "."
            && self.name != ".."
            && self
                .name
                .bytes()
                .all(|c| c.is_ascii_alphanumeric() || b"_.-".contains(&c))
    }

    fn check_account(&self, account: &Account) -> SyncResult<()> {
        if self.account != account.id {
            return Err("请使用原来绑定的 GitHub 账号。".into());
        }
        Ok(())
    }
}

struct Account {
    id: i64,
    login: String,
}

impl Account {
    fn repo(&self, name: &str) -> String {
        format!("/repos/{}/{name}", self.login)
    }

    fn file(&self, name: &str) -> String {
        format!("{}/contents/{FILE}", self.repo(name))
    }
}

fn repository(data: &Value, account: &Account, expected: Option<&Binding>) -> SyncResult<Binding> {
    let owner = &data["owner"];
    let description = data["description"].as_str().unwrap_or_default();
    if data["private"] != true
        || data["visibility"] != "private"
        || ["archived", "disabled", "fork"]
            .iter()
            .any(|&field| data.get(field).is_some_and(|value| value != false))
        || owner["id"] != account.id
        || !owner["login"]
            .as_str()
            .is_some_and(|login| login.eq_ignore_ascii_case(&account.login))
        || !description.starts_with(MARKER)
    {
        return Err(WRONG_REPOSITORY.into());
    }
    let marker = &description[MARKER.len()..];
    let workspace = Uuid::parse_str(marker).map_err(|_| INVALID_REPOSITORY)?;
    if marker != workspace.to_string() {
        return Err("同步仓库的工作区标识无效。".into());
    }
    let binding = Binding {
        account: account.id,
        id: data["id"].as_i64().ok_or(INVALID_REPOSITORY)?,
        name: data["name"].as_str().ok_or(INVALID_REPOSITORY)?.to_owned(),
        workspace,
    };
    if !binding.valid() {
        return Err(INVALID_REPOSITORY.into());
    }
    if expected.is_some_and(|prev| prev.id != binding.id || prev.workspace != workspace) {
        return Err("同步仓库已与原绑定不一致。".into());
    }
    Ok(binding)
}

fn failure(status: u16) -> Failure {
    match status {
        401 => Failure::SignIn,
        403 | 429 => "GitHub 请求受限，请检查授权或稍后重试。".into(),
        404 => "无法读取已绑定的 GitHub 仓库，请检查访问权限。".into(),
        _ => format!("GitHub 同步请求失败（{status}）。").into(),
    }
}

impl Reply {
    fn json(&self) -> SyncResult<Value> {
        serde_json::from_slice(&self.body).map_err(|_| "GitHub 返回了无法读取的数据。".into())
    }

    fn failure(&self) -> Failure {
        if self.status == 403
            && self.json().is_ok_and(|data| {
                data["message"].as_str().is_some_and(|message| {
                    message.eq_ignore_ascii_case("Resource not accessible by integration")
                })
            })
        {
            return Failure::Access;
        }
        failure(self.status)
    }

    fn repository_failure(&self) -> Failure {
        if self.status == 404 {
            Failure::Access
        } else {
            self.failure()
        }
    }
}

pub(super) struct GitHub<'a> {
    pub token: &'a str,
    pub transport: &'a dyn Transport,
    pub cancelled: &'a AtomicBool,
}

impl GitHub<'_> {
    fn send(
        &self,
        method: &'static str,
        path: &str,
        accept: &'static str,
        body: Option<Value>,
        limit: usize,
    ) -> SyncResult<Reply> {
        let mut url =
            Url::parse(&format!("{API}{path}")).map_err(|_| "GitHub 请求目标无法验证。")?;
        let bytes = body
            .map(|data| serde_json::to_vec(&data))
            .transpose()
            .map_err(|_| "无法生成 GitHub 请求。")?;
        for _ in 0..3 {
            check(self.cancelled)?;
            verify_target(&url, true)?;
            let reply = self.transport.send(Request {
                method,
                url: &url,
                bearer: Some(self.token),
                accept,
                body: bytes.as_deref(),
                limit,
            })?;
            if method == "GET" && matches!(reply.status, 301 | 302 | 307 | 308) {
                let location = reply
                    .location
                    .as_deref()
                    .ok_or_else(|| failure(reply.status))?;
                url = url
                    .join(location)
                    .map_err(|_| "GitHub 返回的跳转地址无效。")?;
                continue;
            }
            if (200..300).contains(&reply.status) && reply.body.len() > limit {
                return Err("GitHub 同步响应超出大小限制。".into());
            }
            return Ok(reply);
        }
        Err("GitHub 跳转次数超出限制。".into())
    }

    fn get(&self, path: &str, limit: usize) -> SyncResult<Reply> {
        self.send("GET", path, JSON, None, limit)
    }

    fn account(&self) -> SyncResult<Account> {
        let reply = self.get("/user", MAX_METADATA)?;
        if reply.status != 200 {
            return Err(failure(reply.status));
        }
        let data = reply.json()?;
        let incomplete = "GitHub 账号信息不完整。";
        let id = data["id"].as_i64().ok_or(incomplete)?;
        let login = data["login"].as_str().ok_or(incomplete)?;
        if id <= 0
            || !(1..=39).contains(&login.len())
            || !login
                .bytes()
                .all(|c| c.is_ascii_alphanumeric() || c == b'-')
            || data["type"] != "User"
        {
            return Err("请选择 GitHub 个人账号。".into());
        }
        Ok(Account {
            id,
            login: login.to_owned(),
        })
    }

    pub fn check_account(&self, saved: Option<&Binding>) -> SyncResult<()> {
        let account = self.account()?;
        if let Some(saved) = saved {
            saved.check_account(&account)?;
        }
        Ok(())
    }

    // Only a complete, well-formed installation list proves the app is absent.
    // A failed probe leaves the original permissions error intact.
    fn installation_missing(&self, account: &Account) -> bool {
        let path = format!("/user/installations?per_page={REPOS_PER_PAGE}");
        let Ok(reply) = self.get(&path, MAX_PAGE) else {
            return false;
        };
        if reply.status != 200 {
            return false;
        }
        let Ok(data) = reply.json() else { return false };
        let Some(installations) = data["installations"].as_array() else {
            return false;
        };
        installations.len() <= REPOS_PER_PAGE
            && data["total_count"] == installations.len()
            && installations.iter().all(|entry| {
                entry["account"]["id"]
                    .as_i64()
                    .is_some_and(|id| id > 0 && id != account.id)
            })
    }

    fn with_account<T>(&self, operation: impl FnOnce(&Account) -> SyncResult<T>) -> SyncResult<T> {
        let account = self.account()?;
        match operation(&account) {
            Err(Failure::Access) if self.installation_missing(&account) => Err(Failure::Install),
            other => other,
        }
    }

    pub fn connect(&self, saved: Option<&Binding>) -> SyncResult<Binding> {
        self.with_account(|account| match saved {
            None => self.locate_or_create(account),
            Some(binding) => self.verify(account, binding),
        })
    }

    pub fn bound_head(&self, binding: &Binding) -> SyncResult<Option<Head>> {
        self.with_account(|account| {
            let verified = self.verify(account, binding)?;
            self.read_head(account, &verified)
        })
    }

    pub fn exchange(
        &self,
        binding: &Binding,
        key: &str,
        local: Value,
        inbox: &mut impl Inbox,
    ) -> SyncResult<(Binding, Value)> {
        self.with_account(|account| {
            binding.check_account(account)?;
            let workspace = binding.workspace.to_string();
            let mut bound = Bound {
                api: self,
                account,
                current: binding.clone(),
            };
            let state =
                exchange::exchange(&workspace, key, local, &mut bound, self.cancelled, inbox)?;
            Ok((bound.current, state))
        })
    }

    fn locate_or_create(&self, account: &Account) -> SyncResult<Binding> {
        if let Some(known) = self.discover(account, None)? {
            return self.verify_listed(account, &known);
        }
        let path = account.repo(REPOSITORY);
        let existing = self.get(&path, MAX_METADATA)?;
        match existing.status {
            200 => return repository(&existing.json()?, account, None),
            404 => {}
            _ => return Err(existing.failure()),
        }
        let mut random = [0u8; 16];
        getrandom::fill(&mut random).map_err(|_| "暂时无法生成工作区标识。")?;
        let workspace = uuid::Builder::from_random_bytes(random).into_uuid();
        let draft = json!({
            "name": REPOSITORY, "description": format!("{MARKER}{workspace}"),
            "private": true, "auto_init": true, "has_issues": false,
            "has_projects": false, "has_wiki": false,
        });
        let created = self.send("POST", "/user/repos", JSON, Some(draft), MAX_METADATA)?;
        match created.status {
            201 => {
                let binding = repository(&created.json()?, account, None)?;
                if workspace != binding.workspace || !REPOSITORY.eq_ignore_ascii_case(&binding.name)
                {
                    return Err("GitHub 返回的仓库与本次创建请求不一致。".into());
                }
                Ok(binding)
            }
            409 | 422 => {
                let winner = self.get(&path, MAX_METADATA)?;
                match winner.status {
                    200 => repository(&winner.json()?, account, None),
                    404 => Err("同步仓库名称已占用，或当前 GitHub 授权看不到该仓库。".into()),
                    _ => Err(winner.failure()),
                }
            }
            _ => Err(created.failure()),
        }
    }

    fn verify(&self, account: &Account, binding: &Binding) -> SyncResult<Binding> {
        binding.check_account(account)?;
        let reply = self.get(&account.repo(&binding.name), MAX_METADATA)?;
        match reply.status {
            200 => {
                let data = reply.json()?;
                if data["id"] == binding.id {
                    return repository(&data, account, Some(binding));
                }
            }
            404 => {}
            _ => return Err(reply.failure()),
        }
        // A renamed repo may have had its former name claimed by another repo.
        let found = self
            .discover(account, Some(binding))?
            .ok_or(Failure::Access)?;
        self.verify_listed(account, &found)
    }

    fn verify_listed(&self, account: &Account, binding: &Binding) -> SyncResult<Binding> {
        let reply = self.get(&account.repo(&binding.name), MAX_METADATA)?;
        if reply.status != 200 {
            return Err(reply.repository_failure());
        }
        repository(&reply.json()?, account, Some(binding))
    }

    fn discover(
        &self,
        account: &Account,
        expected: Option<&Binding>,
    ) -> SyncResult<Option<Binding>> {
        let mut selected = None;
        let mut seen = HashSet::new();
        let mut page = 1u64;
        loop {
            let path = format!("/user/repos?affiliation=owner&sort=full_name&direction=asc&per_page={REPOS_PER_PAGE}&page={page}");
            let reply = self.get(&path, MAX_PAGE)?;
            if reply.status != 200 {
                return Err(reply.failure());
            }
            let entries =
                serde_json::from_slice::<Vec<Value>>(&reply.body).map_err(|_| INVALID_LIST)?;
            if entries.len() > REPOS_PER_PAGE {
                return Err("无法核对 GitHub 仓库列表的分页。".into());
            }
            for entry in &entries {
                let id = entry["id"].as_i64().ok_or(INVALID_LIST)?;
                if id <= 0 || !seen.insert(id) {
                    return Err("GitHub 仓库列表已变化，请重试连接。".into());
                }
                if let Some(binding) = expected {
                    if id == binding.id {
                        return repository(entry, account, expected).map(Some);
                    }
                    continue;
                }
                if !entry["description"]
                    .as_str()
                    .is_some_and(|s| s.starts_with(MARKER))
                {
                    continue;
                }
                if entry["owner"]["id"].as_i64().ok_or(INVALID_LIST)? != account.id {
                    continue;
                }
                let binding = repository(entry, account, None)?;
                if selected.replace(binding).is_some() {
                    return Err("发现多个EasyDDL同步仓库，无法自动确定使用哪一个。".into());
                }
            }
            if entries.len() < REPOS_PER_PAGE {
                return Ok(selected);
            }
            page += 1;
        }
    }

    fn read_head(&self, account: &Account, binding: &Binding) -> SyncResult<Option<Head>> {
        let path = account.file(&binding.name);
        let reply = self.send("GET", &path, CONTENT, None, MAX_CONTENT)?;
        if reply.status == 404 {
            let directory = format!("{}/contents", account.repo(&binding.name));
            let root = self.send("GET", &directory, CONTENT, None, MAX_METADATA)?;
            if root.status != 200 {
                return Err(root.repository_failure());
            }
            let data = root.json()?;
            let entries = data["entries"].as_array().ok_or(INVALID_ROOT)?;
            for entry in entries {
                if entry["name"].as_str().ok_or(INVALID_ROOT)? == FILE {
                    return Err("同步文件存在但暂时无法读取。".into());
                }
            }
            return Ok(None);
        }
        if reply.status != 200 {
            return Err(reply.failure());
        }
        let data = reply.json()?;
        drop(reply);
        let revision = data["sha"].as_str().ok_or(INVALID_FILE)?.to_owned();
        let size = data["size"].as_u64().ok_or(INVALID_FILE)?;
        if data["type"] != "file"
            || data["path"] != FILE
            || revision.len() != 40
            || !revision
                .bytes()
                .all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c))
            || !(1..=MAX_BYTES as u64).contains(&size)
        {
            return Err(INVALID_FILE.into());
        }
        let size = size as usize;
        let inline = match data["encoding"].as_str() {
            Some("base64") => decode_blob(&data, size, &revision),
            Some("none") => None,
            _ => return Err("同步文件编码不受支持。".into()),
        };
        drop(data);
        let ciphertext = match inline {
            Some(bytes) => bytes,
            None => {
                let path = format!("{}/git/blobs/{revision}", account.repo(&binding.name));
                let blob = self.get(&path, MAX_CONTENT)?;
                if blob.status != 200 {
                    return Err(blob.failure());
                }
                let body = blob.json()?;
                drop(blob);
                if body["encoding"] != "base64" || body["size"] != size || body["sha"] != revision {
                    return Err(INVALID_BLOB.into());
                }
                decode_blob(&body, size, &revision).ok_or(INVALID_BLOB)?
            }
        };
        Ok(Some(Head {
            revision,
            ciphertext,
        }))
    }
}

// Git's SHA-1 blob identifier pins the immutable API revision. The GCM tag is
// still mandatory before any decryption result can reach the local writer.
fn decode_blob(data: &Value, size: usize, sha: &str) -> Option<Vec<u8>> {
    let text = data["content"].as_str()?.replace(['\r', '\n'], "");
    if text.len() > size.div_ceil(3) * 4 {
        return None;
    }
    let bytes = if text.len() % 4 == 0 {
        STANDARD.decode(text)
    } else {
        STANDARD_NO_PAD.decode(text)
    }
    .ok()?;
    if bytes.len() != size {
        return None;
    }
    let mut digest = Sha1::new();
    digest.update(format!("blob {size}\0"));
    digest.update(&bytes);
    (format!("{:x}", digest.finalize()) == sha).then_some(bytes)
}

struct Bound<'a, 'b> {
    api: &'a GitHub<'b>,
    account: &'a Account,
    current: Binding,
}

impl Repository for Bound<'_, '_> {
    fn read(&mut self) -> SyncResult<Option<Head>> {
        self.current = self.api.verify(self.account, &self.current)?;
        self.api.read_head(self.account, &self.current)
    }

    fn put(&mut self, revision: Option<&str>, ciphertext: &[u8]) -> SyncResult<bool> {
        // Recheck privacy and identity after local validation, before every PUT.
        self.current = self.api.verify(self.account, &self.current)?;
        let path = self.account.file(&self.current.name);
        let mut body = json!({
            "message": "Update encrypted Qingsonghui state",
            "content": STANDARD.encode(ciphertext),
        });
        if let Some(sha) = revision {
            body["sha"] = Value::String(sha.into());
        }
        let reply = self.api.send("PUT", &path, JSON, Some(body), MAX_CONTENT)?;
        match reply.status {
            200 | 201 => Ok(true),
            409 => Ok(false),
            422 => {
                let head = self.read()?;
                if head.as_ref().map(|h| h.revision.as_str()) != revision {
                    return Ok(false);
                }
                Err(reply.repository_failure())
            }
            _ => Err(reply.repository_failure()),
        }
    }
}
