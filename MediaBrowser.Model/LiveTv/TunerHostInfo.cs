#nullable disable
#pragma warning disable CS1591

namespace MediaBrowser.Model.LiveTv
{
    public class TunerHostInfo
    {
        public TunerHostInfo()
        {
            AllowHWTranscoding = true;
            IgnoreDts = true;
            ReadAtNativeFramerate = false;
            AllowStreamSharing = true;
            AllowFmp4TranscodingContainer = false;
            FallbackMaxStreamingBitrate = 30000000;
        }

        public string Id { get; set; }

        public string Url { get; set; }

        public string Type { get; set; }

        public string DeviceId { get; set; }

        public string FriendlyName { get; set; }

        public bool ImportFavoritesOnly { get; set; }

        public bool AllowHWTranscoding { get; set; }

        public bool AllowFmp4TranscodingContainer { get; set; }

        public bool AllowStreamSharing { get; set; }

        public int FallbackMaxStreamingBitrate { get; set; }

        public bool EnableStreamLooping { get; set; }

        public string Source { get; set; }

        public int TunerCount { get; set; }

        public string UserAgent { get; set; }

        public bool IgnoreDts { get; set; }

        public bool ReadAtNativeFramerate { get; set; }

        /// <summary>
        /// Gets or sets the tags that are applied to every channel provided by this tuner host.
        /// Used to group channels (e.g. "IPTV", "SAT") and to filter the live tv views.
        /// </summary>
        public string[] Tags { get; set; } = [];

        /// <summary>
        /// Gets or sets a value indicating whether channel images from the guide data replace the images
        /// provided by this tuner (e.g. tvg-logo of a M3U list). If false, guide images are only used
        /// for channels without an own image.
        /// </summary>
        public bool PreferEpgChannelImages { get; set; }
    }
}
