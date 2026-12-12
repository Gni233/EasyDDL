use crate::session::Vault;
use crate::transport::{Reply, Request, Transport, DEVICE, TOKEN};
use crate::{Clock, DesktopSync, Inbox, Phase, SyncResult, VERIFY};
use base64::{engine::general_purpose::STANDARD, Engine};
use serde_json::{json, Value};
use sha1::{Digest, Sha1};
use std::collections::{HashMap, VecDeque};
use std::sync::{atomic::AtomicBool, Arc, Mutex, MutexGuard};
use url::form_urlencoded;
use zeroize::Zeroizing;

pub const WORKSPACE: &str = "e821fae5-53cf-4b73-b5d6-a2b3f0ba76ac";
pub const NOW: i64 = 1_795_000_000_000;
pub const A: &str = "46bbcaba-6972-44a1-9d9a-967eb47dbacf";
pub const B: &str = "7ab60002-937e-471e-9e74-0a69a8a9906c";
pub const REPO: &str = "/repos/sample-owner/EasyDDL-sync";
pub const ROOT: &str = "/repos/sample-owner/EasyDDL-sync/contents";
pub const STATE: &str = "/repos/sample-owner/EasyDDL-sync/contents/qingsonghui.state";
pub const LIST: &str =
    "/user/repos?affiliation=owner&sort=full_name&direction=asc&per_page=25&page=1";
pub const INSTALLATIONS: &str = "/user/installations?per_page=25";
pub const APP: &str = "example-client";
pub const MARKER: &str = "Qingsonghui encrypted sync v1 ";
pub const TITLE: &str = "离散数学合成作业";
static FLAG: AtomicBool = AtomicBool::new(false);
pub const FRESH: &AtomicBool = &FLAG;

pub fn empty() -> Value {
    json!({"format":1,"clock":0,"items":[]})
}

pub fn initial() -> Value {
    json!({
        "format":1, "clock":1,
        "items":[{
            "summary":[1,A,["HOMEWORK",TITLE,NOW]],
            "completion":[1,"80000000-0000-0000-8000-000000000000",["OPEN",null]],
            "reminder":[1,A,null],
            "id":"2c546366-76f7-4caa-ac1e-ddcf2066f5f8",
            "deadline":[1,A,[NOW+60_000,null,false,false]],
        }]
    })
}

pub fn changed() -> Value {
    let mut local = initial();
    local["clock"] = json!(2);
    local["items"][0]["deadline"] = json!([2, A, [NOW + 200_000, null, false, false]]);
    local
}

pub fn completed() -> Value {
    let mut remote = initial();
    remote["clock"] = json!(2);
    remote["items"][0]["completion"] = json!([2, B, ["DONE", NOW + 5000]]);
    remote
}

pub struct Local {
    pub state: Value,
    pub prepared: usize,
    pub verified: usize,
    pub applied: usize,
    pub reject_prepare: bool,
    pub reject_verify: bool,
    pub reject_apply: bool,
    pub cancel_on_verify: Option<Arc<AtomicBool>>,
}

impl Local {
    pub fn new(state: Value) -> Self {
        Self {
            state,
            prepared: 0,
            verified: 0,
            applied: 0,
            reject_prepare: false,
            reject_verify: false,
            reject_apply: false,
            cancel_on_verify: None,
        }
    }
}

impl Inbox for Local {
    fn prepare(&mut self, workspace: &str) -> Result<Value, String> {
        assert!(uuid::Uuid::parse_str(workspace).is_ok());
        self.prepared += 1;
        if self.reject_prepare {
            return Err("prepare".into());
        }
        Ok(self.state.clone())
    }

    fn verify(&mut self, _: &str, _: &Value) -> Result<(), String> {
        self.verified += 1;
        if let Some(flag) = &self.cancel_on_verify {
            flag.store(true, std::sync::atomic::Ordering::Release);
        }
        if self.reject_verify {
            return Err("verify".into());
        }
        Ok(())
    }

    fn apply(&mut self, _: &str, state: &Value) -> Result<(), String> {
        if self.reject_apply {
            return Err("apply".into());
        }
        self.applied += 1;
        self.state = state.clone();
        Ok(())
    }
}

#[derive(Clone, Default)]
pub struct Memory(Arc<Mutex<String>>);

impl Memory {
    pub fn set(&self, text: String) {
        *self.0.lock().unwrap() = text;
    }

    pub fn snapshot(&self) -> Value {
        let text = self.0.lock().unwrap();
        if text.is_empty() {
            return Value::Null;
        }
        serde_json::from_str(&text).unwrap()
    }
}

impl Vault for Memory {
    fn read(&self) -> Result<Zeroizing<String>, String> {
        Ok(Zeroizing::new(self.0.lock().unwrap().clone()))
    }

    fn write(&self, data: &str) -> Result<(), String> {
        assert!(data.encode_utf16().count() <= 2048);
        assert!(!data.contains(['\r', '\n']));
        self.set(data.to_owned());
        Ok(())
    }
}

pub fn reply(status: u16, value: Value) -> Reply {
    Reply {
        status,
        body: Zeroizing::new(serde_json::to_vec(&value).unwrap()),
        location: None,
    }
}

