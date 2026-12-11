$ffmpeg = Join-Path $PSScriptRoot 'ffmpeg.exe'
if (-not (Test-Path -LiteralPath $ffmpeg)) { Write-Host "Khong tim thay ffmpeg.exe trong thu muc tools."; exit 1 }
if ($args.Count -eq 0) { Write-Host "Hay keo file mp4 vao 'Chuyen video.bat'."; exit 0 }

$failed = 0
foreach ($file in $args) {
    if (-not (Test-Path -LiteralPath $file -PathType Leaf)) { Write-Host "Khong tim thay: $file"; $failed++; continue }
    $item = Get-Item -LiteralPath $file
    $out = Join-Path $item.DirectoryName ($item.BaseName + '_dienthoai.mp4')
    $part = Join-Path $item.DirectoryName ($item.BaseName + '_dang-chuyen.mp4')
    if (Test-Path -LiteralPath $out) { Write-Host "Da co san, bo qua: $out"; continue }

    Write-Host "`nDang chuyen: $($item.Name)"
    # Only shrink: width above 1920 becomes 1920, height follows. Frame rate is capped at 60.
    & $ffmpeg -hide_banner -loglevel error -stats -y -i $item.FullName `
        -vf "scale='min(1920,iw)':-2" -fpsmax 60 `
        -c:v libx264 -profile:v high -preset fast -crf 20 -pix_fmt yuv420p `
        -c:a aac -b:a 160k -movflags +faststart $part
    if ($LASTEXITCODE -eq 0) {
        Move-Item -LiteralPath $part -Destination $out
        Write-Host "Xong: $out"
    } else {
        Write-Host "LOI khi chuyen: $($item.Name)"
        $failed++
    }
}
exit $failed
