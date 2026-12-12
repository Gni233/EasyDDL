//! Wire representation shared by encrypted snapshots and the local journal.
//! The version denotes features in use. Never upgrade a legacy file just to read it.
use crate::{model::*, settings, web};
use chrono::NaiveDate;
use serde::de::{self, Deserialize, Deserializer, MapAccess, SeqAccess, Visitor};
use serde_json::{json, Map, Value};
use std::fmt;
use uuid::Uuid;

// JSONObject rejects duplicate keys. The default Value decoder would silently
// keep the last one, allowing a damaged journal to hide a set of links or rows.
// Check while constructing the value so large snapshots are parsed only once.
struct Unique(Value);
impl<'de> Deserialize<'de> for Unique {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> std::result::Result<Self, D::Error> {
        deserializer.deserialize_any(UniqueVisitor).map(Self)
    }
}
struct UniqueVisitor;
impl<'de> Visitor<'de> for UniqueVisitor {
    type Value = Value;
    fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str("JSON with distinct property names")
    }
    fn visit_bool<E>(self, v: bool) -> std::result::Result<Value, E> {
        Ok(v.into())
    }
    fn visit_i64<E>(self, v: i64) -> std::result::Result<Value, E> {
        Ok(v.into())
    }
    fn visit_u64<E>(self, v: u64) -> std::result::Result<Value, E> {
        Ok(v.into())
    }
    fn visit_f64<E>(self, v: f64) -> std::result::Result<Value, E> {
        Ok(v.into())
    }
    fn visit_str<E>(self, v: &str) -> std::result::Result<Value, E> {
        Ok(v.into())
    }
    fn visit_string<E>(self, v: String) -> std::result::Result<Value, E> {
        Ok(v.into())
    }
    fn visit_unit<E>(self) -> std::result::Result<Value, E> {
        Ok(Value::Null)
    }
    fn visit_seq<A: SeqAccess<'de>>(self, mut values: A) -> std::result::Result<Value, A::Error> {
        let mut result = Vec::new();
        while let Some(Unique(value)) = values.next_element::<Unique>()? {
            result.push(value);
        }
        Ok(Value::Array(result))
    }
    fn visit_map<M: MapAccess<'de>>(self, mut entries: M) -> std::result::Result<Value, M::Error> {
        let mut result = Map::new();
        while let Some(key) = entries.next_key::<String>()? {
            if let serde_json::map::Entry::Vacant(slot) = result.entry(key) {
                slot.insert(entries.next_value::<Unique>()?.0);
            } else {
                return Err(de::Error::custom("duplicate property"));
            }
        }
        Ok(Value::Object(result))
    }
}
pub(crate) fn parse(input: &[u8]) -> Result<Value> {
    serde_json::from_slice::<Unique>(input)
        .map(|v| v.0)
        .map_err(|_| INVALID.into())
}

