use super::{toast_scope, wire::Toast, Filtered, Target};
use crate::{
    apps::Binding,
    common::*,
    feedback,
    history::{group_matches_course, homework_start},
};
use chrono::Local;
use easyddl_domain::{Evidence, Inbox, Input};
use easyddl_ingest::{candidate, patterns};
use easyddl_rules::{application_key, Rule};

impl Filtered {
    pub(super) fn receive(&mut self, target: &Target, full: &Rule, inbox: &Inbox, toast: Toast) {
        if target.id != toast.target {
            return;
        }
        self.readable += 1;
        let input = if let Some(binding) = &target.app {
            self.app(binding, &target.kind, full, toast)
        } else {
            chat(target, full, inbox, toast)
        };
        if let Some(input) = input {
            self.messages.push(input);
        }
    }

    fn app(
        &mut self,
        binding: &Binding,
        required: &str,
        full: &Rule,
        toast: Toast,
    ) -> Option<Input> {
        if binding.identity != toast.target {
            return None;
        }
        let sent = day(toast.time)?;
        let origin = if toast.title.trim().is_empty() {
            binding.label.clone()
        } else {
            format!("{} · {}", binding.label, toast.title)
        };
        let body = if toast.title.trim().is_empty() || toast.title == toast.body {
            toast.body
        } else {
            limited(&format!("{}\n{}", toast.title, toast.body), 12_000)
        };
        let key = format!(
            "windows-application:{}",
            hash(&format!("{}\n{sent}\n{body}", binding.identity))
        );
        let mut input = Input {
            evidence: Evidence {
                channel: "APP".into(),
                origin,
                body,
                time: toast.time,
                key,
                ..Evidence::default()
            },
            ..Input::default()
        };
        input
            .extra
            .insert("applicationKey".into(), application_key(&binding.identity));
        input
            .extra
            .insert("applicationLabel".into(), binding.label.clone());
        let route = binding.route(full);
        let mut parsed = candidate(&input);
        let typed = parsed.as_ref().is_some_and(|p| {
            p.kind == "HOMEWORK"
                || matches!(p.kind.as_str(), "EVENT" | "SCHEDULE")
                    && route.accepts(
                        "APP",
                        &p.kind,
                        &input.evidence.origin,
                        &input.evidence.body,
                        "",
                    )
        });
        if !typed
            && (full.accepts_topic(&input)
                || parsed.is_none()
                    && binding.scope.kinds.contains("OTHER")
                    && binding.scope.topic_keywords.is_empty())
        {
            input.kind = "OTHER".into();
            parsed = candidate(&input);
        }
        let selected = parsed?;
        if !required.is_empty() && selected.kind != required {
            return None;
        }
        input.kind = selected.kind.clone();
        let included = full.accepts_input(&input, &selected.kind, "")
            && (selected.kind != "HOMEWORK"
                || sent >= homework_start(Local::now().date_naive(), None));
        if binding.scope.require_all_keywords {
            if let Some(event) = feedback::application(binding, full, &input, &selected, included) {
                self.signals.push(event);
            }
        }
        included.then_some(input)
    }
}

fn chat(target: &Target, full: &Rule, inbox: &Inbox, toast: Toast) -> Option<Input> {
    let source = target.source();
    if !toast_scope(full, source) {
        return None;
    }
    let mut input = toast.chat_input();
    let parsed = candidate(&input);
    let original = &input.evidence;
    let learned =
        !patterns::question(&original.body) && patterns::recognizes(inbox, &original.body);
    let homework = parsed.as_ref().is_some_and(|p| p.kind == "HOMEWORK")
        || learned && parsed.as_ref().is_none_or(|p| p.kind == "OTHER");
    if homework
        && (source == "QQ" && full.current_qq_courses
            || !patterns::announcement(&original.body) && !learned
            || day(original.time)? < homework_start(Local::now().date_naive(), None)
            || !group_matches_course(source, &original.origin, &target.course))
    {
        return None;
    }
    // A toast only authorizes its platform-wide route. It must never inherit
    // an additional group route from an unverified notification display name.
    input.extra.insert(
        "confirmedRoute".into(),
        full.for_source(source).json().to_string(),
    );
    Some(input)
}
