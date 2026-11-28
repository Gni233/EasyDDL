(() => {
    if (!/\/(?:work|homework)\/(?:task|dowork|dohomework(?:new)?|detail|answer|read|view)\/?$/i.test(location.pathname)) return null;
    const shell = document.querySelector('.detailsHead, .work-detail, .workDetail');
    const prompts = [...document.querySelectorAll('.questionLi .mark_name, .question-stem')];
    if (!shell && !prompts.length) return null;

    const visible = element => element.getClientRects().length && !element.closest('[hidden], [aria-hidden="true"]') &&
        getComputedStyle(element).visibility === 'visible';
    const text = element => (element?.innerText || '').trim();
    const overview = [...(shell?.querySelectorAll('.infoHead, .work-description, .work-requirements') || [])]
        .filter(visible).map(text).filter(Boolean).join('\n').slice(0, 3000);
    const sections = prompts.filter(visible).slice(0, 60).map(element => {
        const words = text(element);
        const images = [...element.querySelectorAll('img')].filter(visible).length;
        const graphics = images ? `\n含 ${images} 张图片，可在作答页查看。` : '';
        return (words + graphics).trim();
    }).filter(Boolean).join('\n\n').slice(0, 18000);
    const attachments = [...new Set([shell, ...prompts].filter(Boolean).flatMap(root =>
        [...root.querySelectorAll('a[href]')].filter(link => visible(link) &&
            (link.hasAttribute('download') || /附件|下载|\.(?:pdf|docx?|pptx?|xlsx?|zip|rar|txt)$/i.test(text(link))))
            .map(text).filter(Boolean)))].slice(0, 24).join('\n').slice(0, 3000);
    return {overview, prompts: sections, attachments};
})()
