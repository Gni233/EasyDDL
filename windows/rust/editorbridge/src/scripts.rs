//! The web assets are shared with Android. Bind every injected editor to a
//! single top-level document, and keep local file paths out of page scripts.
use easyddl_browser::Browser;
use serde_json::{json, Value};

use crate::{editor::Restore, protocol::NativeDraft};

pub(crate) const DETAIL: &str =
    include_str!("../../../../core/src/main/assets/chaoxing-work-detail.js");
const LIST: &str = include_str!("../../../../core/src/main/assets/chaoxing-assignments.js");
const DRAFT: &str = include_str!("../../../../core/src/main/assets/chaoxing-local-draft.js");

pub(crate) fn status_script() -> String {
    format!(
        r#"(() => {{
        const list = {LIST};
        if (!list || !list.inspected && !list.empty) return null;
        list.rows = list.rows.map(({{url, status, title}}) => ({{url, status, title}}));
        list.closedRows = list.closedRows.map(({{url, status, title}}) => ({{url, status, title}}));
        delete list.listUrl;
        return list;
    }})()"#
    )
}

pub(crate) fn attachment_script(id: &str) -> String {
    format!(
        "(() => {{ const easyDdlOpenAttachment = {}; return {DETAIL}; }})()",
        json!(id)
    )
}

fn guarded(address: &str, script: &str) -> String {
    format!("(location.href === {} ? ({script}) : null)", json!(address))
}

pub(crate) async fn eval(view: &Browser, address: &str, expression: &str) -> Option<String> {
    view.eval(&guarded(address, expression)).await.ok()
}

#[derive(Clone, PartialEq, Eq)]
pub(crate) struct Document {
    pub navigation: u64,
    pub address: String,
    pub token: String,
}

impl Document {
    fn installation(&self) -> String {
        let script = DRAFT.replace("__EASYDDL_DRAFT_TOKEN__", &self.token);
        format!(
            "(() => {{ const easyDdlReadCourseSubmission = () => {{ const easyDdlSubmissionStatusOnly = true; \
             return {DETAIL}; }}; {script}; return typeof window.easyDdlDesktopEditor_{} === 'function'; }})()",
            self.token
        )
    }

    pub async fn install(&self, view: &Browser) -> bool {
        eval(view, &self.address, &self.installation())
            .await
            .as_deref()
            == Some("true")
    }

    fn editor_expression(&self, action: &str, payload: &Value) -> String {
        format!(
            "window.easyDdlDesktopEditor_{}({},{payload})",
            self.token,
            json!(action)
        )
    }

    pub async fn invoke(&self, view: &Browser, action: &str, payload: &Value) -> bool {
        let expression = self.editor_expression(action, payload);
        eval(view, &self.address, &expression).await.as_deref() == Some("true")
    }

    pub async fn restore(
        &self,
        view: &Browser,
        restore: &Restore,
        current: impl Fn() -> bool,
    ) -> bool {
        let request = json!({"slot": restore.slot, "id": restore.id});
        if !current() {
            return false;
        }
        let loaded = restore.files.is_empty()
            || matches!(
                self.load_files(
                    view,
                    self.editor_expression("picker", &request),
                    &restore.files,
                    &current
                )
                .await,
                Picker::Applied
            );
        let accepted = loaded && current() && self.invoke(view, "apply", &restore.payload).await;
        if !accepted && current() {
            self.invoke(view, "failed", &request).await;
        }
        accepted && current()
    }

    pub async fn transfer(
        &self,
        view: &Browser,
        draft: &NativeDraft,
        current: impl Fn() -> bool,
    ) -> bool {
        if draft
            .files
            .iter()
            .any(|path| !std::path::Path::new(path).is_file())
        {
            return false;
        }
        let function = format!("window.easyDdlNativeDraft_{}", self.token);
        let text = json!(draft.text);
        let apply = format!(
            "{function}('apply',{text},{},{})",
            draft.files.len(),
            json!(draft.id)
        );
        for _ in 0..12 {
            if !current() {
                return false;
            }
            if !draft.files.is_empty() {
                let expression = format!("{function}('picker',{text},0)");
                match self
                    .load_files(view, expression, &draft.files, &current)
                    .await
                {
                    Picker::Denied => return false,
                    Picker::Pending => {
                        view.delay(250).await;
                        continue;
                    }
                    Picker::Applied => {}
                }
            }
            if !current() {
                return false;
            }
            match eval(view, &self.address, &apply).await.as_deref() {
                Some("true") => return current(),
                // A picker holding files must never be applied twice.
                Some("null") if draft.files.is_empty() => view.delay(250).await,
                _ => return false,
            }
        }
        false
    }

    /// A native save/submit is only requested by a draft command from the
    /// desktop. The script independently checks the page, transfer ID, edit
    /// state, and that exactly one visible enabled control matches.
    pub async fn send_answer(&self, view: &Browser, draft: &NativeDraft) -> bool {
        let Some(action) = draft.requested_action() else {
            return false;
        };
        let expression = format!(
            "window.easyDdlSendAnswer_{}({},{},{})",
            self.token,
            json!(self.address),
            json!(draft.id),
            json!(action)
        );
        view.visible() && eval(view, &self.address, &expression).await.as_deref() == Some("true")
    }

    async fn load_files(
        &self,
        view: &Browser,
        expression: String,
        files: &[String],
        current: &impl Fn() -> bool,
    ) -> Picker {
        let params = json!({"expression": guarded(&self.address, &expression)});
        let Ok(raw) = view.devtools("Runtime.evaluate", &params.to_string()).await else {
            return Picker::Denied;
        };
        let Ok(response) = serde_json::from_str::<Value>(&raw) else {
            return Picker::Denied;
        };
        let result = &response["result"];
        let Some(handle) = result["objectId"].as_str() else {
            return if result["subtype"] == "null" || result["type"] == "undefined" {
                Picker::Pending
            } else {
                Picker::Denied
            };
        };
        let mut outcome = Picker::Denied;
        if current() && result["subtype"] == "node" && result["className"] == "HTMLInputElement" {
            let command = json!({"files": files, "objectId": handle});
            let response = view
                .devtools("DOM.setFileInputFiles", &command.to_string())
                .await;
            if response.is_ok_and(|result| result.trim() == "{}") && current() {
                outcome = Picker::Applied;
            }
        }
        if !view.closed() {
            let command = json!({"objectId": handle});
            let _ = view
                .devtools("Runtime.releaseObject", &command.to_string())
                .await;
        }
        outcome
    }
}

enum Picker {
    Pending,
    Denied,
    Applied,
}
