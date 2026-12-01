(() => {
    const preview = typeof luohuiWorkPreview !== 'undefined' ? luohuiWorkPreview : null;
    const root = preview ? preview.root : document;
    const path = preview ? new URL(preview.url).pathname : location.pathname;
    if (!/\/(?:work|homework)\/(?:task|dowork|dohomework(?:new)?|detail|answer|read|view)\/?$/i.test(path)) return null;
    const shell = root.querySelector('.detailsHead, .work-detail, .workDetail');
    const prompts = [...root.querySelectorAll('.questionLi .mark_name, .question-stem')];
    if (!shell && !prompts.length) return null;

    const hidden = '[hidden], [aria-hidden="true"], script, style, template, noscript' + (preview ? ', .hidden, .d-none' : '');
    const visible = element => {
        if (element.closest(hidden)) return false;
        if (!preview) return element.getClientRects().length && getComputedStyle(element).visibility === 'visible';
        for (let node = element; node; node = node.parentElement) {
            if (node.style?.display === 'none' || node.style?.visibility === 'hidden') return false;
        }
        return true;
    };
    const detachedText = element => {
        let value = '';
        for (const node of element.childNodes) {
            if (node.nodeType === 3) value += node.textContent;
            else if (node.nodeType === 1 && visible(node)) {
                if (node.tagName === 'BR') value += '\n';
                else if (/^(P|DIV|LI|TR|H[1-6])$/.test(node.tagName)) value += '\n' + detachedText(node) + '\n';
                else value += detachedText(node);
            }
        }
        return value;
    };
    const text = element => (preview ? detachedText(element).replace(/[\t ]+/g, ' ').replace(/\n\s*\n/g, '\n') : element.innerText || '').trim();
    const overview = [...(shell?.querySelectorAll('.infoHead, .work-description, .work-requirements') || [])]
        .filter(visible).map(text).filter(Boolean).join('\n').slice(0, 3000);
    const sections = prompts.filter(visible).slice(0, 60).map(element => {
        const words = text(element);
        const images = [...element.querySelectorAll('img')].filter(visible).length;
        const graphics = images ? `\n含 ${images} 张图片，可在作答页查看。` : '';
        return (words + graphics).trim();
    }).filter(Boolean).join('\n\n').slice(0, 18000);
    const attachments = [...new Set([shell, ...prompts].filter(Boolean).flatMap(container =>
        [...container.querySelectorAll('a[href]')].filter(link => visible(link) &&
            (link.hasAttribute('download') || /附件|下载|\.(?:pdf|docx?|pptx?|xlsx?|zip|rar|txt)$/i.test(text(link))))
            .map(text).filter(Boolean)))].slice(0, 24).join('\n').slice(0, 3000);
    const work = {overview, prompts: sections, attachments};
    if (preview || !/\/(?:work|homework)\/(?:detail|read|view)\/?$/i.test(path)) return work;

    const header = shell?.querySelector(':scope > .infoHead, :scope > div > .infoHead, :scope > .work-status');
    if (!header || !visible(header)) return work;
    const labels = new Map([
        ['已提交', '已提交'], ['已交', '已提交'], ['提交成功', '已提交'], ['待批阅', '已提交'], ['已批阅', '已提交'], ['待互评', '已提交'],
        ['未交', '待提交'], ['未提交', '待提交'], ['待提交', '待提交'], ['可补交', '可补交'], ['待重做', '待重做'], ['退回重做', '待重做']
    ]);
    const statuses = new Set();
    for (const field of [header, ...header.querySelectorAll('p, li, td, .submit-status, .submitStatus, [data-submission-status]')].slice(0, 30)) {
        if (!visible(field)) continue;
        const value = text(field).replace(/\s+/g, ' ').trim();
        const label = /^(?:作业状态|提交状态|提交结果)\s*[:：]?\s*([^\s：:]+)$/.exec(value)?.[1];
        const submissionField = field.matches('.submit-status, .submitStatus, [data-submission-status]');
        const status = labels.get(label || (submissionField ? value : ''));
        if (status) statuses.add(status);
    }
    if (statuses.size !== 1) return work;
    const current = new URL(location.href);
    const page = new URL(current.origin + current.pathname);
    const ids = /^(courseid|clazzid|classid|workid|answerid|workanswerid|workrelationid|homeworkid)$/i;
    for (const [name, value] of current.searchParams) {
        if (ids.test(name) && /^[A-Za-z0-9_-]{1,100}$/.test(value)) page.searchParams.append(name, value);
    }
    work.receipt = {page: page.href, status: [...statuses][0]};
    return work;
})()
