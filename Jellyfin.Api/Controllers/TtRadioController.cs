using System;
using System.Collections.Concurrent;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Http;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using MediaBrowser.Common.Net;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Http;
using Microsoft.AspNetCore.Mvc;
using Microsoft.Extensions.Logging;

namespace Jellyfin.Api.Controllers;

/// <summary>
/// Tuner-Tags: helpers for the internet radio page of the web client. A web page cannot read the now-playing
/// title (ICY metadata) of a radio stream, cannot query TuneIn (no CORS) and may not play http streams on an https
/// page – the server does these three things for logged-in users. Only public internet addresses are allowed.
/// </summary>
[Route("TtRadio")]
[Authorize]
[ApiExplorerSettings(IgnoreApi = true)]
public partial class TtRadioController : BaseJellyfinApiController
{
    private const int MaxMetaInt = 1 << 20;
    private static readonly ConcurrentDictionary<string, string?> _logos = new();

    private readonly IHttpClientFactory _httpClientFactory;
    private readonly ILogger<TtRadioController> _logger;

    /// <summary>
    /// Initializes a new instance of the <see cref="TtRadioController"/> class.
    /// </summary>
    /// <param name="httpClientFactory">The http client factory.</param>
    /// <param name="logger">The logger.</param>
    public TtRadioController(IHttpClientFactory httpClientFactory, ILogger<TtRadioController> logger)
    {
        _httpClientFactory = httpClientFactory;
        _logger = logger;
    }

    [GeneratedRegex("StreamTitle='(.*?)';", RegexOptions.Singleline)]
    private static partial Regex StreamTitleRegex();

    [GeneratedRegex("[^a-z0-9äöüß]")]
    private static partial Regex NonAlnumRegex();

    /// <summary>
    /// Gets the title that is playing on a radio stream right now (ICY metadata). The first request starts a
    /// background reader for this stream (metadata only, the audio is discarded) that runs as long as someone asks
    /// at least once a minute – many stations send an advert with an empty title first, so one read is not enough.
    /// </summary>
    /// <param name="url">The stream address.</param>
    /// <returns>JSON with "title" (null if the station sends none).</returns>
    [HttpGet("NowPlaying")]
    [Produces("application/json")]
    public async Task<ActionResult> NowPlaying([FromQuery] string url)
    {
        if (!await IsPublicHttpUrl(url).ConfigureAwait(false))
        {
            return BadRequest();
        }

        var watcher = _watchers.GetOrAdd(url, u => new TitleWatcher(u));
        watcher.LastRequest = DateTime.UtcNow;
        if (watcher.Start(_httpClientFactory, _logger, () => _watchers.TryRemove(url, out _)))
        {
            // new reader: wait a moment for the first title
            for (var i = 0; i < 30 && watcher.Title is null && !HttpContext.RequestAborted.IsCancellationRequested; i++)
            {
                await Task.Delay(100, CancellationToken.None).ConfigureAwait(false);
            }
        }

        return new OkObjectResult(new { title = watcher.Title });
    }

    private static readonly ConcurrentDictionary<string, TitleWatcher> _watchers = new();

    /// <summary>Reads the metadata of one radio stream while someone is interested in it.</summary>
    private sealed class TitleWatcher
    {
        private static readonly TimeSpan _idle = TimeSpan.FromSeconds(60);
        private int _started;

        public TitleWatcher(string url) => Url = url;

        public string Url { get; }

        public DateTime LastRequest { get; set; } = DateTime.UtcNow;

        public string? Title { get; private set; }

        /// <summary>Starts the reader once; true if it was started by this call.</summary>
        public bool Start(IHttpClientFactory factory, ILogger logger, Action onEnd)
        {
            if (Interlocked.Exchange(ref _started, 1) == 1)
            {
                return false;
            }

            _ = Task.Run(async () =>
            {
                try
                {
                    while (DateTime.UtcNow - LastRequest < _idle)
                    {
                        try
                        {
                            await Read(factory).ConfigureAwait(false);
                        }
                        catch (Exception ex) when (ex is HttpRequestException or OperationCanceledException or IOException or FormatException)
                        {
                            logger.LogDebug(ex, "Radio title reader for {Url}", Url);
                        }

                        await Task.Delay(TimeSpan.FromSeconds(5)).ConfigureAwait(false);
                    }
                }
                finally
                {
                    onEnd();
                }
            });
            return true;
        }

