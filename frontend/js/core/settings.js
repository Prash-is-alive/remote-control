// Per-phone preferences, kept in localStorage (it may be unavailable, e.g. private mode).
const KEY = 'remoteSettings';

export const settings = { speed: 1.5, scrollSpeed: 1, natural: true, haptics: true, leftHanded: true, page: 0 };

/** Settings that change the layout, applied on load and whenever they change. */
function applyLayout() {
    document.body.classList.toggle('left-handed', !!settings.leftHanded);
}

try {
    Object.assign(settings, JSON.parse(localStorage.getItem(KEY) || '{}'));
} catch { /* defaults */ }

export function saveSetting(key, value) {
    settings[key] = value;
    try {
        localStorage.setItem(KEY, JSON.stringify(settings));
    } catch { /* not persisted */ }
}

/** Bind every [data-setting] control in the Settings sheet. */
export function initSettingsSheet() {
    document.querySelectorAll('[data-setting]').forEach(el => {
        const key = el.dataset.setting;
        const isToggle = el.type === 'checkbox';
        if (isToggle) el.checked = !!settings[key];
        else el.value = settings[key];
        el.addEventListener(isToggle ? 'change' : 'input', () => {
            saveSetting(key, isToggle ? el.checked : Number(el.value));
            applyLayout();
        });
    });
    applyLayout();
}