pub fn redirect(location: &str) -> Reply {
    Reply {
        status: 302,
        body: Zeroizing::default(),
        location: Some(location.into()),
    }
}

pub fn denied() -> Reply {
    reply(
        403,
        json!({"message":"Resource not accessible by integration"}),
    )
}

pub fn missing() -> Reply {
    reply(200, json!({"total_count":0,"installations":[]}))
}

pub fn page() -> Value {
    Value::Array(
        (101..126)
            .map(|id| json!({"id":id,"name":format!("other-{id}")}))
            .collect(),
    )
}

pub fn challenge() -> Value {
    json!({
        "user_code":"CODE-TEST","device_code":"test-device-code-is-opaque",
        "verification_uri":VERIFY,"interval":5,"expires_in":900,
    })
}

pub fn credential(c: char) -> Value {
    json!({
        "token_type":"bearer",
        "access_token":format!("ghu_{}",c.to_string().repeat(32)),
        "refresh_token":format!("ghr_{}",c.to_string().repeat(32)),
        "expires_in":28_800,"refresh_token_expires_in":15_897_600
    })
}

pub fn repository(name: &str, workspace: &str) -> Value {
    json!({
        "id":8271, "name":name, "private":true, "visibility":"private",
        "description":format!("{MARKER}{workspace}"),
        "owner":{"id":23,"login":"sample-owner"},
    })
}

pub fn hash(bytes: &[u8]) -> String {
    let mut sha = Sha1::new();
    sha.update(format!("blob {}\0", bytes.len()));
    sha.update(bytes);
    format!("{:x}", sha.finalize())
}

pub fn file(bytes: &[u8]) -> Value {
    let raw = STANDARD.encode(bytes);
    let wrapped = raw
        .as_bytes()
        .chunks(76)
        .map(|c| std::str::from_utf8(c).unwrap())
        .collect::<Vec<_>>()
        .join("\r\n");
    json!({
        "type":"file", "path":"qingsonghui.state", "encoding":"base64",
        "content":wrapped, "size":bytes.len(), "sha":hash(bytes)
    })
}

pub struct Service {
    pub now: i64,
    pub account: i64,
    pub repo: Option<Value>,
    pub file: Option<Vec<u8>>,
    pub competitions: VecDeque<(u16, Vec<u8>)>,
    pub writes: usize,
    pub poll_times: Vec<i64>,
    pub rotations: usize,
    pub starts: usize,
    calls: Vec<String>,
    scripted: HashMap<String, VecDeque<SyncResult<Reply>>>,
}

impl Default for Service {
    fn default() -> Self {
        Self {
            now: NOW,
            account: 23,
            repo: None,
            file: None,
            competitions: VecDeque::new(),
            writes: 0,
            poll_times: Vec::new(),
            rotations: 0,
            starts: 0,
            calls: Vec::new(),
            scripted: HashMap::new(),
        }
    }
}

impl Service {
    pub fn count(&self, method: &str, path: &str) -> usize {
        let key = format!("{method} {path}");
        self.calls.iter().filter(|s| **s == key).count()
    }

    pub fn queue(&mut self, method: &str, path: &str, result: SyncResult<Reply>) {
        self.scripted
            .entry(format!("{method} {path}"))
            .or_default()
            .push_back(result);
    }

    pub fn once(&mut self, method: &str, path: &str, value: Reply) {
        self.queue(method, path, Ok(value));
    }

    pub fn workspace(&self) -> String {
        self.repo.as_ref().unwrap()["description"]
            .as_str()
            .unwrap()
            .strip_prefix(MARKER)
            .unwrap()
            .to_owned()
    }

