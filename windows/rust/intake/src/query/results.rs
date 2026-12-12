use super::*;
use crate::{memory::Entry, ActionKind, ItemRef};
use easyddl_actions as actions;
use easyddl_dates::{self as dates, DeadlineResolver};
use easyddl_domain::{Evidence, Item};
use easyddl_rules::ItemRules;
use std::{
    collections::{BTreeMap, HashMap},
    sync::Arc,
};

struct Row {
    id: i64,
    entry: Option<Entry>,
    title: String,
    caption: String,
    basis: Option<NaiveDate>,
    due: Option<i64>,
    activity_at: i64,
}

pub(crate) struct Results {
    header: String,
    rows: Vec<Row>,
    footer: Vec<(String, ActionKind, Op)>,
}

impl Results {
    fn ids(&self) -> Vec<i64> {
        self.rows.iter().map(|r| r.id).collect()
    }
    pub fn page(self: &Arc<Self>, start: usize) -> Draft {
        const SIZE: usize = 6;
        let mut draft = Draft::answer(&self.header).ids(self.ids());
        for (i, row) in self.rows.iter().enumerate().skip(start).take(SIZE) {
            draft
                .reply
                .text
                .push_str(&format!("\n{}. {}", i + 1, one_line(&row.title, 90)));
            if !row.caption.is_empty() {
                draft.reply.text.push_str(&format!(" · {}", row.caption));
            }
            if let Some(entry) = &row.entry {
                draft = draft.with(
                    format!("第 {} 条", i + 1),
                    ActionKind::Select,
                    Op::Open(entry.reference.clone()),
                );
            }
        }
        if start > 0 {
            draft = draft.with(
                "上一页",
                ActionKind::Inspect,
                Op::Results(self.clone(), start.saturating_sub(SIZE)),
            );
        }
        if start + SIZE < self.rows.len() {
            draft = draft.with(
                "下一页",
                ActionKind::Inspect,
                Op::Results(self.clone(), start + SIZE),
            );
        }
        if !self.rows.is_empty() {
            draft = draft.host("查看查询结果", Effect::Items(self.ids()));
            if self.rows.len() == 1 {
                if let Some(entry) = &self.rows[0].entry {
                    draft = draft.with(
                        "继续问",
                        ActionKind::Navigate,
                        Op::Compose(entry.reference.clone(), false),
                    );
                }
            }
        }
        draft.options.extend(self.footer.clone());
        draft
    }
}

fn receipt_time(target: &Target, evidence: &Evidence) -> Option<i64> {
    if target.platform != evidence.channel || target.application_intent {
        return None;
    }
    if let Some(&time) =
        easyddl_ingest::receipts(&evidence.provenance, evidence.time).get(&target.key)
    {
        return Some(time);
    }
    if target.platform == "APP" && evidence.extra.get("applicationKey") == Some(&target.key) {
        return Some(evidence.time);
    }
    // Legacy records without a verified source key remain unscoped.
    None
}

fn order(rows: &mut [Row], basis: Basis) {
    if basis == Basis::Activity {
        rows.sort_by_key(|r| (std::cmp::Reverse(r.activity_at), r.id));
    } else {
        rows.sort_by_key(|r| (r.basis.is_none(), r.basis, r.due.is_none(), r.due, r.id));
    }
}

struct Fact<'a> {
    item: &'a Item,
    synced: Option<&'a BTreeMap<String, i64>>,
    title: String,
    deadline: Option<dates::Date>,
    all_day: Option<NaiveDate>,
    activity: Vec<actions::Activity>,
}

struct Match<'a> {
    filter: &'a Filter,
    bounds: Option<(NaiveDate, NaiveDate)>,
    today: NaiveDate,
    now: i64,
}

