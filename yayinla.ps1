# Yeni sürüm yayımlar: test eder, derler, APK'ları ve surum.json dosyasını GitHub sürümüne koyar.
# Önce app/build.gradle.kts içinde versionCode ve versionName artırılmalıdır.
# Kullanım: .\yayinla.ps1 -Depo kullanici/depo -Notlar "Neler değişti"   (-YalnizHazirla: yüklemeden hazırlar)
param([Parameter(Mandatory)][string]$Notlar, [Parameter(Mandatory)][string]$Depo, [switch]$YalnizHazirla)
$ErrorActionPreference = 'Stop'
$kok = $PSScriptRoot
# Telefondaki uygulama yalnızca aynı anahtarla imzalanmış APK ile güncellenir.
$imza = 'c70347b0'

$gradle = [IO.File]::ReadAllText("$kok\app\build.gradle.kts")
$kod = [int][regex]::Match($gradle, 'versionCode = (\d+)').Groups[1].Value
$ad = [regex]::Match($gradle, 'versionName = "([^"]+)"').Groups[1].Value
$adres = "https://github.com/$Depo/releases/latest/download"

& "$kok\gradlew.bat" -p $kok testDebugUnitTest :core:test :app:assembleRelease "-PnovaUpdateUrl=$adres" --console=plain -q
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
$utf8 = New-Object Text.UTF8Encoding $false
$json = [ordered]@{ versionCode = $kod; versionName = $ad; notes = $Notlar; files = $dosyalar } | ConvertTo-Json -Depth 4
[IO.File]::WriteAllText("$cikti\surum.json", $json, $utf8)
[IO.File]::WriteAllText("$cikti\notlar.md", $Notlar, $utf8)
$json
if ($YalnizHazirla) { return }

# Sürüm etiketi GitHub'daki son koda konur; gönderilmemiş kodla yayımlanırsa etiket yanlış koda işaret eder.
$yerel = git -C $kok rev-parse HEAD; $uzak = (git -C $kok ls-remote origin refs/heads/main) -split '\s+' | Select-Object -First 1
if ($yerel -ne $uzak -or (git -C $kok status --porcelain)) { throw 'Kod commit edilip GitHub''a gönderilmemiş; yayımlanmadı.' }
& "$env:ProgramFiles\GitHub CLI\gh.exe" release create "v$ad" @yuklenecek "$cikti\surum.json" --repo $Depo --title "Zembil $ad" --notes-file "$cikti\notlar.md" --latest
if ($LASTEXITCODE -ne 0) { throw 'GitHub yayını oluşturulamadı.' }
