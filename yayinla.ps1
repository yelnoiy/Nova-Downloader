# Yeni sürüm yayımlar: test eder, derler, APK'ları ve surum.json dosyasını GitHub sürümüne koyar.
# Önce app/build.gradle.kts içinde versionCode ve versionName artırılmalıdır.
# Kullanım: .\yayinla.ps1 -Depo kullanici/depo -Notlar "Neler değişti"   (-YalnizHazirla: yüklemeden hazırlar, -TestYok: testleri çalıştırmaz)
param([Parameter(Mandatory)][string]$Notlar, [Parameter(Mandatory)][string]$Depo, [switch]$YalnizHazirla, [switch]$TestYok)
$ErrorActionPreference = 'Stop'
$kok = $PSScriptRoot
# Telefondaki uygulama yalnızca aynı anahtarla imzalanmış APK ile güncellenir.
$imza = 'c70347b0'

$gradle = [IO.File]::ReadAllText("$kok\app\build.gradle.kts")
$kod = [int][regex]::Match($gradle, 'versionCode = (\d+)').Groups[1].Value
$ad = [regex]::Match($gradle, 'versionName = "([^"]+)"').Groups[1].Value
$adres = "https://github.com/$Depo/releases/latest/download"

$testler = if ($TestYok) { @() } else { 'testDebugUnitTest', ':core:test', ':patch-tool:test' }
& "$kok\gradlew.bat" -p $kok @testler :app:assembleRelease "-PnovaUpdateUrl=$adres" --console=plain -q
if ($LASTEXITCODE -ne 0) { throw 'Test veya derleme başarısız; yayımlanmadı.' }

$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:USERPROFILE\AndroidSdk" }
$araclar = (Get-ChildItem "$sdk\build-tools" | Sort-Object { [version]($_.Name -replace '[^\d.].*$') } | Select-Object -Last 1).FullName
$cikti = "$kok\dist\$ad"
New-Item -ItemType Directory -Force $cikti | Out-Null
$dosyalar = [ordered]@{}
$yuklenecek = @()
foreach ($abi in 'arm64-v8a', 'armeabi-v7a', 'x86_64') {
    $dosya = "Zembil-$ad-$abi.apk"; $apk = "$cikti\$dosya"
    Copy-Item "$kok\app\build\outputs\apk\release\app-$abi-release.apk" $apk -Force
    $sertifika = & "$araclar\apksigner.bat" verify --print-certs $apk | Out-String
    if ($sertifika -notmatch "SHA-256 digest: $imza") { throw 'APK farklı bir anahtarla imzalanmış; telefonlar bu güncellemeyi kuramaz.' }
    $bilgi = & "$araclar\aapt2.exe" dump badging $apk | Out-String
    if ($bilgi -notmatch "versionCode='$kod' versionName='$([regex]::Escape($ad))'") { throw 'APK sürümü beklenenden farklı.' }
    $dosyalar[$abi] = [ordered]@{ file = $dosya; size = (Get-Item $apk).Length; sha256 = (Get-FileHash $apk).Hash.ToLower() }
    $yuklenecek += $apk
}

# Son sürümlerden bu sürüme küçük güncelleme dosyaları. Eski APK'lar kendi yayınlarımızdan iner ve iş bitince silinir.
$gh = "$env:ProgramFiles\GitHub CLI\gh.exe"
$eski = "$cikti\eski"
Remove-Item "$cikti\*.yama", $eski -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force $eski | Out-Null
$etiketler = @(& $gh release list --repo $Depo --limit 10 --json tagName --jq '.[].tagName' | Where-Object { $_ -ne "v$ad" } | Select-Object -First 3)
if ($LASTEXITCODE -ne 0) { throw 'Eski sürümlerin listesi alınamadı.' }
foreach ($etiket in $etiketler) {
    $gecici = "$eski\$etiket"
    & $gh release download $etiket --repo $Depo --dir $gecici --pattern 'surum.json' --pattern '*arm64-v8a.apk' --pattern '*armeabi-v7a.apk'
    if ($LASTEXITCODE -ne 0) { throw "$etiket indirilemedi." }
    $o = [IO.File]::ReadAllText("$gecici\surum.json") | ConvertFrom-Json
    foreach ($abi in 'arm64-v8a', 'armeabi-v7a') {
        $e = $o.files.$abi; if (-not $e) { continue }
        if ((Get-FileHash "$gecici\$($e.file)").Hash -ne $e.sha256) { throw "$($e.file) bozuk indi." }
        Move-Item "$gecici\$($e.file)" "$eski\$($o.versionCode)_$abi.apk"
    }
}
$env:NOVA_YAMA = $cikti
& "$kok\gradlew.bat" -p $kok :patch-tool:run --console=plain -q
if ($LASTEXITCODE -ne 0) { throw 'Küçük güncellemeler üretilemedi; yayımlanmadı.' }
foreach ($abi in 'arm64-v8a', 'armeabi-v7a') {
    $yamalar = [ordered]@{}
    foreach ($e in Get-ChildItem $eski -Filter "*_$abi.apk") {
        $kaynak = $e.BaseName.Split('_')[0]; $yama = Get-Item "$cikti\Zembil-$ad-$abi-$kaynak.yama"
        # Yarıdan büyükse tam dosyaya göre kazandırmaz.
        if ($yama.Length * 2 -gt $dosyalar[$abi].size) { continue }
        $yamalar[$kaynak] = [ordered]@{ file = $yama.Name; size = $yama.Length; sha256 = (Get-FileHash $yama.FullName).Hash.ToLower(); from = $e.Length }
        $yuklenecek += $yama.FullName
    }
    if ($yamalar.Count) { $dosyalar[$abi].patches = $yamalar }
}
if (-not $YalnizHazirla) { Remove-Item $eski -Recurse -Force }
$utf8 = New-Object Text.UTF8Encoding $false
$json = [ordered]@{ versionCode = $kod; versionName = $ad; notes = $Notlar; files = $dosyalar } | ConvertTo-Json -Depth 6
[IO.File]::WriteAllText("$cikti\surum.json", $json, $utf8)
[IO.File]::WriteAllText("$cikti\notlar.md", $Notlar, $utf8)
$json
if ($YalnizHazirla) { return }

# Sürüm etiketi GitHub'daki son koda konur; gönderilmemiş kodla yayımlanırsa etiket yanlış koda işaret eder.
$yerel = git -C $kok rev-parse HEAD; $uzak = (git -C $kok ls-remote origin refs/heads/main) -split '\s+' | Select-Object -First 1
if ($yerel -ne $uzak -or (git -C $kok status --porcelain)) { throw 'Kod commit edilip GitHub''a gönderilmemiş; yayımlanmadı.' }
& $gh release create "v$ad" @yuklenecek "$cikti\surum.json" --repo $Depo --title "Zembil $ad" --notes-file "$cikti\notlar.md" --latest
if ($LASTEXITCODE -ne 0) { throw 'GitHub yayını oluşturulamadı.' }
