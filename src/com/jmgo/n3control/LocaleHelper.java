package com.jmgo.n3control;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;

import java.util.Locale;

final class LocaleHelper {
    static final String AUTO = "auto";
    static final String DEFAULT = "en";

    private LocaleHelper() {}

    static boolean isSupported(String tag) {
        switch (tag) {
            case "en":
            case "ru":
            case "zh-Hans":
            case "es":
            case "de":
            case "fr":
                return true;
            default:
                return false;
        }
    }

    static String systemLanguage() {
        return supportedLanguage(Resources.getSystem().getConfiguration().getLocales().get(0));
    }

    static String effectiveLanguage(String preference) {
        return AUTO.equals(preference) ? systemLanguage() : preference;
    }

    static Context wrap(Context base) {
        return wrap(base, effectiveLanguage(new ConfigStore(base).loadConfig().language));
    }

    static Context wrap(Context base, String language) {
        Configuration localized = new Configuration(base.getResources().getConfiguration());
        localized.setLocale("zh-Hans".equals(language) ? Locale.SIMPLIFIED_CHINESE : Locale.forLanguageTag(language));
        return base.createConfigurationContext(localized);
    }

    static String supportedLanguage(Locale locale) {
        if (locale == null) return DEFAULT;
        String language = locale.getLanguage();
        if ("zh".equals(language)) {
            String script = locale.getScript();
            if (!script.isEmpty()) return "Hans".equals(script) ? "zh-Hans" : DEFAULT;
            switch (locale.getCountry()) {
                case "HK":
                case "MO":
                case "TW":
                    return DEFAULT;
                default:
                    return "zh-Hans";
            }
        }
        return isSupported(language) ? language : DEFAULT;
    }
}
