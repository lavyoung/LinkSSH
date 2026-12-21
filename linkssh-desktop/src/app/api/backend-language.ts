import i18next from "i18next";

/** 读取当前界面语言，统一为后端支持的语言；不初始化另一套 i18n 实例。 */
export function backendLanguage(): "zh-CN" | "en-US" {
    const language = i18next.resolvedLanguage ?? i18next.language ?? "zh-CN";
    return language.toLowerCase().startsWith("en") ? "en-US" : "zh-CN";
}