impl Match<'_> {
    fn accepts_day(&self, date: Option<NaiveDate>, instant: Option<i64>) -> bool {
        match self.filter.period {
            Period::Any => true,
            Period::Overdue => {
                instant.map_or_else(|| date.is_some_and(|d| d < self.today), |ms| ms < self.now)
            }
            Period::NoDate => date.is_none(),
            _ => self
                .bounds
                .is_some_and(|(from, through)| date.is_some_and(|d| from <= d && d <= through)),
        }
    }
    fn platform(&self, source: &str) -> bool {
        (self.filter.sources.is_empty() || self.filter.sources.contains(source))
            && self
                .filter
                .target
                .as_ref()
                .is_none_or(|t| t.platform == source)
    }
    fn matches(&self, fact: &Fact) -> Option<Row> {
        let filter = self.filter;
        let item = fact.item;
        if !filter.kinds.is_empty() && !filter.kinds.contains(&item.kind) {
            return None;
        }
        let status = actions::status(item);
        let closed = matches!(status.as_str(), "CANCELLED" | "SOURCE_MISSING");
        let fits = match filter.status {
            Status::Open => !item.closed() && !closed,
            Status::Done => item.closed() && !closed,
            Status::Submitted => item.submitted,
            Status::Cancelled => status == "CANCELLED",
            Status::SourceMissing => status == "SOURCE_MISSING",
            Status::All => true,
        };
        if !fits {
            return None;
        }
        let application = filter.target.as_ref().is_some_and(|t| t.platform == "APP");
        let words = filter
            .keywords
            .iter()
            .map(|w| normalized(w))
            .collect::<Vec<_>>();
        let mut found = false;
        let mut origins = String::new();
        let mut receipts = Vec::<(&str, i64, bool)>::new();
        for entry in item.evidence.iter().filter(|e| !e.approximate) {
            let time = if let Some(target) = &filter.target {
                let Some(time) = receipt_time(target, entry) else {
                    continue;
                };
                time
            } else {
                entry.time
            };
            let chosen = self.platform(&entry.channel);
            if chosen {
                if application && !words.is_empty() {
                    let text = normalized(&entry.body);
                    if !words.iter().all(|word| text.contains(word)) {
                        continue;
                    }
                }
                found = true;
                if !application && !words.is_empty() {
                    origins.push('\n');
                    origins.push_str(&entry.origin);
                    if let Some(course) = entry.extra.get("course") {
                        origins.push('\n');
                        origins.push_str(course);
                    }
                }
            }
            if time > 0 {
                receipts.push((&entry.channel, time, chosen));
            }
        }
        if filter.target.is_none() {
            if let Some(synced) = fact.synced {
                for (source, &time) in synced {
                    let chosen = self.platform(source);
                    found |= chosen;
                    if time > 0 {
                        receipts.push((source, time, chosen));
                    }
                }
            }
        }
        if !found && (!filter.sources.is_empty() || filter.target.is_some()) {
            return None;
        }
        if !application && !words.is_empty() {
            let course = item.extra.get("course").map(String::as_str).unwrap_or("");
            let text = normalized(&format!(
                "{}\n{}\n{course}{origins}",
                fact.title, item.title
            ));
            if !words.iter().all(|word| text.contains(word)) {
                return None;
            }
        }
        let due = fact.deadline.and_then(dates::Date::exact_time);
        let mut event = None;
        let basis = match filter.date_by {
            Basis::Deadline => fact.all_day.or_else(|| fact.deadline.map(|d| d.day)),
            Basis::Completed => item.completed_at.and_then(day),
            Basis::Received => {
                let selected = receipts
                    .iter()
                    .filter(|(_, _, chosen)| *chosen)
                    .map(|(_, at, _)| *at);
                if application {
                    selected
                        .filter(|&at| self.accepts_day(day(at), None))
                        .max()
                        .and_then(day)
                } else {
                    selected.min().and_then(day)
                }
            }
            Basis::Activity => {
                let accepts = |kind: &str| {
                    filter.activity_types.is_empty() || filter.activity_types.contains(kind)
                };
                if accepts("RECEIVED") {
                    let first = if application {
                        receipts
                            .iter()
                            .filter(|(_, at, chosen)| *chosen && self.accepts_day(day(*at), None))
                            .max_by_key(|(_, at, _)| at)
                    } else {
                        receipts
                            .iter()
                            .min_by_key(|(_, at, chosen)| (*at, !*chosen))
                    };
                    if let Some(&(source, at, true)) =
                        first.filter(|(_, at, _)| self.accepts_day(day(*at), None))
                    {
                        event = Some(actions::Activity::new("RECEIVED", source, at));
                    }
                }
                for change in &fact.activity {
                    if !accepts(&change.kind)
                        || !self.platform(&change.source)
                        || change.at <= 0
                        || !self.accepts_day(day(change.at), None)
                    {
                        continue;
                    }
                    if application
                        && !receipts
                            .iter()
                            .any(|(_, time, chosen)| *chosen && *time == change.at)
                    {
                        continue;
                    }
                    if event.as_ref().is_none_or(|old| change.at >= old.at) {
                        event = Some(change.clone());
                    }
                }
                day(event.as_ref()?.at)
            }
        };
        if !self.accepts_day(basis, due) {
            return None;
        }
        let mut caption = Vec::new();
        if let Some(event) = &event {
            caption.push(format!("{} · {}", when(event.at), event.label()));
            let extra = event.change();
            if !extra.is_empty() {
                caption.push(extra);
            }
        } else if let Some(date) = fact.all_day {
            caption.push(format!("{date} 全天"));
        } else if let Some(date) = fact.deadline {
            caption.push(dates::display(Some(date)));
        }
        if matches!(filter.date_by, Basis::Received | Basis::Completed) {
            if let Some(date) = basis {
                let label = if filter.date_by == Basis::Received {
                    "收录"
                } else {
                    "处理"
                };
                caption.push(format!("{date} {label}"));
            }
        }
        let state = actions::state(item);
        if !state.is_empty() && !caption.contains(&state) {
            caption.push(state);
        }
        if item.sample {
            caption.push("示例".into());
        }
        let key = if item.evidence.is_empty() && item.identity.starts_with("live:sync:") {
            Some(target::hash(&item.identity))
        } else {
            item.evidence
                .iter()
                .find(|e| !e.approximate && memory::hex_key(&e.key))
                .map(|e| e.key.clone())
        };
        let entry = key.map(|key| Entry {
            reference: ItemRef { id: item.id, key },
            activity: event.as_ref().map(|e| e.key().encode()),
        });
        Some(Row {
            id: item.id,
            entry,
            title: fact.title.clone(),
            caption: caption.join(" · "),
            basis,
            due,
            activity_at: event.map_or(0, |e| e.at),
        })
    }
}

