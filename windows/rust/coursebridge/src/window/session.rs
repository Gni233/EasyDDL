use super::{Window, BACKGROUND_MS, COURSE_SCRIPT, REMEMBER};
use crate::{
    now_ms,
    urls::{
        campus_handoff, is_campus, is_official, is_portal, is_sep, UCAS_COURSES, UCAS_PASSPORT,
    },
    wire,
};
use easyddl_browser::Browser;
use serde_json::Value;
use std::{
    fs,
    io::ErrorKind,
    path::{Path, PathBuf},
};

const CAMPUS_HOSTS: &[&str] = &["mooc.ucas.edu.cn", "mooc.mooc.ucas.edu.cn", UCAS_PASSPORT];
const CHAOXING_HOSTS: &[&str] = &[
    "chaoxing.com",
    "i.chaoxing.com",
    "i.mooc.chaoxing.com",
    "passport2.chaoxing.com",
];
const WEEK_SECONDS: f64 = 7.0 * 86_400.0;

// The same handoff as Android's CoursePageActivity. Read only the explicit
// "here" redirect on the SEP waiting page, never login inputs or credentials.
pub(super) const PORTAL_SCRIPT: &str = r#"
(function find(doc, depth) {
  if (depth > 2 || !doc.body) return null;
  let waiting = doc.body.innerText.replace(/\s/g, '').includes('正在跳转至业务系统');
  if (waiting) {
    for (const link of doc.querySelectorAll('a[href]')) {
      if (link.textContent.trim() === '这里' && /^https?:/i.test(link.href))
        return {address: link.href, waiting: true};
    }
  }
  for (const frame of Array.from(doc.querySelectorAll('iframe,frame')).slice(0, 12)) {
    try {
      const destination = frame.contentDocument && find(frame.contentDocument, depth + 1);
      if (destination && destination.address) return destination;
      waiting = waiting || (destination && destination.waiting);
    } catch (_) {}
  }
  return waiting ? {waiting: true} : null;
})(document, 0)
"#;

pub(super) fn preference_path(profile: &Path) -> PathBuf {
    profile
        .parent()
        .unwrap_or_else(|| Path::new("."))
        .join("course-sign-in.txt")
}

pub(super) fn read_preference(file: &Path) -> bool {
    match fs::read_to_string(file) {
        Ok(value) => value.trim_start_matches('\u{feff}').trim() != "off",
        Err(e) => e.kind() == ErrorKind::NotFound,
    }
}

fn can_persist(hosts: &[&str], domain: &str, session: bool) -> bool {
    session
        && hosts
            .iter()
            .any(|host| host.eq_ignore_ascii_case(domain.trim_start_matches('.')))
}

impl Window {
    pub(super) fn change_preference(&self, v: &Browser) {
        let enabled = v.checked(REMEMBER);
        self.remember.set(enabled);
        self.preference_revision
            .set(self.preference_revision.get().wrapping_add(1));
        if !enabled {
            self.authenticated.set(false);
        }
        v.enable(REMEMBER, false);
        self.spawn(v, move |this, v| async move {
            let file = this.preference.clone();
            let written = v
                .blocking(move || {
                    fs::write(file, if enabled { "on" } else { "off" })
                        .map_err(|_| "无法更新本机登录设置。".to_owned())
                })
                .await;
            let mut success = written.is_ok();
            if !enabled {
                success &= v.clear_cookies().await.is_ok();
            } else if success && this.authenticated.get() {
                this.remember_session(&v).await;
            }
            if v.closed() {
                return;
            }
            v.enable(REMEMBER, true);
            v.status(if !success {
                "无法更新本机登录设置。"
            } else if enabled {
                "登录后会在此电脑保存课程会话。"
            } else {
                "已清除本机课程登录状态。"
            });
        });
    }

    pub(super) async fn remember_session(&self, v: &Browser) {
        let revision = self.preference_revision.get();
        let enabled = || {
            !v.closed()
                && self.authenticated.get()
                && self.remember.get()
                && self.preference_revision.get() == revision
        };
        if self.request.background || !enabled() {
            return;
        }
        let source = v.source();
        if !is_official(&source, false) || is_campus(&source) != self.request.campus {
            return;
        }
        let hosts = if self.request.campus {
            CAMPUS_HOSTS
        } else {
            CHAOXING_HOSTS
        };
        let expires = now_ms() as f64 / 1000.0 + WEEK_SECONDS;
        for host in hosts {
            let Ok(cookies) = v.cookies(&format!("https://{host}/")).await else {
                return;
            };
            if !enabled() {
                return;
            }
            for cookie in cookies {
                if can_persist(hosts, &cookie.domain, cookie.session) {
                    let _ = v.persist_cookie(&cookie, expires);
                }
            }
        }
    }

    /// The window disappears before cookie I/O or course enumeration. The
    /// hidden controller retains the same authenticated profile and process.
    pub(super) fn handoff(&self, v: &Browser) {
        if v.closed() || !self.request.campus || self.background.replace(true) {
            return;
        }
        v.hide();
        v.dialogs(false);
        self.send(v, wire::HANDOFF);
        self.spawn(v, |this, v| async move {
            v.delay(u64::from(BACKGROUND_MS)).await;
            this.finish(&v, wire::TIMEOUT);
        });
    }

