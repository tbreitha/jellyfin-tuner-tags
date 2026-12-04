using System;
using System.IO;
using SkiaSharp;

namespace MediaBrowser.Providers.Manager;

/// <summary>
/// Tuner tags: program images from the guide (one per program, 7 days for all channels) are only shown as small
/// cards, but were stored in full size (often 0.5-6 MB each, 15 GB for about 30,000 programs). They are stored
/// scaled to <see cref="MaxWidth"/> pixels as JPEG instead.
/// </summary>
internal static class ProgramImageShrinker
{
    /// <summary>Maximum width of stored program images.</summary>
    public const int MaxWidth = 480;

    /// <summary>
    /// Returns a smaller JPEG version of the image, or <c>null</c> when it is already small or cannot be decoded.
    /// </summary>
    /// <param name="source">Image data.</param>
    /// <returns>The shrunk image (position 0) or <c>null</c>.</returns>
    public static MemoryStream? Shrink(Stream source)
    {
        try
        {
            using var codec = SKCodec.Create(source);
            if (codec is null || codec.Info.Width <= MaxWidth)
            {
                return null;
            }

            using var bitmap = SKBitmap.Decode(codec);
            if (bitmap is null)
            {
                return null;
            }

            var height = Math.Max(1, (int)Math.Round((double)bitmap.Height * MaxWidth / bitmap.Width));
            using var scaled = bitmap.Resize(new SKImageInfo(MaxWidth, height), new SKSamplingOptions(SKCubicResampler.Mitchell));
            if (scaled is null)
            {
                return null;
            }

            using var image = SKImage.FromBitmap(scaled);
            using var data = image.Encode(SKEncodedImageFormat.Jpeg, 82);
            var result = new MemoryStream();
            data.SaveTo(result);
            result.Position = 0;
            return result;
        }
        catch (Exception)
        {
            return null;
        }
    }
}
