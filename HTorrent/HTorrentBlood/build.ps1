# Builds the Blood desktop app and its Windows installer:
#   build\dist\HTorrent\                       HTorrent.exe, player\, licenses
#   build\installer\HTorrent-Blood-Setup-<version>.exe
# Needs Blood 0.0.26 (%LOCALAPPDATA%\Programs\Blood, or set BLOOD to blood.exe), the .NET 10 SDK for the stream player,
# and NSIS 3 (makensis on PATH). Run it with: powershell -ExecutionPolicy Bypass -File build.ps1
$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
$compose = Join-Path $here '..\HTorrentCompose' | Resolve-Path
$root = Join-Path $here '..\..' | Resolve-Path
$version = (Get-Content "$root\VERSION" -Raw).Trim()
$dist = "$here\build\dist\HTorrent"
$setup = "$here\build\installer\HTorrent-Blood-Setup-$version.exe"

$blood = if ($env:BLOOD) { $env:BLOOD } else { "$env:LOCALAPPDATA\Programs\Blood\bin\blood.exe" }
$dotnet = if (Test-Path "$env:USERPROFILE\.dotnet\dotnet.exe") { "$env:USERPROFILE\.dotnet\dotnet.exe" } else { 'dotnet' }
if (-not (Test-Path $blood)) { throw "Blood was not found at $blood" }
if (-not (Select-String -Path "$here\package.blood" -SimpleMatch "version: `"$version`"" -Quiet)) { throw "package.blood is not at version $version" }

function Invoke-Tool([string]$Program, [string[]]$Arguments) {
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Program failed with exit code $LASTEXITCODE" }
}

if (Test-Path "$here\build") { Remove-Item "$here\build" -Recurse -Force }
New-Item -ItemType Directory -Force $dist, "$here\build\installer" | Out-Null

Push-Location $here
try { Invoke-Tool $blood @('build', '--release', '-o', "$dist\HTorrent.exe") } finally { Pop-Location }

Push-Location "$compose\player"
try { Invoke-Tool $dotnet @('publish', 'HTorrentPlayer.fsproj', '-c', 'Release', '-r', 'win-x64', '--self-contained', 'true', '-o', "$dist\player") } finally { Pop-Location }
Remove-Item "$dist\player\*.pdb"

Copy-Item "$root\LICENSE" "$dist\LICENSE.txt"
Copy-Item "$compose\RQBIT-NOTICE.md", "$compose\TORRENTSEARCH-NOTICE.md", "$compose\HALITE-NOTICE.md" $dist
# The installer's uninstall step removes licenses\ as a whole, so the port's own notices go there.
New-Item -ItemType Directory -Force "$dist\licenses" | Out-Null
Copy-Item "$compose\licenses\*", "$here\licenses\*", "$here\BLOODTORRENT-NOTICE.md", "$root\android\DLORA-NOTICE.md" "$dist\licenses"
Remove-Item "$dist\licenses\jsoup-LICENSE.txt"

Invoke-Tool 'makensis' @('-V2', "-DVERSION=$version", "-DSOURCE_DIR=$dist", "-DOUT_FILE=$setup", "$compose\installer\HTorrent.nsi")
Get-FileHash $setup -Algorithm SHA256 | Format-List
