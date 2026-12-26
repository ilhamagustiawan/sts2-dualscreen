using System;
using System.Globalization;
using STS2DualScreen;

// The game's culture codes (LocManager) and the language each stands for.
var languages = new (string Code, string Language)[]
{
    ("en", "en"), ("ar", "ar"), ("zh-hans", "zh"), ("zh-hant", "zh"), ("de", "de"), ("es-419", "es"),
    ("fr", "fr"), ("id", "id"), ("it", "it"), ("ja", "ja"), ("ko", "ko"), ("pl", "pl"), ("pt-br", "pt"),
    ("ru", "ru"), ("es-ES", "es"), ("th", "th"), ("tr", "tr"),
};
var failures = 0;

foreach (var (code, language) in languages)
{
    var culture = CultureInfo.GetCultureInfo(code);
    var repaired = DsCultures.Repair(culture);
    Check($"{code} language", language, repaired.TwoLetterISOLanguageName);
    Check($"{code} name", culture.Name, repaired.Name);
}
Check("invariant stays", CultureInfo.InvariantCulture, DsCultures.Repair(CultureInfo.InvariantCulture));

Console.WriteLine(failures == 0 ? "managed tests passed" : $"{failures} managed checks failed");
return failures == 0 ? 0 : 1;

void Check(string what, object expected, object actual)
{
    if (Equals(expected, actual))
        return;
    failures++;
    Console.Error.WriteLine($"FAILED {what}: expected {expected}, got {actual}");
}
