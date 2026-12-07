$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing
$root = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$png = Join-Path $root 'desktopApp\src\main\resources\icon.png'
$ico = Join-Path $root 'desktopApp\launcher\Konlyut.ico'
$bitmap = [System.Drawing.Bitmap]::new(256, 256)
$graphics = [System.Drawing.Graphics]::FromImage($bitmap)
$graphics.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
$graphics.ScaleTransform((256.0 / 108.0), (256.0 / 108.0))
$background = [System.Drawing.SolidBrush]::new([System.Drawing.Color]::FromArgb(0, 107, 88))
$graphics.FillRectangle($background, 0, 0, 108, 108)
$pen = [System.Drawing.Pen]::new([System.Drawing.Color]::FromArgb(216, 243, 235), 6)
$pen.StartCap = [System.Drawing.Drawing2D.LineCap]::Round
$pen.EndCap = [System.Drawing.Drawing2D.LineCap]::Round
$pen.LineJoin = [System.Drawing.Drawing2D.LineJoin]::Round
$graphics.DrawLines($pen, [System.Drawing.PointF[]]@(
    [System.Drawing.PointF]::new(27,41),[System.Drawing.PointF]::new(78,41)))
$graphics.DrawLines($pen, [System.Drawing.PointF[]]@(
    [System.Drawing.PointF]::new(65,28),[System.Drawing.PointF]::new(79,41),[System.Drawing.PointF]::new(65,54)))
$graphics.DrawLines($pen, [System.Drawing.PointF[]]@(
    [System.Drawing.PointF]::new(81,67),[System.Drawing.PointF]::new(30,67)))
$graphics.DrawLines($pen, [System.Drawing.PointF[]]@(
    [System.Drawing.PointF]::new(43,54),[System.Drawing.PointF]::new(29,67),[System.Drawing.PointF]::new(43,80)))
$bitmap.Save($png, [System.Drawing.Imaging.ImageFormat]::Png)
$pen.Dispose(); $background.Dispose(); $graphics.Dispose(); $bitmap.Dispose()
# Windows previously had only a 256px ICO entry and downscaled it for the title
# bar. Include native small sizes so both arrows retain the original vector color.
$source = [System.Drawing.Bitmap]::new($png)
$sizes = @(16, 24, 32, 48, 64, 256)
$images = @()
foreach ($size in $sizes) {
    $small = [System.Drawing.Bitmap]::new($size, $size)
    $scaled = [System.Drawing.Graphics]::FromImage($small)
    $scaled.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $scaled.PixelOffsetMode = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality
    $scaled.DrawImage($source, 0, 0, $size, $size)
    $scaled.Dispose()
    $memory = [System.IO.MemoryStream]::new()
    $small.Save($memory, [System.Drawing.Imaging.ImageFormat]::Png)
    $images += ,$memory.ToArray()
    $memory.Dispose(); $small.Dispose()
}
$source.Dispose()
$stream = [System.IO.MemoryStream]::new()
$writer = [System.IO.BinaryWriter]::new($stream)
$writer.Write([uint16]0); $writer.Write([uint16]1); $writer.Write([uint16]$sizes.Count)
$offset = 6 + 16 * $sizes.Count
for ($i = 0; $i -lt $sizes.Count; $i++) {
    $dimension = if ($sizes[$i] -eq 256) { 0 } else { $sizes[$i] }
    $writer.Write([byte]$dimension); $writer.Write([byte]$dimension)
    $writer.Write([byte]0); $writer.Write([byte]0)
    $writer.Write([uint16]1); $writer.Write([uint16]32)
    $writer.Write([uint32]$images[$i].Length); $writer.Write([uint32]$offset)
    $offset += $images[$i].Length
}
foreach ($bytes in $images) { $writer.Write([byte[]]$bytes) }
$writer.Flush()
[System.IO.File]::WriteAllBytes($ico, $stream.ToArray())
$writer.Dispose(); $stream.Dispose()
