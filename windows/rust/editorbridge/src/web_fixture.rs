//! Optional real WebView2 integration smoke test. No navigation is requested,
//! no external links are provided, and the synthetic form cannot submit.
use std::{
    cell::RefCell,
    fs,
    path::{Path, PathBuf},
    rc::Rc,
};

use base64::{engine::general_purpose::STANDARD, Engine};
use easyddl_browser::{open, Browser, Event, Handler, Options};
use serde_json::{json, Value};

use crate::{
    editor::Restore,
    protocol::{valid_attempt, NativeDraft},
    scripts::Document,
    store::token,
};

const ID: &str = "11111111-aaaa-4444-bbbb-111111111111";
const NEXT: &str = "22222222-aaaa-4444-bbbb-222222222222";
const LOCAL_FORM: &str = r#"
(() => {
    if (location.href !== 'about:blank' || !document.body) return false;
    const meta = document.createElement('meta');
    meta.httpEquiv = 'Content-Security-Policy';
    meta.content = "default-src 'none'; style-src 'unsafe-inline'; form-action 'none'";
    document.head.append(meta);
    document.body.innerHTML = '<form enctype="multipart/form-data">' +
        '<textarea name="answer1"></textarea><input type="file" multiple name="local">' +
        '<button id="save" type="button">暂存</button>' +
        '<button id="submit" type="button">提交作业</button>' +
        '<div id="result" role="status"></div></form>';
    window.syntheticCount = 0;
    document.querySelector('form').addEventListener('submit', e => e.preventDefault());
    document.getElementById('save').onclick = () => {
        window.syntheticCount++;
        document.getElementById('result').textContent = '暂存成功';
    };
    document.getElementById('submit').onclick = () => {
        window.syntheticCount += 10;
        document.getElementById('result').textContent = '提交成功';
    };
    return true;
})()"#;

#[derive(Default)]
struct Signals {
    dirty: bool,
    file: bool,
    confirmed: bool,
    acknowledged: bool,
    checkpoint: Option<String>,
    prepared: Option<String>,
    submitted: bool,
    restoring: Option<String>,
}

#[derive(Clone)]
struct Harness {
    attachment: PathBuf,
    document: Document,
    result: Rc<RefCell<Option<Result<(), String>>>>,
    signals: Rc<RefCell<Signals>>,
}

impl Harness {
    fn message(&self, text: &str, files: &[PathBuf]) {
        let Some(value) = text.strip_prefix(&format!("{}:", self.document.token)) else {
            return;
        };
        let mut seen = self.signals.borrow_mut();
        if value == "dirty" {
            seen.dirty = true;
        } else if value == format!("confirmed:{ID}") {
            seen.confirmed = true;
        } else if value == format!("confirmed:{NEXT}") {
            seen.submitted = true;
        } else if let Some(raw) = value.strip_prefix("editor:") {
            if let Ok(signal) = serde_json::from_str::<Value>(raw) {
                if signal["count"] == 1 && files == std::slice::from_ref(&self.attachment) {
                    seen.file = true;
                }
                if signal["acknowledged"] == true {
                    seen.acknowledged = true;
                }
                if let Some(restore) = signal["restore"].as_str() {
                    seen.restoring = Some(restore.to_string());
                }
                if let Some(id) = signal["checkpoint"].as_str().filter(|s| valid_attempt(s)) {
                    seen.checkpoint = Some(id.to_string());
                }
                if let Some(id) = signal["prepareSubmit"].as_str() {
                    if seen.checkpoint.as_deref() == Some(id)
                        && signal["slots"] == json!(["field:answer1"])
                    {
                        seen.prepared = Some(id.to_string());
                    }
                }
            }
        }
    }

    async fn exercise(&self, view: &Browser) -> Result<(), String> {
        if view.visible() || view.eval(LOCAL_FORM).await? != "true" {
            return Err("未能创建独立的空白测试表单。".into());
        }
        let doc = &self.document;
        if !doc.install(view).await || !doc.invoke(view, "offer", &json!([])).await {
            return Err("未能加载编辑器脚本。".into());
        }
        let draft = json!({
            "id":ID, "text":"合成内容 — \"引号\"\n换行 <script> &", "files":[self.attachment], "action":"save"
        });
        let draft =
            NativeDraft::decode(&STANDARD.encode(draft.to_string())).ok_or("测试草稿无效。")?;
        if !doc.transfer(view, &draft, || true).await {
            return Err("未能将本机附件交给测试表单。".into());
        }
        if doc.send_answer(view, &draft).await || view.eval("window.syntheticCount").await? != "0" {
            return Err("隐藏窗口意外触发了表单操作。".into());
        }
        // Only the local fake save control is invoked. An old ID must fail.
        let send = format!("window.easyDdlSendAnswer_{}", doc.token);
        if view
            .eval(&format!("{send}(location.href,'old','save')"))
            .await?
            != "false"
            || view
                .eval(&format!("{send}(location.href,'{ID}','save')"))
                .await?
                != "true"
        {
            return Err("本机测试操作校验失败。".into());
        }
        for _ in 0..50 {
            if self.signals.borrow().acknowledged {
                break;
            }
            view.delay(20).await;
        }
        let raw = view
            .eval("[window.syntheticCount,document.querySelector('textarea').value]")
            .await?;
        let actual: Value = serde_json::from_str(&raw).map_err(|_| "测试表单状态异常。")?;
        if actual != json!([1, draft.text]) {
            return Err("本机测试操作次数或正文不一致。".into());
        }
        {
            let seen = self.signals.borrow();
            if !seen.dirty || !seen.file || !seen.confirmed || !seen.acknowledged {
                return Err(format!(
                    "测试回执不完整 dirty={} file={} confirmed={} acknowledged={}",
                    seen.dirty, seen.file, seen.confirmed, seen.acknowledged
                ));
            }
        }
        self.checkpoint(view, &draft.text).await?;
        self.restore(view, &draft.text).await
    }