pub(crate) fn string(v: &Value) -> Result<&str> {
    v.as_str().ok_or_else(|| INVALID.into())
}
pub(crate) fn array(v: &Value) -> Result<&[Value]> {
    v.as_array()
        .map(Vec::as_slice)
        .ok_or_else(|| INVALID.into())
}
pub(crate) fn object(v: &Value) -> Result<&Map<String, Value>> {
    v.as_object().ok_or_else(|| INVALID.into())
}
pub(crate) fn number(v: &Value) -> Result<i64> {
    v.as_i64().ok_or_else(|| INVALID.into())
}
fn boolean(v: &Value) -> Result<bool> {
    v.as_bool().ok_or_else(|| INVALID.into())
}
fn maybe<T>(v: &Value, read: impl FnOnce(&Value) -> Result<T>) -> Result<Option<T>> {
    if v.is_null() {
        Ok(None)
    } else {
        read(v).map(Some)
    }
}
pub(crate) fn id(raw: &str) -> Result<Uuid> {
    check(raw.len() == 36)?;
    Uuid::parse_str(raw).map_err(|_| "同步标识无效。".into())
}
pub(crate) fn uuid(v: &Value) -> Result<Uuid> {
    id(string(v)?)
}
pub(crate) fn date(v: &Value) -> Result<NaiveDate> {
    let s = string(v)?;
    let d = s.parse::<NaiveDate>().map_err(|_| INVALID)?;
    check(s == d.to_string())?;
    Ok(d)
}
fn stamp(v: &Value, clock: i64, size: usize) -> Result<Stamp> {
    check(array(v)?.len() == size)?;
    let count = number(&v[0])?;
    check(count > 0 && count <= clock)?;
    Ok(Stamp {
        count,
        device: uuid(&v[1])?,
    })
}
fn field<T>(v: &Value, clock: i64, read: impl FnOnce(&Value) -> Result<T>) -> Result<Field<T>> {
    Ok(Field {
        stamp: stamp(v, clock, 3)?,
        value: read(&v[2])?,
    })
}
fn optional_field<T>(
    v: Option<&Value>,
    clock: i64,
    read: impl FnOnce(&Value) -> Result<T>,
) -> Result<Option<Field<T>>> {
    v.map(|v| field(v, clock, read)).transpose()
}
fn write_field<T>(f: &Field<T>, v: Value) -> Value {
    json!([f.stamp.count, f.stamp.device, v])
}
fn read_summary(parts: &[Value]) -> Result<Summary> {
    check(parts.len() >= 3)?;
    let s = Summary {
        kind: string(&parts[0])?.into(),
        title: string(&parts[1])?.into(),
        collected: number(&parts[2])?,
    };
    s.validate()?;
    Ok(s)
}
fn read_deadline(v: &Value, registered: bool) -> Result<Deadline> {
    let parts = array(v)?;
    check(parts.len() == 4 || !registered && parts.len() == 3)?;
    let d = Deadline {
        time: maybe(&v[0], number)?,
        day: maybe(&v[1], date)?,
        approximate: boolean(&v[2])?,
        corrected: parts.get(3).map(boolean).transpose()?.unwrap_or(false),
    };
    d.validate()?;
    Ok(d)
}
fn source(v: &Value) -> Result<Deadline> {
    let d = read_deadline(v, true)?;
    check(!d.corrected)?;
    Ok(d)
}
fn manual(v: &Value) -> Result<Manual> {
    let d = maybe(v, |d| read_deadline(d, true))?;
    check(d.is_none_or(|d| d.corrected))?;
    Ok(Manual(d))
}
fn deadline(d: Deadline) -> Value {
    json!([
        d.time,
        d.day.map(|d| d.to_string()),
        d.approximate,
        d.corrected
    ])
}
fn manual_value(m: Manual) -> Value {
    m.0.map(deadline).unwrap_or(Value::Null)
}
fn completion(status: &Value, time: &Value, basis: Option<&Value>) -> Result<Completion> {
    let c = Completion {
        status: serde_json::from_value(status.clone()).map_err(|_| INVALID)?,
        time: maybe(time, number)?,
        basis: basis.map(|b| maybe(b, number)).transpose()?.flatten(),
    };
    c.validate()?;
    Ok(c)
}
fn read_outcome(v: &Value) -> Result<Outcome> {
    check(array(v)?.len() == 3)?;
    let outcome = Outcome {
        status: serde_json::from_value(v[0].clone()).map_err(|_| INVALID)?,
        checked: number(&v[1])?,
        verified: boolean(&v[2])?,
    };
    outcome.validate()?;
    Ok(outcome)
}
fn outcome(o: Outcome) -> Value {
    json!([o.status, o.checked, o.verified])
}
fn reminder(v: &Value) -> Result<Option<i32>> {
    maybe(v, |v| {
        let n = number(v)?;
        check((0..=10_080).contains(&n))?;
        Ok(n as i32)
    })
}

impl Portable {
    pub fn snapshot(&self) -> Value {
        let mut values = vec![
            json!(self.summary.kind),
            json!(self.summary.title),
            json!(self.summary.collected),
            deadline(self.deadline()),
            json!(self.completion.status),
            json!(self.completion.time),
            json!(self.reminder),
        ];
        let course = self.outcome.is_some() || self.completion.basis.is_some();
        if course || self.needs_registers() {
            values.push(self.source.map(deadline).unwrap_or(Value::Null));
            values.push(
                self.manual
                    .map(|m| json!([manual_value(m)]))
                    .unwrap_or(Value::Null),
            );
        }
        if course {
            values.push(self.outcome.map(outcome).unwrap_or(Value::Null));
            values.push(json!(self.completion.basis));
        }
        Value::Array(values)
    }
    pub fn read_snapshot(v: &Value) -> Result<Self> {
        let a = array(v)?;
        check(matches!(a.len(), 7 | 9 | 11))?;
        let course = a.len() == 11;
        let effective = read_deadline(&a[3], a.len() > 7)?;
        let mut p = Portable {
            summary: read_summary(a)?,
            completion: completion(&a[4], &a[5], a.get(10))?,
            reminder: reminder(&a[6])?,
            source: None,
            manual: None,
            outcome: None,
            receipts: Receipts::new(),
        };
        if a.len() == 7 {
            p.set_legacy(effective);
        } else {
            p.source = maybe(&a[7], source)?;
            p.manual = maybe(&a[8], |m| {
                check(array(m)?.len() == 1)?;
                manual(&m[0])
            })?;
            if course {
                p.outcome = maybe(&a[9], read_outcome)?;
                check(p.outcome.is_some() || p.completion.basis.is_some())?;
            }
            check(p.deadline() == effective)?;
        }
        p.validate()?;
        Ok(p)
    }
}

