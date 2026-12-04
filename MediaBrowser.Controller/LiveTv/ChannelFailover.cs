using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Text;
using System.Text.RegularExpressions;

namespace MediaBrowser.Controller.LiveTv;

/// <summary>
/// Matches the same channel on different tuner hosts (e.g. "Das Erste HD" via IPTV and via SAT) by its name,
/// so a stream that cannot be opened can fall back to the other source.
/// </summary>
public static partial class ChannelFailover
{
    private static readonly Dictionary<string, string> _aliases = new(StringComparer.Ordinal)
    {
        ["pro7"] = "prosieben", ["pro7maxx"] = "prosiebenmaxx", ["pro7fun"] = "prosiebenfun",
        ["kabel1"] = "kabeleins", ["kabel1doku"] = "kabeleinsdoku", ["kabel1classics"] = "kabeleinsclassics",
        ["ard"] = "daserste", ["erstes"] = "daserste",
        ["rtl2"] = "rtlzwei", ["rtlii"] = "rtlzwei",
        ["orfeins"] = "orf1", ["orfiii"] = "orf3", ["orf2n"] = "orf2",
        ["atvii"] = "atv2", ["servus"] = "servustv",
        ["dreisat"] = "3sat", ["weltdoku"] = "n24doku",
        ["nitro"] = "rtlnitro", ["eurosport"] = "eurosport1", ["nick"] = "nickelodeon",
        ["qvczwei"] = "qvc2", ["hse24"] = "hse", ["sky1"] = "skyone",
        ["skybundesliga"] = "skysportbundesliga", ["skybundesliga1"] = "skysportbundesliga1",
        ["rtlup"] = "rtlup", ["natgeo"] = "nationalgeographic", ["natgeowild"] = "nationalgeographicwild",
        ["toggoplus"] = "toggoplus", ["fixfoxi"] = "fixundfoxi",
    };

    /// <summary>
    /// Gets the comparison key of a channel name: without number, country prefix, quality and special characters.
    /// </summary>
    /// <param name="name">The channel name.</param>
    /// <returns>The key, or an empty string.</returns>
    public static string Key(string? name)
    {
        if (string.IsNullOrWhiteSpace(name))
        {
            return string.Empty;
        }

        var s = name.Trim().ToLower(CultureInfo.InvariantCulture);
        s = LeadingNumber().Replace(s, string.Empty);
        s = CountryPrefix().Replace(s, string.Empty);
        s = s.Replace("ä", "ae", StringComparison.Ordinal).Replace("ö", "oe", StringComparison.Ordinal)
            .Replace("ü", "ue", StringComparison.Ordinal).Replace("ß", "ss", StringComparison.Ordinal)
            .Replace("+", "plus", StringComparison.Ordinal).Replace("&", "und", StringComparison.Ordinal);
        s = Counter().Replace(s, string.Empty);
        s = Quality().Replace(s, string.Empty);
        s = CountrySuffix().Replace(s, string.Empty);

        var sb = new StringBuilder(s.Length);
        foreach (var c in s.Normalize(NormalizationForm.FormD))
        {
            if (c is (>= 'a' and <= 'z') or (>= '0' and <= '9'))
            {
                sb.Append(c);
            }
        }

        var key = sb.ToString();
        return _aliases.TryGetValue(key, out var alias) ? alias : key;
    }

    [GeneratedRegex(@"^\d+\s+")]
    private static partial Regex LeadingNumber();

    [GeneratedRegex(@"^[a-z]{2,4}(-[a-z]{2})?\s*[:|]\s*")]
    private static partial Regex CountryPrefix();

    [GeneratedRegex(@"\(\d+\)")]
    private static partial Regex Counter();

    [GeneratedRegex(@"\b(u?hd|fhd|uhd|4k|sd|hevc|h265|raw|50fps|1080p?|720p?)\b")]
    private static partial Regex Quality();

    [GeneratedRegex(@"\b(deutschland|germany|\(de\)|\(at\))\s*$")]
    private static partial Regex CountrySuffix();
}
