using System;
using System.Globalization;
using HarmonyLib;

namespace STS2DualScreen;

/// <summary>
/// Android hides its ICU libraries, so the engine starts CoreCLR in invariant
/// globalization mode. There every culture, "en" too, calls its language "iv",
/// and the game's plural formatter fails on it: texts such as
/// "{Amount:plural:a card|{} cards}" show as they are written. The game's
/// cultures get their language back from their name. Mono is not affected.
/// </summary>
internal static class DsCultures
{
    private const string InvariantLanguage = "iv";

    public static void Apply(Harmony harmony)
    {
        // Every culture the game formats text with comes from here.
        var method = AccessTools.Method("MegaCrit.Sts2.Core.Localization.LocManager:GetCultureInfoSafe");
        if (method == null)
        {
            DsLog.Warn("cultures: LocManager.GetCultureInfoSafe not found; plural texts may show unformatted");
            return;
        }
        try
        {
            harmony.Patch(method, postfix: new HarmonyMethod(typeof(DsCultures), nameof(Postfix)));
        }
        catch (Exception e)
        {
            DsLog.Warn($"cultures: could not patch LocManager: {e.Message}");
        }
    }

    internal static CultureInfo Repair(CultureInfo culture)
    {
        // The invariant culture itself has no name to go by.
        if (culture.Name.Length == 0 || culture.TwoLetterISOLanguageName != InvariantLanguage)
        {
            return culture;
        }
        return CultureInfo.ReadOnly(new NamedCulture(culture.Name));
    }

    private static void Postfix(ref CultureInfo __result) => __result = Repair(__result);

    /// <summary>A culture whose language is the first part of its name: "pt-BR" → "pt".</summary>
    private sealed class NamedCulture : CultureInfo
    {
        private readonly string _language;

        public NamedCulture(string name) : base(name, useUserOverride: false)
        {
            _language = name.Split('-')[0];
        }

        public override string TwoLetterISOLanguageName => _language;
    }
}