        private async Task Read(IHttpClientFactory factory)
        {
            var client = factory.CreateClient(NamedClient.Default);
            using var cts = new CancellationTokenSource();
            using var request = new HttpRequestMessage(HttpMethod.Get, Url);
            request.Headers.TryAddWithoutValidation("Icy-MetaData", "1");
            using var response = await client.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, cts.Token).ConfigureAwait(false);
            if (!response.IsSuccessStatusCode
                || !response.Headers.TryGetValues("icy-metaint", out var values)
                || !int.TryParse(values.FirstOrDefault(), out var metaInt)
                || metaInt <= 0 || metaInt > MaxMetaInt)
            {
                // station sends no titles: keep asking rarely
                await Task.Delay(TimeSpan.FromSeconds(55)).ConfigureAwait(false);
                return;
            }

            var stream = await response.Content.ReadAsStreamAsync(cts.Token).ConfigureAwait(false);
            await using (stream.ConfigureAwait(false))
            {
                var buffer = new byte[16 * 1024];
                var len = new byte[1];
                while (DateTime.UtcNow - LastRequest < _idle)
                {
                    var skip = metaInt;
                    while (skip > 0)
                    {
                        var n = await stream.ReadAsync(buffer.AsMemory(0, Math.Min(buffer.Length, skip)), cts.Token).ConfigureAwait(false);
                        if (n <= 0)
                        {
                            return;
                        }

                        skip -= n;
                    }

                    if (await stream.ReadAsync(len, cts.Token).ConfigureAwait(false) != 1)
                    {
                        return;
                    }

                    if (len[0] == 0)
                    {
                        continue;
                    }

                    var meta = new byte[len[0] * 16];
                    await stream.ReadExactlyAsync(meta, cts.Token).ConfigureAwait(false);
                    var match = StreamTitleRegex().Match(Encoding.UTF8.GetString(meta).TrimEnd('\0'));
                    if (match.Success)
                    {
                        var title = match.Groups[1].Value.Trim();
                        // empty title (e.g. during adverts): keep showing nothing rather than the old song
                        Title = string.IsNullOrWhiteSpace(title) ? null : title;
                    }
                }
            }
        }
    }

    /// <summary>Gets a square station logo from TuneIn (only for a station with exactly this name).</summary>
    /// <param name="name">The station name.</param>
    /// <returns>JSON with "url" (null if none found).</returns>
    [HttpGet("Logo")]
    [Produces("application/json")]
    public async Task<ActionResult> Logo([FromQuery] string name)
    {
        if (string.IsNullOrWhiteSpace(name) || name.Length > 200)
        {
            return BadRequest();
        }

        var key = Normalize(name);
        if (_logos.TryGetValue(key, out var known))
        {
            return new OkObjectResult(new { url = known });
        }

        string? logo = null;
        try
        {
            var client = _httpClientFactory.CreateClient(NamedClient.Default);
            using var cts = CancellationTokenSource.CreateLinkedTokenSource(HttpContext.RequestAborted);
            cts.CancelAfter(TimeSpan.FromSeconds(10));
            var json = await client.GetStringAsync(
                "https://opml.radiotime.com/Search.ashx?render=json&types=station&query=" + Uri.EscapeDataString(name),
                cts.Token).ConfigureAwait(false);
            using var doc = JsonDocument.Parse(json);
            if (doc.RootElement.TryGetProperty("body", out var body) && body.ValueKind == JsonValueKind.Array)
            {
                foreach (var item in body.EnumerateArray())
                {
                    if (item.TryGetProperty("type", out var type) && type.GetString() == "audio"
                        && item.TryGetProperty("text", out var text) && Normalize(text.GetString() ?? string.Empty) == key
                        && item.TryGetProperty("image", out var image) && image.GetString() is { } img
                        && img.StartsWith("http", StringComparison.Ordinal))
                    {
                        img = img.Replace("http://", "https://", StringComparison.Ordinal);
                        // larger version (600 px) if TuneIn has it
                        var big = img.Split('?')[0].Replace("/images/logoq.", "/images/logog.", StringComparison.Ordinal);
                        logo = big != img.Split('?')[0] && await Exists(client, big, cts.Token).ConfigureAwait(false) ? big : img;
                        break;
                    }
                }
            }
        }
        catch (Exception ex) when (ex is HttpRequestException or OperationCanceledException or JsonException)
        {
            _logger.LogDebug(ex, "TuneIn logo lookup failed for {Name}", name);
        }

        _logos[key] = logo;
        return new OkObjectResult(new { url = logo });
    }

    private static async Task<bool> Exists(HttpClient client, string url, CancellationToken token)
    {
        try
        {
            using var response = await client.GetAsync(url, HttpCompletionOption.ResponseHeadersRead, token).ConfigureAwait(false);
            return response.IsSuccessStatusCode
                && response.Content.Headers.ContentType?.MediaType?.StartsWith("image/", StringComparison.Ordinal) == true;
        }
        catch (HttpRequestException)
        {
            return false;
        }
    }

    /// <summary>Relays a radio stream (for http streams on an https page). The audio element passes api_key.</summary>
    /// <param name="url">The stream address.</param>
    /// <returns>The audio stream.</returns>
    [HttpGet("Stream")]
    public async Task Stream([FromQuery] string url)
    {
        if (!await IsPublicHttpUrl(url).ConfigureAwait(false))
        {
            Response.StatusCode = StatusCodes.Status400BadRequest;
            return;
        }

        var client = _httpClientFactory.CreateClient(NamedClient.Default);
        using var request = new HttpRequestMessage(HttpMethod.Get, url);
        request.Headers.TryAddWithoutValidation("User-Agent", "JellyfinTunerTags");
        try
        {
            using var response = await client.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, HttpContext.RequestAborted).ConfigureAwait(false);
            Response.StatusCode = (int)response.StatusCode;
            if (!response.IsSuccessStatusCode)
            {
                return;
            }

            Response.ContentType = response.Content.Headers.ContentType?.ToString() ?? "audio/mpeg";
            Response.Headers.CacheControl = "no-cache, no-store";
            var source = await response.Content.ReadAsStreamAsync(HttpContext.RequestAborted).ConfigureAwait(false);
            await using (source.ConfigureAwait(false))
            {
                await source.CopyToAsync(Response.Body, HttpContext.RequestAborted).ConfigureAwait(false);
            }
        }
        catch (Exception ex) when (ex is HttpRequestException or OperationCanceledException or IOException)
        {
            // listener stopped or station gone
            _logger.LogDebug(ex, "Radio relay ended for {Url}", url);
        }
    }

    private static string Normalize(string name) => NonAlnumRegex().Replace(name.ToLowerInvariant(), string.Empty);

    /// <summary>Only http(s) addresses whose host resolves to public addresses (no access to the local network).</summary>
    private static async Task<bool> IsPublicHttpUrl(string? url)
    {
        if (string.IsNullOrWhiteSpace(url) || !Uri.TryCreate(url, UriKind.Absolute, out var uri)
            || (uri.Scheme != Uri.UriSchemeHttp && uri.Scheme != Uri.UriSchemeHttps))
        {
            return false;
        }

        IPAddress[] addresses;
        try
        {
            addresses = IPAddress.TryParse(uri.DnsSafeHost, out var ip) ? [ip] : await Dns.GetHostAddressesAsync(uri.DnsSafeHost).ConfigureAwait(false);
        }
        catch (SocketException)
        {
            return false;
        }

        return addresses.Length > 0 && addresses.All(IsPublic);
    }

    private static bool IsPublic(IPAddress ip)
    {
        if (ip.IsIPv4MappedToIPv6)
        {
            ip = ip.MapToIPv4();
        }

        if (IPAddress.IsLoopback(ip) || ip.IsIPv6LinkLocal || ip.IsIPv6SiteLocal || ip.IsIPv6UniqueLocal || ip.IsIPv6Multicast)
        {
            return false;
        }

        if (ip.AddressFamily == AddressFamily.InterNetwork)
        {
            var b = ip.GetAddressBytes();
            return !(b[0] == 10 || b[0] == 127 || b[0] == 0 || b[0] >= 224
                || (b[0] == 172 && b[1] >= 16 && b[1] <= 31)
                || (b[0] == 192 && b[1] == 168)
                || (b[0] == 169 && b[1] == 254)
                || (b[0] == 100 && b[1] >= 64 && b[1] <= 127));
        }

        return true;
    }
}
