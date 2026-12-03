(() => {
    const isChaoxing = url => url.protocol === 'https:' && !url.port && !url.username && !url.password &&
        (url.hostname === 'chaoxing.com' || url.hostname.endsWith('.chaoxing.com') ||
            ['mooc.ucas.edu.cn', 'mooc.mooc.ucas.edu.cn'].includes(url.hostname)) &&
        !/^(passport\d*|sso|cas)\./i.test(url.hostname);
    const here = new URL(location.href);
    if (!isChaoxing(here) || /login|signin|passport|captcha/i.test(here.pathname)) return null;
    const capturedAt = Date.now();

    // Read the rendered list only. Some student layouts put the list in a separate frame.
    const clean = value => (value || '').replace(/\s+/g, ' ').trim();
    const visible = element => element.getClientRects().length && !element.closest('[hidden], [aria-hidden="true"]') &&
        getComputedStyle(element).visibility === 'visible';
    const openStatus = /^(未交|未提交|未完成|待提交|待作答|待完成|去作答|继续作答|可补交|补交|未作答|待重做)$/;
    const closedStatus = /^(已交|已提交|已完成|已批阅|待批阅|待互评|已截止|已结束|未开始|不可补交|逾期未交)$/;
    const submittedStatus = /^(已交|已提交|已完成|已批阅|待批阅|待互评)$/;
    const isStatus = value => openStatus.test(value) || closedStatus.test(value);
    const emptyStatus = /^(暂无作业|没有作业|暂时没有作业|暂无数据|没有符合条件的作业)[。！!~～]?$/;
    const stamp = /^(?:(\d{4})\s*[.\/年-]\s*)?(\d{1,2})\s*[.\/月-]\s*(\d{1,2})\s*[日号]?(?:\s*(?:T\s*)?(\d{1,2})[:：](\d{2})(?::(\d{2})(?:\.(\d{1,3}))?)?\s*(Z|[+-]\d{2}:\d{2})?)?$/i;
    const calendar = /(?:\d{4}\s*[.\/年-]\s*)?\d{1,2}\s*[.\/月-]\s*\d{1,2}(?:\s*[日号])?/.source;
    const wallClock = /(?:T\s*)?\d{1,2}[:：]\d{2}(?::\d{2}(?:\.\d{1,3})?)?(?:\s*(?:Z|[+-]\d{2}:\d{2}))?/.source;
    const exact = calendar + '\\s*' + wallClock;
    const deadline = new RegExp(/(?:^|[\s；;，。])(?:(?:作业|作答|提交|补交|开放)\s*)?(?:截止|截至|结束)(?:时间|日期)?\s*(?:为|于)?\s*[:：]?\s*/.source
        + '(' + calendar + '(?:\\s*' + wallClock + ')?)(?!\\d)', 'gi');
    const scheduled = new RegExp(/(?:作答|提交|开放)(?:时间|日期)\s*[:：]?\s*/.source
        + exact + /\s*(?:至|到|[~～–—])\s*/.source + '(' + exact + ')(?!\\d)', 'gi');
    const cutoffLabel = /^(?:(?:作业|作答|提交|补交|开放)\s*)?(?:截止|截至|结束)(?:时间|日期)?\s*(?:为|于)?\s*[:：]?$/;
    const otherClock = /^(?:(?:作业|作答|开放|提交)\s*)?(?:开始|起始|开考|发布|创建|更新|修改|已提交)(?:时间|日期)|^距.{0,18}(?:开始|开考|开放)/;
    const cutoffFields = '.deadline, .deadline-time, [data-deadline], [data-deadline-at]';
    const countdownFields = '.countdown, [data-countdown]';
    const timedFields = 'time[datetime], .time, [data-end-time], ' + cutoffFields + ', ' + countdownFields;

    const pad = part => String(part).padStart(2, '0');
    const formatStamp = ({year, month, day, clock}) =>
        (year === null ? '' : year + '-') + pad(month) + '-' + pad(day) + (clock ? ' ' + clock : '');
    const parseStamp = (value, absolute = false) => {
        const match = stamp.exec(clean(value));
        if (!match) return null;
        const [, y, m, d, h, min, s, fraction, offset] = match;
        let year = y ? Number(y) : null;
        let month = Number(m), day = Number(d);
        let hour = h === undefined ? null : Number(h), minute = Number(min);
        const second = s === undefined ? null : Number(s);
        const millis = fraction ? Number(fraction.padEnd(3, '0')) : 0;
        const validationYear = year === null ? 2000 : year;
        const utc = new Date(Date.UTC(validationYear, month - 1, day, hour || 0, minute || 0, second || 0, millis));
        if (utc.getUTCFullYear() !== validationYear || utc.getUTCMonth() !== month - 1 || utc.getUTCDate() !== day ||
            hour > 23 || minute > 59 || second > 59 || absolute && (year === null || hour === null)) return null;
        if (offset && offset.toUpperCase() !== 'Z') {
            const offsetHours = Number(offset.slice(1, 3)), offsetMinutes = Number(offset.slice(4));
            if (!year || offsetHours > 23 || offsetMinutes > 59) return null;
            const minutes = (offsetHours * 60 + offsetMinutes) * (offset[0] === '-' ? -1 : 1);
            utc.setTime(utc.getTime() - minutes * 60000);
        }
        if (offset) {
            if (!year) return null;
            year = utc.getFullYear(); month = utc.getMonth() + 1; day = utc.getDate();
            hour = utc.getHours(); minute = utc.getMinutes();
        }
        if (year !== null && hour !== null) {
            // The native deadline field stores local wall time to the minute.
            const local = new Date(year, month - 1, day, hour, minute);
            if (local.getHours() !== hour || local.getMinutes() !== minute ||
                offset && local.getTime() !== Math.floor(utc.getTime() / 60000) * 60000) return null;
        }
        const clock = hour === null ? '' : pad(hour) + ':' + pad(minute);
        const date = {year, month, day, clock, second};
        date.formatted = absolute || offset || second !== null ? formatStamp(date) : clean(value);
        return date;
    };
    const matches = (pattern, text) => {
        const scan = new RegExp(pattern);
        const dates = [];
        let match;
        while ((match = scan.exec(text)) !== null) {
            const date = parseStamp(match[1]);
            if (date) dates.push(date);
        }
        return dates;
    };
    const combine = (values, initial = null) => {
        let date = initial;
        for (const value of values) {
            if (date && (date.month !== value.month || date.day !== value.day ||
                date.year !== null && value.year !== null && date.year !== value.year ||
                date.clock && value.clock && (date.clock !== value.clock ||
                    date.second !== null && value.second !== null && date.second !== value.second))) return {conflict: true};
            const year = date && date.year !== null ? date.year : value.year;
            if (!date || !date.clock && value.clock || date.year === null && value.year !== null && date.clock === value.clock) date = value;
            if (date.year === null && year !== null) {
                date = Object.assign({}, date, {year});
                date.formatted = formatStamp(date);
            }
        }
        return {date};
    };
    const fieldLabels = (node, row) => {
        const labels = [clean(node.getAttribute('aria-label'))];
        for (const id of (node.getAttribute('aria-labelledby') || '').split(/\s+/).filter(Boolean)) {
            const label = document.getElementById(id);
            if (label && row.contains(label) && visible(label)) labels.push(clean(label.innerText));
        }
        for (let part = node; part && part !== row; part = part.parentElement) {
            const previous = part.previousSibling;
            if (previous && previous.nodeType === 3 && clean(previous.textContent)) labels.push(clean(previous.textContent));
            else if (part.previousElementSibling && visible(part.previousElementSibling)) {
                labels.push(clean(part.previousElementSibling.innerText));
            }
        }
        return labels;
    };
    const structuredDeadlines = row => {
        const dates = [];
        for (const node of row.querySelectorAll(timedFields)) {
            if (!visible(node)) continue;
            const labels = fieldLabels(node, row);
            if (labels.some(label => otherClock.test(label)) || otherClock.test(clean(node.innerText))) continue;
            const named = labels.some(label => cutoffLabel.test(label));
            const field = node.closest(cutoffFields);
            const countdown = node.closest(countdownFields);
            const structured = field && field !== row && row.contains(field)
                || countdown && countdown !== row && row.contains(countdown) && /^剩余\s*(?:时间)?\s*[:：]?\s*\d/.test(clean(countdown.innerText));
            const tooltip = matches(deadline, clean(node.title));
            dates.push(...tooltip.filter(date => date.year !== null && date.clock));
            if (!named && !structured && !tooltip.length) continue;
            const displayed = parseStamp(node.innerText);
            if (displayed && (!displayed.clock || displayed.year !== null)) dates.push(displayed);
            for (const name of ['datetime', 'data-deadline', 'data-deadline-at', 'data-end-time', 'data-countdown']) {
                const date = parseStamp(node.getAttribute(name), true);
                if (date) dates.push(date);
            }
        }
        return dates;
    };
    const rowDeadline = (row, singleIdentity) => {
        const text = clean(row.innerText);
        const labeled = combine(matches(deadline, text));
        if (labeled.conflict) return '';
        if (labeled.date && labeled.date.clock) return labeled.date.formatted;
        const range = combine(matches(scheduled, text), labeled.date);
        if (range.conflict) return labeled.date ? labeled.date.formatted : '';
        if (!singleIdentity || range.date && range.date.clock) return range.date ? range.date.formatted : '';
        const structured = combine(structuredDeadlines(row), range.date);
        const date = structured.conflict ? range.date : structured.date;
        return date ? date.formatted : '';
    };
    const leaves = [...document.querySelectorAll('body *')].filter(node =>
        node.childElementCount === 0 && node.textContent.length < 120 && visible(node));
    const labels = new Set(leaves.map(node => clean(node.innerText)));
    const listRoute = /(?:^|\/)(?:studentworklist|worklist|work-list|getworklist|listwork|list)(?:[./]|$)/i;
    const list = /work|作业/i.test(here.pathname) && listRoute.test(here.pathname)
        || labels.has('全部') && labels.has('已完成') && labels.has('未完成') && labels.has('作业');
    if (!list) return null;

    const courseLabel = [...document.querySelectorAll('[data-course-name], .course-name, .courseName, .course-title, .courseTitle')]
        .find(visible);
    const course = clean(courseLabel && (courseLabel.getAttribute('data-course-name') || courseLabel.innerText)).slice(0, 160);
    const ids = ['courseId', 'clazzId', 'classId', 'cpi', 'workId', 'answerId', 'workAnswerId', 'workRelationId', 'homeworkId'];
    const workIds = ids.slice(4);
    const route = url => {
        const result = new URL(url.origin + url.pathname);
        for (const key of ids) {
            const field = [...url.searchParams].find(([name]) => name.toLowerCase() === key.toLowerCase());
            if (field && /^[a-z0-9_-]{1,100}$/i.test(field[1])) result.searchParams.set(key, field[1]);
        }
        return result;
    };
    const page = route(here);
    const assignmentIdentity = url => {
        const query = new URL(url).searchParams;
        query.delete('cpi');
        query.sort();
        return query.toString();
    };
    const assignmentLink = row => {
        const declaredTarget = row.matches('li[data][onclick]') && /^\s*goTask\(this\)\s*;?\s*$/.test(row.getAttribute('onclick'))
            ? row.getAttribute('data') : '';
        const anchors = [row.closest('a[href]'), ...row.querySelectorAll('a[href]')].filter(link => link && visible(link));
        let primary;
        const identities = new Set();
        const previews = new Map();
        for (const address of [declaredTarget, ...anchors.map(link => link.href)].filter(Boolean)) {
            let url;
            try { url = new URL(address, here); } catch (_) { continue; }
            if (url.protocol === 'http:' && !url.port) url.protocol = 'https:';
            if (!isChaoxing(url) || !/\/(?:work|homework)\/(?:task|dowork|dohomework(?:new)?|detail|answer|read|view)\/?$/i.test(url.pathname)) continue;
            const safe = route(url);
            if (!workIds.some(key => safe.searchParams.has(key))) continue;
            identities.add(safe.origin + '|' + assignmentIdentity(safe.href));
            if (!primary) primary = {url: safe.href, launchUrl: url.href};
            if (address !== declaredTarget && url.origin === here.origin &&
                /\/(?:work|homework)\/(?:detail|read|view)\/?$/i.test(url.pathname)) {
                const identity = assignmentIdentity(safe.href);
                const candidates = previews.get(identity) || new Set();
                candidates.add(safe.href);
                previews.set(identity, candidates);
            }
        }
        if (!primary) return {url: ''};
        if (identities.size === 1 && new URL(primary.url).origin === here.origin) primary.singleIdentity = true;
        const matching = previews.get(assignmentIdentity(primary.url));
        if (matching && matching.size === 1 && new URL(primary.url).origin === here.origin) primary.previewUrl = [...matching][0];
        return primary;
    };
    const rowOf = node => {
        for (let row = node.parentElement, level = 0; row && level < 6 && row !== document.body; row = row.parentElement, level++) {
            const lines = (row.innerText || '').split(/\n+/).map(clean).filter(Boolean);
            if (lines.length > 10 || row.querySelectorAll('li, tr').length > 1) break;
            const states = lines.filter(isStatus);
            if (!states.length || lines.some(line => /^(全部|筛选)$/.test(line))) continue;
            const title = lines.find(line => line.length >= 2 && line.length <= 160 &&
                !isStatus(line) && !/^(?:作业|全部|筛选|查看|详情)$|^(?:剩余\s*(?:时间|\d)|截止(?:时间|日期|[:：])|截至\s*\d|结束(?:时间|日期|[:：])|\d{4}[-/]\d)/.test(line) &&
                !/^(\d+(?:\.\d+)?\s*分|\d+班)$/.test(line));
            if (title) return {title, row: row.closest('li, tr, [role="row"]') || row.closest('a[href]') || row};
        }
        return null;
    };
    const rows = [];
    const closedRows = [];
    const completed = [];
    const explicitCompleted = [];
    const pendingConflicts = [];
    const seen = new Set();
    let skipped = 0;
    let inspected = 0;
    let unresolvedPending = false;
    let unresolvedClosed = false;
    for (const node of leaves) {
        const status = clean(node.innerText);
        if (!isStatus(status)) continue;
        const parsed = rowOf(node);
        if (!parsed) {
            if (status !== '未完成' && status !== '已完成') skipped++;
            if (openStatus.test(status) && status !== '未完成') unresolvedPending = true;
            continue;
        }
        if (seen.has(parsed.row)) continue;
        seen.add(parsed.row);
        inspected++;
        const lines = parsed.row.innerText.split(/\n+/).map(clean).filter(Boolean);
        const canMakeUp = lines.some(line => /^(可补交|补交)$/.test(line));
        const canSubmit = canMakeUp || !lines.some(line => closedStatus.test(line) || /^(?:作业)?(?:已截止|已结束|不可补交)/.test(line));
        const time = [...parsed.row.querySelectorAll('.time, [data-countdown], .countdown')].find(visible);
        if (!openStatus.test(status) && !canMakeUp || !canSubmit) {
            const target = assignmentLink(parsed.row);
            const date = rowDeadline(parsed.row, target.singleIdentity);
            const pendingHere = lines.some(line => openStatus.test(line));
            const submittedHere = lines.find(line => line !== '已完成' && submittedStatus.test(line));
            const archivedStatus = pendingHere ? '待核对' : submittedHere || lines.find(line => closedStatus.test(line));
            if (archivedStatus && target.singleIdentity && closedRows.length < 300) {
                closedRows.push({title: parsed.title, status: archivedStatus, deadline: date, url: target.url, launchUrl: target.launchUrl});
            } else if (archivedStatus) unresolvedClosed = true;
            if (pendingHere) {
                if (target.singleIdentity && pendingConflicts.length < 300) pendingConflicts.push(target.url);
                else unresolvedPending = true;
            } else if (lines.some(line => submittedStatus.test(line))) {
                if (target.url && completed.length < 300) {
                    completed.push(target.url);
                    if (target.singleIdentity && lines.some(line => line !== '已完成' && submittedStatus.test(line))) explicitCompleted.push(target.url);
                } else if (target.url) {
                    skipped++;
                }
            }
            continue;
        }
        const countdown = [clean(time && time.innerText), ...lines].find(value => /^剩余\s*(?:时间)?\s*[:：]?\s*\d/.test(value));
        const timeText = (countdown || '').slice(0, 80);
        if (rows.length >= 300) { skipped++; unresolvedPending = true; continue; }
        const {url, launchUrl, previewUrl, singleIdentity} = assignmentLink(parsed.row);
        if (!url || !singleIdentity) unresolvedPending = true;
        const date = rowDeadline(parsed.row, singleIdentity);
        rows.push({title: parsed.title, status: canMakeUp ? '可补交' : status, deadline: date, timeText, url, launchUrl, previewUrl});
    }
    const empty = [...labels].some(value => emptyStatus.test(value));
    const canAdvance = element => visible(element) && !element.closest('[disabled], [aria-disabled="true"], .disabled');
    const more = leaves.some(node => canAdvance(node) && /^(下一页|下页|加载更多|查看更多作业)$/.test(clean(node.innerText)));
    const earlier = leaves.some(node => canAdvance(node) && /^(上一页|上页)$/.test(clean(node.innerText))) ||
        [...here.searchParams].some(([name, value]) => /^\d+$/.test(value) &&
            (/^(page|pageNum|pageNo|currentPage|pageIndex)$/i.test(name) && Number(value) > 1 ||
                /^(offset|startIndex)$/i.test(name) && Number(value) > 0));
    const nextLinks = [...document.querySelectorAll('a[href]')].filter(link => canAdvance(link) &&
        (/^(下一页|下页)$/.test(clean(link.innerText)) || link.rel.split(/\s+/).includes('next')));
    const previousLinks = [...document.querySelectorAll('a[href]')].filter(link => canAdvance(link) &&
        (/^(上一页|上页)$/.test(clean(link.innerText)) || link.rel.split(/\s+/).includes('prev')));
    const pageTarget = links => {
        const targets = new Set();
        for (const link of links) {
            try {
                const target = new URL(link.getAttribute('href'), here);
                if (target.protocol === 'http:' && !target.port) target.protocol = 'https:';
                target.hash = '';
                if (isChaoxing(target) && target.origin === here.origin && target.pathname === here.pathname &&
                    target.search !== here.search) targets.add(target.href);
            } catch (_) { /* Ignore navigation outside the assignment list. */ }
        }
        return targets.size === 1 ? [...targets][0] : '';
    };
    return {course, page: page.href, listUrl: here.href, capturedAt, inspected, skipped, empty, more: more || nextLinks.length > 0,
        next: pageTarget(nextLinks), earlier: earlier || previousLinks.length > 0, previous: pageTarget(previousLinks),
        rows, closedRows, completed, explicitCompleted, pendingConflicts, unresolvedPending, unresolvedClosed};
})()