    pub(super) async fn probe_session(&self, v: &Browser, id: u64, source: &str) {
        let script = COURSE_SCRIPT.replace("__EASYDDL_ACTION__", "session");
        for attempt in 0..8 {
            if attempt > 0 {
                v.delay(350).await;
            }
            let current = || {
                let active = self.navigation.borrow().active(id);
                !v.closed()
                    && self.session_probe.get() == Some(id)
                    && active
                    && v.source() == source
            };
            if self.background.get() || !self.after_login.get() || !current() {
                return;
            }
            let Ok(raw) = v.eval(&script).await else {
                return;
            };
            if self.background.get() || !self.after_login.get() || !current() {
                return;
            }
            if serde_json::from_str::<Value>(&raw)
                .ok()
                .is_some_and(|value| {
                    value.get("state").and_then(Value::as_str) == Some("authenticated")
                })
            {
                self.authenticated.set(true);
                self.handoff(v);
                self.remember_session(v).await;
                if !current() {
                    return;
                }
                if is_portal(source) && !self.syncing.get() {
                    if v.navigate(UCAS_COURSES).is_err() {
                        self.finish(v, wire::NAVIGATION_ERROR);
                    }
                } else {
                    self.pending.set(1);
                }
                return;
            }
        }
    }

    pub(super) fn follow_portal(&self, v: &Browser, destination: &str) -> bool {
        if self.background.get() || !self.request.campus {
            return false;
        }
        let source = v.source();
        let Some(address) = campus_handoff(&source, destination) else {
            return false;
        };
        let Some(id) = self.navigation.borrow().current() else {
            return false;
        };
        if self.campus_queued.replace(Some(id)) == Some(id) {
            return true;
        }
        self.spawn(v, move |this, v| async move {
            let active = this.navigation.borrow().active(id);
            if !active
                || this.campus_queued.get() != Some(id)
                || !is_sep(&v.source())
                || this.background.get()
            {
                return;
            }
            if v.navigate(&address).is_err() {
                this.campus_queued.set(None);
                v.status("校园登录已返回，课程平台暂未接续。可点击「同步课程作业」重试。");
                this.finish(&v, wire::NAVIGATION_ERROR);
            }
        });
        true
    }

    pub(super) async fn probe_portal(&self, v: &Browser, id: u64, source: &str) {
        let mut waiting = false;
        for attempt in 0..9 {
            v.delay(if attempt == 0 { 100 } else { 450 }).await;
            let current = || {
                self.campus_queued.get().is_none()
                    && !self.background.get()
                    && self.current(v, id, source)
            };
            if !current() {
                return;
            }
            let Ok(raw) = v.eval(PORTAL_SCRIPT).await else {
                return;
            };
            if !current() {
                return;
            }
            let Ok(result) = serde_json::from_str::<Value>(&raw) else {
                continue;
            };
            if result
                .get("address")
                .and_then(Value::as_str)
                .is_some_and(|target| self.follow_portal(v, target))
            {
                return;
            }
            waiting |= result.get("waiting").and_then(Value::as_bool) == Some(true);
        }
        if waiting && (self.catalog_fallback.replace(true) || v.navigate(UCAS_COURSES).is_err()) {
            v.status("校园登录已返回，课程平台暂未接续。可从国科大在线入口重试。");
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_exact_session_cookie_domains_are_extended() {
        assert!(can_persist(CAMPUS_HOSTS, ".mooc.ucas.edu.cn", true));
        assert!(can_persist(CAMPUS_HOSTS, UCAS_PASSPORT, true));
        assert!(!can_persist(CAMPUS_HOSTS, ".ucas.edu.cn", true));
        assert!(!can_persist(CAMPUS_HOSTS, ".mooc.ucas.edu.cn", false));
        assert!(!can_persist(CAMPUS_HOSTS, "sep.ucas.ac.cn", true));
        assert!(!can_persist(CAMPUS_HOSTS, "i.chaoxing.com", true));
        assert!(can_persist(CHAOXING_HOSTS, ".CHAOXING.COM", true));
        assert!(!can_persist(CHAOXING_HOSTS, ".chaoxing.com.invalid", true));
    }

    #[test]
    fn preference_lives_beside_the_profile_and_respects_opt_out() {
        let dir = std::env::temp_dir().join(format!(
            "easyddl-synthetic-session-{}-{}",
            std::process::id(),
            now_ms()
        ));
        fs::create_dir(&dir).unwrap();
        let file = preference_path(&dir.join("chaoxing-webview"));
        assert_eq!(file, dir.join("course-sign-in.txt"));
        assert!(read_preference(&file));
        fs::write(&file, "\u{feff}off\n").unwrap();
        assert!(!read_preference(&file));
        fs::write(&file, "on").unwrap();
        assert!(read_preference(&file));
        fs::remove_file(file).unwrap();
        fs::remove_dir(dir).unwrap();
    }
}