    async fn checkpoint(&self, view: &Browser, text: &str) -> Result<(), String> {
        let doc = &self.document;
        let draft = json!({"id":NEXT, "text":text, "files":[self.attachment], "action":"submit"});
        let draft =
            NativeDraft::decode(&STANDARD.encode(draft.to_string())).ok_or("测试草稿无效。")?;
        if !doc.transfer(view, &draft, || true).await || doc.send_answer(view, &draft).await {
            return Err("隐藏测试表单的提交操作未被拦截。".into());
        }
        let send = format!(
            "window.easyDdlSendAnswer_{}(location.href,'{NEXT}','submit')",
            doc.token
        );
        if view.eval(&send).await? != "true" {
            return Err("合成测试表单不接受操作。".into());
        }
        for _ in 0..25 {
            if self.signals.borrow().prepared.is_some() {
                break;
            }
            view.delay(5).await;
        }
        let id = self
            .signals
            .borrow()
            .prepared
            .clone()
            .ok_or("未取得合成表单的提交标识。")?;
        let wrong = json!({"id":"wrong", "ready":true});
        let correct = json!({"id":id, "ready":true});
        if !doc.invoke(view, "submitPrepared", &wrong).await
            || view.eval("window.syntheticCount").await? != "1"
            || !doc.invoke(view, "submitPrepared", &correct).await
        {
            return Err("合成表单的提交标识校验失败。".into());
        }
        for _ in 0..50 {
            if self.signals.borrow().submitted {
                break;
            }
            view.delay(10).await;
        }
        if !self.signals.borrow().submitted
            || view.eval("window.syntheticCount").await? != "11"
            || view.eval(&send).await? != "false"
        {
            return Err("合成表单的回执确认或重复操作拦截失败。".into());
        }
        Ok(())
    }

    async fn restore(&self, view: &Browser, text: &str) -> Result<(), String> {
        let doc = &self.document;
        let slot = "field:answer1";
        let id = token()?;
        let offer = json!([{"id":id, "slot":slot, "baseline":text, "text":"合成的本机编辑"}]);
        if !doc.invoke(view, "offer", &offer).await {
            return Err("本机编辑恢复请求未送达。".into());
        }
        for _ in 0..50 {
            if self.signals.borrow().restoring.as_ref() == Some(&id) {
                break;
            }
            view.delay(10).await;
        }
        if self.signals.borrow().restoring.as_ref() != Some(&id) {
            return Err("合成表单未识别已有编辑。".into());
        }
        let restore = Restore {
            slot: slot.into(),
            payload: json!({"slot":slot, "id":id, "text":"合成的本机编辑", "count":1,
                "missing":[[token()?, "丢失的测试附件.txt"]]}),
            files: vec![self.attachment.to_string_lossy().into_owned()],
            id,
        };
        if !doc.restore(view, &restore, || true).await
            || view.eval("window.syntheticCount").await? != "11"
        {
            return Err("编辑或附件恢复未完成。".into());
        }
        Ok(())
    }
}

impl Handler for Harness {
    fn event(&self, view: Browser, event: Event) {
        match event {
            Event::Ready => {
                let test = self.clone();
                let v = view.clone();
                view.spawn(async move {
                    let result = test.exercise(&v).await;
                    let code = i32::from(result.is_err());
                    test.result.replace(Some(result));
                    v.close(code);
                });
            }
            Event::Message {
                source,
                text,
                files,
            } if source == "about:blank" => self.message(&text, &files),
            Event::Timeout | Event::ProcessFailed => view.close(2),
            _ => {}
        }
    }
}

fn cleanup(profile: &Path, root: &Path) {
    // Only this freshly generated empty-profile subtree is eligible for cleanup.
    let (Ok(profile), Ok(root)) = (profile.canonicalize(), root.canonicalize()) else {
        return;
    };
    if profile.parent() == Some(root.as_path()) && profile == root.join("test-profile") {
        for _ in 0..20 {
            if fs::remove_dir_all(&profile).is_ok() {
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(100));
        }
    }
}

#[test]
#[ignore = "requires WebView2 runtime, uses a fresh invisible about:blank profile"]
fn isolated_webview_stages_local_files_without_automatic_submission() -> Result<(), String> {
    let root = std::env::temp_dir().join(format!("easyddl-web-editor-{}", token()?));
    fs::create_dir(&root).map_err(|_| "无法创建测试目录。")?;
    let attachment = root.join("本机合成附件.txt");
    fs::write(&attachment, "synthetic test file").map_err(|_| "无法创建测试文件。")?;
    let profile = root.join("test-profile");
    let mut options = Options::new(&profile);
    options.visible = false;
    options.messages = true;
    options.dialogs = false;
    options.timeout_ms = 20_000;
    let test = Harness {
        attachment: attachment.clone(),
        document: Document {
            address: "about:blank".into(),
            navigation: 1,
            token: token()?,
        },
        result: Rc::default(),
        signals: Rc::default(),
    };
    let exit = open(options, test.clone());
    let _ = fs::remove_file(attachment);
    cleanup(&profile, &root);
    let _ = fs::remove_dir(&root);
    let code = exit?;
    let result = test.result.take();
    result.ok_or_else(|| format!("测试中断，退出码 {code}。"))?
}
