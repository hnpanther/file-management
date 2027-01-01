// The stages of a document's approval and the people of each, as a coordinator puts them together.
// The texts are the page's (data-*), for a role left as it was offered.
function dcStageApproverBuilder() {
    let nextUid = 1;
    const {roleApprover = '', roleFinal = '', document: forDocument = ''} = document.querySelector('[data-role-approver]')?.dataset ?? {};
    const makeMember = (role = roleApprover) => ({
        uid: nextUid++,
        role,
        userId: '',
        query: '',
        selectedLabel: '',
        results: []
    });
    const makeStage = (role = roleApprover) => ({
        uid: nextUid++,
        rule: 'ALL',
        members: [makeMember(role)]
    });
    return {
        stages: [makeStage()],
        init() {
            const previous = new Map();
            for (const element of this.$el.querySelectorAll('[data-prior-stage]')) {
                const {priorStage, rule, role, user, label} = element.dataset;
                if (!previous.has(priorStage)) previous.set(priorStage, {uid: nextUid++, rule, members: []});
                previous.get(priorStage).members.push({
                    ...makeMember(role), userId: user, query: label, selectedLabel: label
                });
            }
            if (previous.size) this.stages = [...previous.values()];
        },
        addStage() {
            this.stages.push(makeStage(roleFinal));
        },
        removeStage(sIdx) {
            if (this.stages.length > 1) {
                this.stages.splice(sIdx, 1);
            }
        },
        addMember(sIdx) {
            this.stages[sIdx].members.push(makeMember());
        },
        removeMember(sIdx, mIdx) {
            if (this.stages[sIdx].members.length > 1) {
                this.stages[sIdx].members.splice(mIdx, 1);
            }
        },
        typed(m) {
            m.userId = '';
            m.selectedLabel = '';
            m.results = [];
        },
        // Not at once: the click on a name in the list takes the focus from the box first.
        closeSoon(m) {
            setTimeout(() => { m.results = []; }, 150);
        },
        searchUser(sIdx, mIdx) {
            const m = this.stages[sIdx].members[mIdx];
            const query = m.query;
            const docParam = this.$el?.dataset?.document || forDocument;
            const url = '/document-control/users/search?q=' + encodeURIComponent(query || '') + '&limit=20'
                + (docParam ? '&document=' + encodeURIComponent(docParam) : '');
            fetch(url, {
                headers: { 'Accept': 'application/json' }
            })
            .then(r => r.ok ? r.json() : [])
            .then(list => {
                if (m.query === query) m.results = Array.isArray(list) ? list : [];
            })
            .catch(() => { if (m.query === query) m.results = []; });
        },
        pickUser(sIdx, mIdx, user) {
            const m = this.stages[sIdx].members[mIdx];
            m.userId = user.id;
            m.query = user.label;
            m.selectedLabel = user.label;
            m.results = [];
        }
    };
}
document.addEventListener('alpine:init', () => Alpine.data('dcStageApproverBuilder', dcStageApproverBuilder));