impl AgendaQuery {
    fn collect(&self, inbox: &Inbox, now: i64) -> Result<Results, String> {
        let today = day(now).ok_or(INVALID)?;
        let first = self.filters.first().ok_or(INVALID)?.date_by;
        let same = self.filters.iter().all(|f| f.date_by == first);
        let mut notes = Vec::new();
        let mut filters = Vec::new();
        for filter in &self.filters {
            let mut filter = filter.clone();
            if let Some(source) = &filter.target {
                match source.resolve(inbox) {
                    Ok(target) => filter.target = Some(target),
                    Err(err) => {
                        if !notes.contains(&err) {
                            notes.push(err);
                        }
                        continue;
                    }
                }
            }
            filters.push(filter);
        }
        let checks = filters
            .iter()
            .map(|f| Match {
                filter: f,
                bounds: f.bounds(today),
                today,
                now,
            })
            .collect::<Vec<_>>();
        let mut partitions = (0..checks.len()).map(|_| Vec::new()).collect::<Vec<_>>();
        let resolver = DeadlineResolver::from_inbox(inbox);
        let rules = ItemRules::from_inbox(inbox);
        let synced = if inbox.get("sync.journal").is_empty() {
            BTreeMap::new()
        } else {
            easyddl_syncstate::receipt_index(inbox)
        };
        for item in inbox.items.iter().filter(|i| actions::visible(i)) {
            let deadline = resolver.effective(item);
            let all_day = dates::all_day(item);
            let title = rules
                .display_on(item, all_day.or_else(|| deadline.map(|d| d.day)))
                .title;
            let activity = if self.uses_activity() {
                actions::activity(item)
            } else {
                vec![]
            };
            let fact = Fact {
                item,
                synced: synced.get(&item.id),
                title,
                deadline,
                all_day,
                activity,
            };
            for (index, check) in checks.iter().enumerate() {
                if let Some(row) = check.matches(&fact) {
                    partitions[index].push(row);
                    if !same || first != Basis::Activity {
                        break;
                    }
                }
            }
        }
        let mut positions = HashMap::new();
        let mut rows: Vec<Row> = Vec::new();
        for (index, mut partition) in partitions.into_iter().enumerate() {
            if !same {
                order(&mut partition, filters[index].date_by);
            }
            for row in partition {
                let position: &mut usize = positions.entry(row.id).or_insert(rows.len());
                if *position == rows.len() {
                    rows.push(row);
                } else if same
                    && first == Basis::Activity
                    && row.activity_at > rows[*position].activity_at
                {
                    rows[*position] = row;
                }
            }
        }
        if same {
            order(&mut rows, first);
        }
        let mut header = format!("{} · {} 项", self.summary(), rows.len());
        if !notes.is_empty() {
            header.push('\n');
            header.push_str(&notes.join("\n"));
        }
        if rows.is_empty() {
            header.push_str("\n没有符合条件的已收录事项。");
            if self.uses_targets()
                && inbox
                    .items
                    .iter()
                    .filter(|i| !i.sample)
                    .flat_map(|i| &i.evidence)
                    .any(|e| {
                        e.provenance.is_empty()
                            && self
                                .filters
                                .iter()
                                .any(|f| f.target.as_ref().is_some_and(|t| t.platform == e.channel))
                    })
            {
                header.push_str("缺少明确来源的旧记录，在再次核对来源后可参与查询。");
            }
        }
        Ok(Results {
            header,
            rows,
            footer: vec![],
        })
    }