impl Row {
    fn read(v: &Value, clock: i64, format: i64) -> Result<Self> {
        let independent = format >= 16;
        let official = format >= 17;
        let row = object(v)?;
        let deleted = row.get("deleted");
        let has_register = row.contains_key("sourceDeadline") || row.contains_key("manualDeadline");
        check(
            !(independent && row.contains_key("deadline"))
                && !(has_register && (!independent || deleted.is_some())),
        )?;
        check(!(row.contains_key("courseOutcome") && (!official || deleted.is_some())))?;
        if let Some(dead) = deleted {
            check(!official || !row.contains_key("completion"))?;
            return Ok(Self::Deleted(stamp(dead, clock, 2)?));
        }
        let summary = field(&v["summary"], clock, |s| read_summary(array(s)?))?;
        let source = if independent {
            optional_field(row.get("sourceDeadline"), clock, source)?
        } else {
            Some(field(&v["deadline"], clock, |d| read_deadline(d, false))?)
        };
        let manual = optional_field(row.get("manualDeadline"), clock, manual)?;
        let completion = field(&v["completion"], clock, |v| {
            let c = array(v)?;
            check(c.len() == if official { 3 } else { 2 })?;
            completion(&c[0], &c[1], c.get(2))
        })?;
        let outcome = optional_field(row.get("courseOutcome"), clock, read_outcome)?;
        let reminder = field(&v["reminder"], clock, reminder)?;
        let mut receipts = Receipts::new();
        if let Some(r) = row.get("receipts") {
            check(format >= 3)?;
            for (key, value) in object(r)? {
                let at = number(value)?;
                check(SOURCES.contains(&key.as_str()) && at > 0)?;
                receipts.insert(key.clone(), at);
            }
        }
        let live = Live {
            summary,
            source,
            manual,
            completion,
            outcome,
            reminder,
            receipts,
        };
        live.validate_course(official)?;
        Ok(Self::Live(Box::new(live)))
    }

    fn write(&self, id: Uuid, independent: bool, official: bool) -> Value {
        let mut data = json!({"id":id});
        match self {
            Self::Deleted(stamp) => {
                data["deleted"] = json!([stamp.count, stamp.device]);
            }
            Self::Live(r) => {
                let summary = &r.summary.value;
                data["summary"] = write_field(
                    &r.summary,
                    json!([summary.kind, summary.title, summary.collected]),
                );
                if let Some(d) = &r.source {
                    data[if independent {
                        "sourceDeadline"
                    } else {
                        "deadline"
                    }] = write_field(d, deadline(d.value));
                }
                if let Some(d) = &r.manual {
                    data["manualDeadline"] = write_field(d, manual_value(d.value));
                }
                let c = r.completion.value;
                let completion = if official {
                    json!([c.status, c.time, c.basis])
                } else {
                    json!([c.status, c.time])
                };
                if let Some(o) = &r.outcome {
                    data["courseOutcome"] = write_field(o, outcome(o.value));
                }
                data["completion"] = write_field(&r.completion, completion);
                data["reminder"] = write_field(&r.reminder, json!(r.reminder.value));
                if !r.receipts.is_empty() {
                    data["receipts"] = json!(r.receipts);
                }
            }
        }
        data
    }
}

fn read_map(
    v: Option<&Value>,
    clock: i64,
    max: usize,
    read: impl Fn(&str, &Value) -> Result<Value>,
) -> Result<Registers> {
    let mut result = Registers::new();
    if let Some(v) = v {
        let rows = object(v)?;
        check(rows.len() <= max)?;
        for (key, encoded) in rows {
            result.insert(key.clone(), field(encoded, clock, |val| read(key, val))?);
        }
    }
    Ok(result)
}
fn check_feature(
    obj: &Map<String, Value>,
    key: &str,
    format: i64,
    min: i64,
    required_through: i64,
) -> Result<()> {
    if obj.contains_key(key) && format < min
        || !obj.contains_key(key) && (min..=required_through).contains(&format)
    {
        return Err(MISMATCH.into());
    }
    Ok(())
}