    fn respond(&mut self, request: Request<'_>) -> SyncResult<Reply> {
        let path = &request.url[url::Position::BeforePath..];
        let method = request.method;
        let key = format!("{method} {path}");
        self.calls.push(key.clone());
        let scripted = self.scripted.get_mut(&key).and_then(VecDeque::pop_front);
        assert!(request.url.as_str().starts_with("https://"));
        assert!(!path.contains("ghu_") && !path.contains("ghr_") && !path.contains("device_code="));
        if request.bearer.is_none() {
            assert_eq!(request.url.host_str(), Some("github.com"));
            assert_eq!(method, "POST");
            assert_eq!(request.accept, "application/json");
            let form: HashMap<_, _> = form_urlencoded::parse(request.body.unwrap())
                .into_owned()
                .collect();
            assert_eq!(form["client_id"], APP);
            assert!(!form.contains_key("client_secret"));
            let normal = match path {
                DEVICE => {
                    self.starts += 1;
                    assert_eq!(form.len(), 2);
                    assert_eq!(form["scope"], "offline_access");
                    challenge()
                }
                TOKEN if form["grant_type"] == "refresh_token" => {
                    assert!(form["refresh_token"].starts_with("ghr_"));
                    self.rotations += 1;
                    credential('b')
                }
                TOKEN => {
                    assert_eq!(
                        form["grant_type"],
                        "urn:ietf:params:oauth:grant-type:device_code"
                    );
                    assert!(form["device_code"] == "test-device-code-is-opaque");
                    self.poll_times.push(self.now);
                    credential('a')
                }
                _ => panic!("unexpected OAuth endpoint"),
            };
            return scripted.unwrap_or_else(|| Ok(reply(200, normal)));
        }
        assert_eq!(request.url.host_str(), Some("api.github.com"));
        assert!(request.bearer.unwrap().starts_with("ghu_"));
        if let Some(response) = scripted {
            return response;
        }
        let common = |code, value| Ok(reply(code, value));
        match (method, path) {
            ("GET", "/user") => {
                return common(
                    200,
                    json!({"id":self.account,"login":"sample-owner","type":"User"}),
                )
            }
            ("GET", INSTALLATIONS) => return common(503, json!({})),
            ("GET", p) if p.starts_with("/user/repos?") => {
                assert!(p.contains("affiliation=owner") && p.contains("per_page=25"));
                let entries: Vec<_> = self.repo.iter().cloned().collect();
                return common(200, Value::Array(entries));
            }
            ("POST", "/user/repos") => {
                assert!(self.repo.is_none());
                let body: Value = serde_json::from_slice(request.body.unwrap()).unwrap();
                assert_eq!(body["name"], "EasyDDL-sync");
                assert_eq!(body["private"], true);
                assert_eq!(body["auto_init"], true);
                for feature in ["has_issues", "has_projects", "has_wiki"] {
                    assert_eq!(body[feature], false);
                }
                let workspace = body["description"]
                    .as_str()
                    .unwrap()
                    .strip_prefix(MARKER)
                    .unwrap();
                assert_eq!(
                    uuid::Uuid::parse_str(workspace).unwrap().get_version_num(),
                    4
                );
                let repo = repository("EasyDDL-sync", workspace);
                self.repo = Some(repo.clone());
                return common(201, repo);
            }
            _ => {}
        }
        let Some(repo) = &self.repo else {
            return common(404, json!({}));
        };
        let base = format!("/repos/sample-owner/{}", repo["name"].as_str().unwrap());
        let state = format!("{base}/contents/qingsonghui.state");
        if method == "GET" && path == base {
            return common(200, repo.clone());
        }
        if method == "GET" && path == format!("{base}/contents") {
            let mut entries = vec![json!({"name":"README.md"})];
            if self.file.is_some() {
                entries.push(json!({"name":"qingsonghui.state"}))
            }
            return common(200, json!({"entries":entries}));
        }
        if method == "GET" && path == state {
            assert_eq!(request.accept, "application/vnd.github.object+json");
            return match &self.file {
                None => common(404, json!({})),
                Some(bytes) => common(200, file(bytes)),
            };
        }
        if let Some(bytes) = &self.file {
            if method == "GET" && path == format!("{base}/git/blobs/{}", hash(bytes)) {
                assert_eq!(request.accept, "application/vnd.github+json");
                return common(200, file(bytes));
            }
        }
        if method == "PUT" && path == state {
            let body: Value = serde_json::from_slice(request.body.unwrap()).unwrap();
            assert_eq!(body["message"], "Update encrypted Qingsonghui state");
            let creation = self.file.is_none();
            match &self.file {
                Some(bytes) => assert_eq!(body["sha"], hash(bytes)),
                None => assert!(body.get("sha").is_none()),
            }
            if let Some((status, writer)) = self.competitions.pop_front() {
                self.file = Some(writer);
                return common(status, json!({}));
            }
            let encrypted = STANDARD.decode(body["content"].as_str().unwrap()).unwrap();
            assert!(encrypted.starts_with(b"QHS\x01"));
            assert!(!String::from_utf8_lossy(&encrypted).contains(TITLE));
            self.file = Some(encrypted);
            self.writes += 1;
            return common(if creation { 201 } else { 200 }, json!({}));
        }
        if method == "GET" && path == REPO {
            return common(404, json!({}));
        }
        panic!("unexpected fixture request {method} {path}")
    }
}

#[derive(Clone, Default)]
pub struct Site(Arc<Mutex<Service>>);

impl Site {
    pub fn server(&self) -> MutexGuard<'_, Service> {
        self.0.lock().unwrap()
    }
    pub fn session(&self, vault: &Memory) -> DesktopSync {
        DesktopSync::with_services(
            APP,
            Box::new(self.clone()),
            Box::new(vault.clone()),
            Box::new(self.clone()),
        )
    }
    pub fn connected(&self, vault: &Memory) -> DesktopSync {
        let mut session = self.session(vault);
        assert_eq!(
            session
                .connect(FRESH, |code| assert!(code == "CODE-TEST"))
                .unwrap()
                .phase,
            Phase::Connected
        );
        session
    }
}

impl Transport for Site {
    fn send(&self, request: Request<'_>) -> SyncResult<Reply> {
        self.server().respond(request)
    }
}

impl Clock for Site {
    fn now(&self) -> i64 {
        self.server().now
    }
    fn pause(&self, millis: i64, _: &AtomicBool) -> SyncResult<()> {
        self.server().now += millis;
        Ok(())
    }
}
