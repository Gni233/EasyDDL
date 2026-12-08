(() => {
    const preview = typeof easyddlWorkPreview !== 'undefined' ? easyddlWorkPreview : null;
    const openAttachment = typeof easyDdlOpenAttachment === 'string' ? easyDdlOpenAttachment : '';
    const statusOnly = typeof easyDdlSubmissionStatusOnly !== 'undefined' && easyDdlSubmissionStatusOnly;
    const root = preview ? preview.root : document;
    const path = preview ? new URL(preview.url).pathname : location.pathname;
    if (!/\/(?:work|homework)\/(?:task|dowork|dohomework(?:new)?|detail|answer|read|view)\/?$/i.test(path)) return null;
    const shell = root.querySelector('.detailsHead, .work-detail, .workDetail');
    const stems = ['.mark_name', '.question-stem', '.questionStem', '.question-content', '[data-question-stem]'];
    const candidates = statusOnly ? [] : [...root.querySelectorAll(
        stems.map(stem => '.questionLi ' + stem).join(', ') + ', .question-stem, [data-question-stem]')];
    const prompts = candidates.filter(element => !candidates.some(other => other !== element && other.contains(element)));
    if (!shell && !prompts.length) return null;

    const hidden = '[hidden], script, style, template, noscript' + (preview ? ', .hidden, .d-none' : '');
    const displayed = element => {
        if (element.closest(hidden)) return false;
        if (!preview) return element.getClientRects().length && getComputedStyle(element).visibility === 'visible';
        for (let node = element; node; node = node.parentElement) {
            const style = node.style;
            if (style && (style.display === 'none' || style.visibility === 'hidden')) return false;
        }
        return true;
    };
    const visible = element => !element.closest('[aria-hidden="true"]') && displayed(element);
    const promptVisible = (element, heading) => {
        // Some official pages mark the visible heading aria-hidden because they provide a separate accessible copy.
        const excluded = element.closest('[aria-hidden="true"]');
        return (!excluded || excluded === heading) && displayed(element);
    };
    const content = [...new Set([shell, ...prompts].filter(Boolean))];
    const visibleIn = container => container === shell ? visible : element => promptVisible(element, container);
    const frameInfo = (frame, address) => {
        let src;
        try { src = new URL(frame.getAttribute('src'), address); } catch { return null; }
        const name = frame.getAttribute('filename').trim().slice(0, 240);
        const objectId = frame.getAttribute('objectid');
        return src.origin === address.origin && src.pathname === '/ananas/common-modules/attachment/insertCloud.html'
            && name && /^[A-Za-z0-9_-]{8,96}$/.test(objectId) ? {name, objectId} : null;
    };
    const frames = container => [...container.querySelectorAll('iframe.attach-iframe[filename][objectid]')].filter(visibleIn(container));
    const address = new URL(preview ? preview.url : location.href);
    if (openAttachment) {
        const match = [...new Set(content.flatMap(frames))].find(frame => {
            const file = frameInfo(frame, address);
            return file && file.objectId === openAttachment;
        });
        const document = match && match.contentDocument;
        const widget = document && document.querySelector('.attach');
        if (!widget || widget.getAttribute('data') !== openAttachment) return false;
        match.scrollIntoView({block:'center'});
        widget.click();
        return true;
    }
    const detachedText = (element, visibleNode) => {
        let value = '';
        for (const node of element.childNodes) {
            if (node.nodeType === 3) value += node.textContent;
            else if (node.nodeType === 1 && visibleNode(node)) {
                if (node.tagName === 'BR') value += '\n';
                else if (/^(P|DIV|LI|TR|H[1-6])$/.test(node.tagName)) value += '\n' + detachedText(node, visibleNode) + '\n';
                else value += detachedText(node, visibleNode);
            }
        }
        return value;
    };
    const text = (element, visibleNode = visible) => (preview
        ? detachedText(element, visibleNode).replace(/[\t ]+/g, ' ').replace(/\n\s*\n/g, '\n') : element.innerText || '').trim();
    const identityFields = /^(courseid|clazzid|classid|workid|answerid|workanswerid|workrelationid|homeworkid)$/i;
    const workIds = /^(workid|answerid|workanswerid|workrelationid|homeworkid)$/i;
    const validId = /^[A-Za-z0-9_-]{1,100}$/;
    const identityPage = current => {
        const page = new URL(current.origin + current.pathname);
        for (const [name, value] of current.searchParams) {
            if (identityFields.test(name) && validId.test(value)) page.searchParams.append(name, value);
        }
        return page;
    };
    const deadlineIdentity = current => {
        const host = current.hostname;
        if (current.protocol !== 'https:' || current.username || current.password || current.port
                || /^(?:passport\d*|sso|cas)\./i.test(host)
                || !(host === 'chaoxing.com' || host.endsWith('.chaoxing.com')
                    || host === 'mooc.ucas.edu.cn' || host === 'mooc.mooc.ucas.edu.cn')) return null;
        const keys = new Map();
        for (const [name, value] of current.searchParams) {
            if (!identityFields.test(name)) continue;
            const key = name.toLowerCase().replace(/^clazzid$/, 'classid');
            if (!validId.test(value) || keys.has(key) && keys.get(key) !== value) return null;
            keys.set(key, value);
        }
        return [...keys.keys()].some(name => workIds.test(name)) ? identityPage(current) : null;
    };

    const readStatus = () => {
        const page = deadlineIdentity(new URL(location.href));
        if (!page || !shell) return null;
        const labels = new Map([
            ['已提交', '已提交'], ['已交', '已提交'], ['提交成功', '已提交'], ['待批阅', '已提交'], ['已批阅', '已提交'], ['待互评', '已提交'],
            ['未交', '待提交'], ['未提交', '待提交'], ['待提交', '待提交'], ['可补交', '可补交'], ['待重做', '待重做'], ['退回重做', '待重做']
        ]);
        if (statusOnly) for (const label of ['已截止', '已结束', '不可补交', '逾期未交']) labels.set(label, '已截止');
        const headers = [...shell.querySelectorAll(':scope > .infoHead, :scope > div > .infoHead, :scope > .work-status')];
        const fields = headers.flatMap(header => [header, ...header.querySelectorAll('p, li, td, .submit-status, .submitStatus, [data-submission-status]')]);
        const statuses = new Set();
        let explicitSubmit = false;
        for (const field of fields.slice(0, 30)) {
            if (!visible(field)) continue;
            let transparent = false;
            for (let node = field; node; node = node.parentElement) {
                if (getComputedStyle(node).opacity === '0') { transparent = true; break; }
            }
            if (transparent) continue;
            const value = text(field).replace(/\s+/g, ' ').trim();
            const label = /^(?:作业状态|提交状态|提交结果)\s*[:：]?\s*([^\s：:]+)$/.exec(value);
            const submissionField = field.matches('.submit-status, .submitStatus, [data-submission-status]');
            const result = label ? label[1] : submissionField ? value : '';
            const status = labels.get(result);
            if (status) statuses.add(status);
            if (result === '提交成功') explicitSubmit = true;
        }
        if (statuses.size === 0) return null;
        if (statuses.size > 1) return {page: page.href, conflicting: true};
        const receipt = {page: page.href, status: [...statuses][0]};
        if (explicitSubmit) receipt.explicitSubmit = true;
        return receipt;
    };
    if (statusOnly) return preview ? null : readStatus();

    const normalize = value => value.normalize('NFKC').replace(/\s+/g, ' ').trim();
    const dateText = value => value.replace(/[年月./]/g, '-').replace(/[日号]/g, ' ').trim();
    const pad = value => value.padStart(2, '0');
    const fullMoment = value => {
        const parts = /^(\d{4})\s*-\s*(\d{1,2})\s*-\s*(\d{1,2})(?:[T ]+(\d{1,2}):(\d{2})(?::(\d{2}))?)?$/.exec(dateText(value));
        if (!parts) return null;
        const [, year, month, day, hour, minute, second] = parts;
        if (+year < 1000 || +month < 1 || +month > 12 || +day < 1 || +hour > 23 || +minute > 59 || +second > 59) return null;
        if (+day > new Date(Date.UTC(+year, +month, 0)).getUTCDate()) return null;
        return {day: `${year}-${pad(month)}-${pad(day)}`, clock: hour ? `${pad(hour)}:${minute}` : ''};
    };

    const readDeadline = () => {
        if (!shell) return '';
        const metadata = '.infoHead, .work-meta, .workMeta, .work-info, .workInfo, .work-status, .work-header, .workHeader, .detailsHead, header';
        const excluded = [
            '.work-description, .work-requirements, .requirements, .instructions',
            '.questionLi, .question-stem, .question-list, .questionList, .question, .mark_name, [data-question-id]',
            '.example, .student-answer, .answer-content, [contenteditable], blockquote, textarea, input, select',
            '.previous-deadline, .original-deadline, .old-deadline, .sr-only, .visually-hidden',
        ].join(', ');
        const metadataVisible = element => {
            if (!visible(element) || element.closest(excluded)) return false;
            for (let node = element; node; node = node.parentElement) {
                const style = preview ? node.style : getComputedStyle(node);
                if (style && (style.opacity === '0' || style.visibility === 'collapse')) return false;
            }
            return true;
        };
        const fieldText = element => {
            const pieces = [];
            for (const child of element.childNodes) {
                if (child.nodeType === 3) pieces.push(child.textContent);
                else if (child.nodeType === 1 && metadataVisible(child)) pieces.push(child.tagName === 'BR' ? ' ' : fieldText(child));
            }
            return pieces.join('');
        };
        const fields = 'p, li, td, th, dt, dd, div, span, label, strong, b, em, [role="rowheader"]';
        const scoped = (selectors, scopes) => scopes.flatMap(scope => selectors.split(', ').map(selector => scope + selector)).join(', ');
        const areas = [...shell.querySelectorAll(scoped(metadata, [':scope > ', ':scope > div > ', ':scope > header > ']))];
        if (shell.matches('.detailsHead')) areas.unshift(shell);
        const topFields = scoped(fields, [':scope > ', ':scope > dl ', ':scope > table ', ':scope > ul ', ':scope > ol ']);
        const containers = scoped('p, li, div, dt, dd, dl, table, section, header, ul, ol', [':scope > ']);
        const candidates = new Set(areas.filter(metadataVisible).flatMap(area => [
            area, ...area.querySelectorAll(area.matches('.detailsHead') ? topFields : fields)
        ]));
        const label = '(?:(?:作业|作答|提交)\\s*)?截止(?:时间|日期)?';
        const named = new RegExp(`^${label}\\s*:?$`);
        const withValue = new RegExp(`^${label}(?:\\s*:\\s*|\\s+(?=[0-9])|(?=\\d{4}[-/.年]))(.+)$`);
        const nonDeadline = /^(?:(?:原|旧|上次)(?:作业|作答|提交)?截止|(?:作业|作答|提交)?(?:发布|开始|更新))(?:时间|日期)?\s*:?$/;
        const qualified = /^(?:原|旧|历史|上次|修改前|更新前|调整前|变更前|示例|例子)\s*:?$/;
        const days = new Set();
        const clocks = new Set();
        let ambiguous = false;
        const collect = (value, element) => {
            const times = [...(element.matches('time') ? [element] : element.querySelectorAll('time'))].filter(metadataVisible);
            if (times.length > 1) { ambiguous = true; return; }
            const display = fullMoment(value);
            const machineText = normalize(times[0] && times[0].getAttribute('datetime') || '');
            const machineDate = /^(\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}(?::\d{2})?)(?:\.\d{1,3})?(?:Z|[+-]\d{2}:\d{2})?$/i.exec(machineText);
            const machine = machineDate ? fullMoment(machineDate[1]) : null;
            if (display) {
                if (machine && (machine.day !== display.day || display.clock && machine.clock !== display.clock)) ambiguous = true;
                days.add(display.day);
                if (display.clock) clocks.add(display.clock);
                return;
            }
            const short = /^(\d{1,2})\s*-\s*(\d{1,2})[ ]+(\d{1,2}):(\d{2})$/.exec(dateText(value));
            if (machine && short && machine.day.endsWith(`-${pad(short[1])}-${pad(short[2])}`)
                    && machine.clock === `${pad(short[3])}:${short[4]}`) {
                days.add(machine.day);
                clocks.add(machine.clock);
            } else if (/\d{4}\s*[-/.年]|\d{1,2}:\d{2}/.test(value)) {
                // An explicit field with several or malformed values cannot corroborate another field.
                ambiguous = true;
            }
        };
        for (const field of candidates) {
            if (!metadataVisible(field) || field.querySelector(containers)) continue;
            const previous = field.previousElementSibling;
            const sibling = field.previousSibling;
            if (qualified.test(normalize(sibling && sibling.nodeType === 3 ? sibling.textContent : ''))
                    || previous && metadataVisible(previous) && qualified.test(normalize(fieldText(previous)))) continue;
            const labelText = normalize(fieldText(field));
            const inline = withValue.exec(labelText);
            if (inline && !Array.from(field.children).some(child =>
                    metadataVisible(child) && nonDeadline.test(normalize(fieldText(child))))) collect(inline[1], field);
            if (!named.test(labelText)) continue;
            const next = field.nextElementSibling;
            const adjacent = field.matches('dt') ? 'dd' : field.matches('td, th, [role="rowheader"]')
                ? 'td, th, [role="cell"]' : 'time, output, span, strong, b, em, div';
            if (next && next.matches(adjacent) && metadataVisible(next)) collect(normalize(fieldText(next)), next);
        }
        return !ambiguous && days.size === 1 && clocks.size === 1 ? `${[...days][0]} ${[...clocks][0]}` : '';
    };
    const overview = Array.from(shell ? shell.querySelectorAll('.infoHead, .work-description, .work-requirements, [data-work-description]') : [])
        .filter(visible).map(element => text(element)).filter(Boolean).join('\n').slice(0, 3000);
    const sections = prompts.filter(element => promptVisible(element, element)).slice(0, 60)
        .map(element => text(element, node => promptVisible(node, element)))
        .filter(Boolean).join('\n\n').slice(0, 18000);
    const images = new Map();
    for (const container of content) {
        const visibleNode = visibleIn(container);
        for (const node of container.querySelectorAll('img')) {
            if (!visibleNode(node) || node.closest('.edui-editor, .avatar, .attach, .edit-attachment')) continue;
            const source = node.getAttribute('data-original') || node.getAttribute('data-src')
                || node.currentSrc || node.getAttribute('src');
            if (!source || node.width === 1 && node.height === 1) continue;
            try {
                const url = new URL(source, address);
                if (url.protocol === 'http:' && url.hostname === address.hostname) url.protocol = 'https:';
                if (url.protocol !== 'https:' || url.username || url.password || url.port) continue;
                images.set(url.href, {image:url.href, caption:(node.getAttribute('alt') || '').trim().slice(0, 180)});
            } catch { }
            if (images.size >= 24) break;
        }
        if (images.size >= 24) break;
    }
    const files = new Map();
    const fileName = /\.(?:pdf|docx?|pptx?|xlsx?|zip|rar|7z|txt|csv|png|jpe?g|webp|mp[34]|wav|py|java|cpp|c|h)$/i;
    const fileSize = /(?:^|\s)([0-9]+(?:\.[0-9]+)?\s*(?:bytes?|[KMGT]i?B|B))(?:\s|$)/i;
    let pendingFrames = false;
    for (const container of content) {
        const visibleNode = visibleIn(container);
        for (const frame of frames(container)) {
            const file = frameInfo(frame, address);
            if (!file) continue;
            const {name, objectId} = file;
            const embed = preview ? null : frame.contentDocument;
            const attachment = embed && embed.querySelector('.attach');
            if (!preview && !attachment) pendingFrames = true;
            const sizeNode = attachment && attachment.querySelector('.dataSize');
            const rawSize = sizeNode ? sizeNode.textContent.trim() : '';
            const shortSize = /^(\d+(?:\.\d+)?)([KMGT])$/i.exec(rawSize);
            const size = shortSize ? shortSize[1] + ' ' + shortSize[2].toUpperCase() + 'B'
                : (rawSize.match(fileSize) || [])[1] || '';
            const existing = files.get(name);
            if (!existing || !existing.size && size) files.set(name, {name, size, href:'', embedId:objectId});
            if (files.size >= 24) break;
        }
        if (files.size >= 24) break;
        for (const link of container.querySelectorAll('a[href]')) {
            if (!visibleNode(link)) continue;
            const label = text(link, visibleNode);
            let url = null;
            try { url = new URL(link.getAttribute('href'), address); } catch { }
            let pathName = url && url.pathname.split('/').pop() || '';
            try { pathName = decodeURIComponent(pathName); } catch { }
            const download = (link.getAttribute('download') || '').trim();
            const labelled = /^(?:附件|下载)(?:[\s：:]|$)/.test(label);
            if (!link.hasAttribute('download') && !fileName.test(label) && !fileName.test(pathName) && !labelled) continue;
            const name = (download || (fileName.test(label) ? label : fileName.test(pathName) ? pathName : label)).slice(0, 240);
            if (!name || /^(?:附件|下载)$/.test(name) || !/[^\s]/.test(name)) continue;
            const metadata = link.closest('[data-file-size], .file-item, .attachment-item') || link;
            const sizeNode = metadata.querySelector('[data-file-size], .file-size') || metadata;
            const value = sizeNode.getAttribute('data-file-size') || sizeNode.getAttribute('data-size') || text(sizeNode, visibleNode);
            const bytes = /^\d{1,14}$/.test(value) && Number(value) > 0 ? Number(value) : 0;
            const size = bytes ? (bytes < 1024 ? bytes + ' B' : bytes < 1048576 ? +(bytes / 1024).toFixed(1) + ' KB'
                : +(bytes / 1048576).toFixed(1) + ' MB') : (value.match(fileSize) || [])[1] || '';
            const href = url && url.protocol === 'https:' && !url.username && !url.password && !url.port
                && (url.origin !== address.origin || url.pathname !== address.pathname || url.search !== address.search)
                ? url.href : '';
            const existing = files.get(name);
            if (!existing || !existing.href && href) files.set(name, {name, size, href});
            if (files.size >= 24) break;
        }
        if (files.size >= 24) break;
    }
    const attachments = [...files.keys()].join('\n').slice(0, 3000);
    const work = {overview, prompts: sections, attachments, files: [...files.values()], images: [...images.values()],
        attachmentsScanned: !preview && document.readyState === 'complete' && !pendingFrames};
    const deadline = readDeadline();
    if (deadline) {
        const page = deadlineIdentity(new URL(preview ? preview.url : location.href));
        if (page) {
            work.deadline = deadline;
            work.deadlinePage = page.href;
        }
    }
    if (preview || !/\/(?:work|homework)\/(?:detail|read|view)\/?$/i.test(path)) return work;
    const receipt = readStatus();
    if (receipt && !receipt.conflicting) work.receipt = receipt;
    return work;
})()