impl State {
    pub fn read(v: &Value) -> Result<Self> {
        let format = number(&v["format"])?;
        if format > 18 {
            return Err(NEWER.into());
        }
        check(format > 0)?;
        let data = object(v)?;
        let clock = number(&v["clock"])?;
        check((0..=MAX_CLOCK).contains(&clock))?;
        let mut state = Self::default();
        state.clock = clock;
        state.independent = format >= 16;
        state.official = format >= 17;
        let entries = array(&v["items"])?;
        check(entries.len() <= MAX_ITEMS)?;
        for row in entries {
            let id = uuid(&row["id"])?;
            check(
                state
                    .rows
                    .insert(id, Row::read(row, clock, format)?)
                    .is_none(),
            )?;
        }
        check_feature(data, "agendaDefaults", format, 2, 2)?;
        check_feature(data, "actionRedirects", format, 4, 4)?;
        check_feature(data, "savedQueries", format, 5, 6)?;
        check_feature(data, "publicWebsites", format, 9, 9)?;
        check_feature(data, "cutoffLabels", format, 12, 12)?;
        if let Some(aliases) = data.get("actionRedirects") {
            let entries = array(aliases)?;
            check(entries.len() <= MAX_ITEMS)?;
            for pair in entries {
                check(
                    array(pair)?.len() == 2
                        && state
                            .redirects
                            .insert(uuid(&pair[0])?, uuid(&pair[1])?)
                            .is_none(),
                )?;
            }
        }
        if let Some(labels) = data.get("cutoffLabels") {
            state.labels = settings::read_labels(labels)?;
            check(!state.labels.is_empty())?;
        }
        check(data.contains_key("intake") == data.contains_key("rules"))?;
        state.intake = optional_field(data.get("intake"), clock, settings::intake)?;
        state.rules = optional_field(data.get("rules"), clock, settings::items)?;
        state.defaults = read_map(
            data.get("agendaDefaults"),
            clock,
            4,
            settings::agenda_default,
        )?;
        state.queries = read_map(
            data.get("savedQueries"),
            clock,
            MAX_QUERIES,
            settings::saved_query,
        )?;
        state.sites = read_map(data.get("publicWebsites"), clock, MAX_SITES, web::candidate)?;
        check(!data.contains_key("publicWebsites") || !state.sites.is_empty())?;
        let needed = state.format();
        let rules = settings::rule_format(state.rules.as_ref().map(|f| &f.value));
        if format < needed
            || (format == 18) != (rules == 18)
            || matches!(format, 14 | 15) && format != rules
        {
            return Err(MISMATCH.into());
        }
        state.finish()?;
        Ok(state)
    }
    fn format(&self) -> i64 {
        let mut format = 1;
        if !self.defaults.is_empty() {
            format = 2;
        }
        if !self.redirects.is_empty() {
            format = 4;
        }
        if !self.queries.is_empty() {
            format = if self
                .queries
                .values()
                .any(|f| settings::has_target(&f.value["query"]))
            {
                6
            } else {
                5
            };
        }
        if let Some(r) = &self.intake {
            format = format.max(settings::intake_format(&r.value));
        }
        if !self.sites.is_empty() {
            format = if self.sites.values().any(|f| f.value["section"] == "NOTICES") {
                11
            } else {
                9
            };
        }
        for (id, row) in &self.rows {
            if id.get_version_num() == 5 {
                format = 11;
                break;
            }
            if let Some(l) = row.live() {
                if id.get_version_num() == 3 && l.summary.value.kind == "SCHEDULE" {
                    format = format.max(10);
                }
                if !l.receipts.is_empty() {
                    format = format.max(3);
                }
            }
        }
        if !self.labels.is_empty() {
            format = 12;
        }
        if self.independent {
            format = 16;
        }
        if self.official {
            format = 17;
        }
        format.max(settings::rule_format(self.rules.as_ref().map(|f| &f.value)))
    }
    pub fn write(&self) -> Result<Value> {
        let format = self.format();
        if format == 18 && !self.official {
            let mut migrated = self.clone();
            migrated.migrate(true, true)?;
            return migrated.write();
        }
        let mut rows: Vec<_> = self.rows.iter().collect();
        rows.sort_unstable_by_key(|(id, _)| java_key(**id));
        let entries = rows
            .into_iter()
            .map(|(&id, row)| row.write(id, self.independent, self.official))
            .collect();
        let mut data = json!({"format":format,"clock":self.clock});
        data["items"] = Value::Array(entries);
        if let Some(rule) = &self.intake {
            data["intake"] = write_field(rule, rule.value.clone());
        }
        if let Some(rule) = &self.rules {
            data["rules"] = write_field(rule, rule.value.clone());
        }
        for (name, table) in [
            ("agendaDefaults", &self.defaults),
            ("savedQueries", &self.queries),
            ("publicWebsites", &self.sites),
        ] {
            if !table.is_empty() {
                data[name] = Value::Object(
                    table
                        .iter()
                        .map(|(k, f)| (k.clone(), write_field(f, f.value.clone())))
                        .collect(),
                );
            }
        }
        if !self.redirects.is_empty() {
            let mut aliases: Vec<_> = self.redirects.iter().collect();
            aliases.sort_unstable_by_key(|(from, _)| java_key(**from));
            data["actionRedirects"] = json!(aliases);
        }
        if !self.labels.is_empty() {
            data["cutoffLabels"] = settings::write_labels(&self.labels)?;
        }
        Ok(data)
    }
}
