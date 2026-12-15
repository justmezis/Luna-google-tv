# Generuje ikone aplikacji i baner Android TV (PNG) do app/src/main/res.
Add-Type -AssemblyName System.Drawing
$res = Join-Path $PSScriptRoot '..\app\src\main\res'

function New-Canvas([int]$w, [int]$h) {
    $bmp = New-Object System.Drawing.Bitmap $w, $h
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.SmoothingMode = 'AntiAlias'
    $g.TextRenderingHint = 'AntiAliasGridFit'
    $rect = New-Object System.Drawing.Rectangle 0, 0, $w, $h
    $c1 = [System.Drawing.Color]::FromArgb(255, 20, 8, 48)
    $c2 = [System.Drawing.Color]::FromArgb(255, 98, 46, 196)
    $brush = New-Object System.Drawing.Drawing2D.LinearGradientBrush $rect, $c1, $c2, 35
    $g.FillRectangle($brush, $rect)
    return @($bmp, $g)
}

function Draw-Moon($g, [float]$x, [float]$y, [float]$d) {
    $outer = New-Object System.Drawing.Drawing2D.GraphicsPath
    $outer.AddEllipse($x, $y, $d, $d)
    $inner = New-Object System.Drawing.Drawing2D.GraphicsPath
    $inner.AddEllipse($x + $d * 0.32, $y - $d * 0.12, $d, $d)
    $region = New-Object System.Drawing.Region $outer
    $region.Exclude($inner)
    $g.FillRegion([System.Drawing.Brushes]::White, $region)
}

# Ikony launchera
foreach ($pair in @(@('mipmap-mdpi', 48), @('mipmap-hdpi', 72), @('mipmap-xhdpi', 96), @('mipmap-xxhdpi', 144), @('mipmap-xxxhdpi', 192))) {
    $s = $pair[1]
    $bmp, $g = New-Canvas $s $s
    Draw-Moon $g ($s * 0.18) ($s * 0.18) ($s * 0.64)
    $dir = Join-Path $res $pair[0]
    New-Item -ItemType Directory -Force $dir | Out-Null
    $bmp.Save((Join-Path $dir 'ic_launcher.png'), [System.Drawing.Imaging.ImageFormat]::Png)
    $g.Dispose(); $bmp.Dispose()
}

# Baner TV 320x180 dp -> xhdpi 640x360
$w = 640; $h = 360
$bmp, $g = New-Canvas $w $h
Draw-Moon $g 60 90 180
$font = New-Object System.Drawing.Font 'Segoe UI Semibold', 72, ([System.Drawing.FontStyle]::Bold), ([System.Drawing.GraphicsUnit]::Pixel)
$g.DrawString('Luna', $font, [System.Drawing.Brushes]::White, 270, 105)
$small = New-Object System.Drawing.Font 'Segoe UI', 34, ([System.Drawing.FontStyle]::Regular), ([System.Drawing.GraphicsUnit]::Pixel)
$g.DrawString('TV', $small, (New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(220, 210, 190, 255))), 276, 195)
$dir = Join-Path $res 'drawable-xhdpi'
New-Item -ItemType Directory -Force $dir | Out-Null
$bmp.Save((Join-Path $dir 'banner.png'), [System.Drawing.Imaging.ImageFormat]::Png)
$g.Dispose(); $bmp.Dispose()
Write-Output 'Ikony wygenerowane.'
