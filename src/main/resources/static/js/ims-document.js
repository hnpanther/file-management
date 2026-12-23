// The form of a new controlled document: the code it would get, asked again as its type or its unit changes.
function imsNewDocument(data) {
    return {
        docType: 'PR',
        unitId: data.unit || '',
        nextCode: data.code || '',
        chooseUnit(unitId) {
            this.unitId = unitId;
            this.refreshCode();
        },
        refreshCode() {
            const params = new URLSearchParams({ documentType: this.docType });
            if (this.unitId) params.set('ownerUnitId', this.unitId);
            fetch('/ims/documents/next-code?' + params, { headers: { Accept: 'application/json' } })
                .then(r => r.ok ? r.json() : null)
                .then(d => { if (d && d.nextCode) this.nextCode = d.nextCode; })
                .catch(() => {});
        }
    };
}
document.addEventListener('alpine:init', () => Alpine.data('imsNewDocument', imsNewDocument));
