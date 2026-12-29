import { addMessages, getLocaleFromNavigator, init, locale } from 'svelte-i18n';
import de from './locales/de.json';
import en from './locales/en.json';
import es from './locales/es.json';
import fr from './locales/fr.json';
import it from './locales/it.json';
import ja from './locales/ja.json';
import zh from './locales/zh.json';

type LocaleDict = Parameters<typeof addMessages>[1];

const STORAGE_KEY = 'tangible:locale';

export const LOCALES: { code: string; label: string }[] = [
    { code: 'en', label: 'English' },
    { code: 'fr', label: 'Français' },
    { code: 'de', label: 'Deutsch' },
    { code: 'es', label: 'Español' },
    { code: 'ja', label: '日本語' },
    { code: 'zh', label: '中文' },
    { code: 'it', label: 'Italiano' },
];

export function initI18n(): void {
    addMessages('en', en as unknown as LocaleDict);
    addMessages('fr', fr as unknown as LocaleDict);
    addMessages('de', de as unknown as LocaleDict);
    addMessages('es', es as unknown as LocaleDict);
    addMessages('ja', ja as unknown as LocaleDict);
    addMessages('zh', zh as unknown as LocaleDict);
    addMessages('it', it as unknown as LocaleDict);

    let saved: string | null = null;
    try {
        saved = localStorage.getItem(STORAGE_KEY);
    } catch {
        // localStorage may be disabled
    }

    // Browsers report regions ('en-US'); the language list has only 'en'.
    const [language] = (saved || getLocaleFromNavigator() || 'en').split('-');
    const supported = LOCALES.some(({ code }) => code === language);
    init({ fallbackLocale: 'en', initialLocale: supported ? language : 'en' });
}

export function setLocale(code: string): void {
    locale.set(code);
    try {
        localStorage.setItem(STORAGE_KEY, code);
    } catch {
        // non-fatal
    }
}

export { locale };