    pub fn ids(&self, inbox: &Inbox, now: i64) -> Vec<i64> {
        self.collect(inbox, now)
            .map(|rows| rows.ids())
            .unwrap_or_default()
    }

    pub(crate) fn present(&self, inbox: &mut Inbox, now: i64, observe: bool) -> Response {
        self.show(inbox, self, now, observe, None)
    }

    fn show(
        &self,
        inbox: &mut Inbox,
        template: &Self,
        now: i64,
        observe: bool,
        prior: Option<memory::Selection>,
    ) -> Response {
        let mut results = self.collect(inbox, now)?;
        let today = day(now).ok_or(INVALID)?;
        let anchored = self.anchor(today);
        let entries = results
            .rows
            .iter()
            .map(|r| r.entry.clone())
            .collect::<Option<Vec<_>>>();
        let start = prior
            .as_ref()
            .map_or(0, |p| p.return_index(inbox, &results.ids(), now));
        let mut changed = false;
        if let Some(refs) = entries {
            if observe && !results.rows.is_empty() {
                let (mut options, observed) = crate::saved::observe(inbox, template, today)?;
                results.footer.append(&mut options);
                changed = observed;
            }
            changed |= memory::save_selection(inbox, &anchored, template, refs);
            results.footer.push((
                "存为常用查询".into(),
                ActionKind::Navigate,
                Op::Effect(Effect::Compose {
                    context: crate::Context::General,
                    text: "把刚才的查询存为".into(),
                }),
            ));
        } else {
            // Never shift ordinals around a record with a damaged reference.
            // Clear the selection rather than applying a later action to old data.
            inbox.fields.remove("agenda.results");
            inbox.set("agenda.query", anchored.json());
            changed = true;
            results
                .header
                .push_str("\n有事项的原文标识不完整，请从详情核对。");
        }
        Ok(Arc::new(results).page(start / 6 * 6).changed(changed))
    }
}

pub(crate) fn return_to_query(inbox: &mut Inbox, now: i64) -> Response {
    let previous = memory::recent_query(inbox).ok_or("还没有可返回的查询。")?;
    let prior = memory::selection(inbox);
    let template = prior
        .as_ref()
        .and_then(|p| p.template.as_ref())
        .unwrap_or(&previous)
        .clone();
    previous.show(inbox, &template, now, false, prior)
}
