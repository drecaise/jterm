# Records, builds and verifies the AOT cache of a jpackage app image on Windows
# (docs/superpowers/specs/2026-11-24-startup-aot-cache-design.md, section 3). The Unix twin is
# build-aot-cache.sh; keep the two in step.
#
#   build-aot-cache.ps1 -AppImage <dir holding jterm.exe>
#   build-aot-cache.ps1 -AppImage <installed dir> -VerifyOnly
#
# -VerifyOnly only checks that an image (typically the MSI installed on the runner) starts with its
# cache in use: the installer must keep the jar's and runtime's timestamps, or the JVM drops it.
#
# Training runs through the image's own launcher, so the cache is recorded by exactly the runtime
# and class path that ship. Needs a desktop session: jterm shows its window and starts a terminal,
# then leaves by itself (-Djterm.aotTraining=true). Must run after every change to the image's jar
# or runtime and before the installer is built: the JVM drops a cache whose jar changed.
param([Parameter(Mandatory = $true)][string]$AppImage, [switch]$VerifyOnly)
$ErrorActionPreference = "Stop"

$launcher = Join-Path $AppImage "jterm.exe"
$appDir = Join-Path $AppImage "app"
$cfg = Join-Path $appDir "jterm.cfg"
$cache = Join-Path $appDir "jterm.aot"
foreach ($f in $launcher, $cfg) { if (-not (Test-Path $f)) { throw "not found: $f" } }
$named = Select-String -Path $cfg -Pattern "AOTCache" -Quiet
if ($VerifyOnly -and -not ($named -and (Test-Path $cache))) { throw "$AppImage has no AOT cache" }
if (-not $VerifyOnly -and $named) { throw "$cfg already names an AOT cache" }

$work = Join-Path ([IO.Path]::GetTempPath()) ("jterm-aot-" + [Guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force $work | Out-Null
$conf = Join-Path $work "jterm.aotconf"

# One launch of the image's launcher with a throwaway configuration: an empty config folder, so the
# vault is never opened, nothing user-specific can reach the cache, and no real config is touched.
function Invoke-Jterm([string]$Step, [string]$JvmOptions) {
    $home2 = Join-Path $work "home-$Step"
    New-Item -ItemType Directory -Force (Join-Path $home2 "Roaming"), (Join-Path $home2 "Local") | Out-Null
    $psi = New-Object System.Diagnostics.ProcessStartInfo $launcher, ""
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.EnvironmentVariables["APPDATA"] = Join-Path $home2 "Roaming"
    $psi.EnvironmentVariables["LOCALAPPDATA"] = Join-Path $home2 "Local"
    $psi.EnvironmentVariables["JAVA_TOOL_OPTIONS"] = "-Duser.home=$home2 $JvmOptions"
    $p = [Diagnostics.Process]::Start($psi)
    $out = $p.StandardOutput.ReadToEndAsync()
    $err = $p.StandardError.ReadToEndAsync()
    # /T: jpackage's launcher runs the JVM as a child process.
    if (-not $p.WaitForExit(300000)) { taskkill /T /F /PID $p.Id | Out-Null; throw "$Step timed out" }
    $p.WaitForExit()
    Write-Host "---- $Step (exit $($p.ExitCode))"
    Write-Host ($out.Result + $err.Result)
    if ($p.ExitCode -ne 0) { throw "$Step failed with exit status $($p.ExitCode)" }
}

try {
    if ($VerifyOnly) {
        Invoke-Jterm "verify" "-Djterm.aotTraining=true -XX:AOTMode=on"
        Write-Host "AOT cache in use: $cache"
        return
    }
    Invoke-Jterm "record" "-Djterm.aotTraining=true -XX:AOTMode=record -XX:AOTConfiguration=$conf"
    # Create mode builds the cache and exits without running jterm: no window.
    Invoke-Jterm "create" "-XX:AOTMode=create -XX:AOTConfiguration=$conf -XX:AOTCache=$cache"
    # Only now, so that the steps above never ran against a cache that did not exist yet.
    Add-Content -Path $cfg -Value 'java-options=-XX:AOTCache=$APPDIR\jterm.aot'
    # AOTMode=on refuses to start when the cache cannot be used (the default, auto, would start
    # without it silently): a release can't ship a cache that is never used.
    Invoke-Jterm "verify" "-Djterm.aotTraining=true -XX:AOTMode=on"
    Write-Host "AOT cache: $cache ($((Get-Item $cache).Length) bytes)"
} finally {
    Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
}
