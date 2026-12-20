// Keep the native select for keyboard navigation, validation and form submission.
(() => {
    const fold = value => value.normalize('NFKC').toLowerCase()
        .replace(/ي/g, 'ی').replace(/ك/g, 'ک')
        .replace(/[٠-٩]/g, digit => '٠١٢٣٤٥٦٧٨٩'.indexOf(digit))
        .replace(/[۰-۹]/g, digit => '۰۱۲۳۴۵۶۷۸۹'.indexOf(digit))
        .replace(/[\s\u200c]/g, '');
    function enhance(select) {
        if (select.dataset.searchable || select.disabled) return;
        select.dataset.searchable = 'true';
        const search = document.createElement('input');
        search.type = 'search';
        search.className = 'form-control text-xs';
        search.placeholder = /user|approver|auditor/i.test(select.name)
            ? 'جستجوی نام یا شماره پرسنلی' : 'جستجو در گزینه‌ها';
        search.setAttribute('aria-label', search.placeholder + ' ' + (select.options[0]?.text || ''));
        search.addEventListener('keydown', event => {
            if (event.key === 'Enter') {
                event.preventDefault();
                const matches = Array.from(select.options).filter(option => !option.disabled && !option.hidden);
                if (matches.length === 1 && search.value && !select.multiple) {
                    select.value = matches[0].value;
                    select.dispatchEvent(new Event('change', { bubbles: true }));
                }
                select.focus();
            }
        });
        const result = document.createElement('span');
        result.className = 'text-xs text-ink-500';
        result.setAttribute('role', 'status');
        function filter() {
            let count = 0;
            const term = fold(search.value);
            for (const option of select.options) {
                option.hidden = !!term && !fold(option.text).includes(term);
                if (!option.hidden && !option.disabled) count++;
            }
            result.textContent = !term ? '' : count ? count.toLocaleString('fa-IR') + ' گزینه' : 'گزینه‌ای پیدا نشد';
        }
        search.addEventListener('input', filter);
        select.addEventListener('change', () => {
            search.value = '';
            filter();
        });
        select.before(search, result);
    }
    document.querySelectorAll('main select').forEach(enhance);
    new MutationObserver(records => {
        for (const record of records) {
            for (const node of record.addedNodes) {
                if (node.nodeType !== Node.ELEMENT_NODE) continue;
                if (node.matches('select')) enhance(node);
                node.querySelectorAll('select').forEach(enhance);
            }
        }
    }).observe(document.querySelector('main') || document.body, { childList: true, subtree: true });
})();
