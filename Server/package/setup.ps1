# Sets up a Weird Streamer release package for Windows (the folder this script is in): checks for
# ffmpeg (offers winget), writes config.yml (HTTP or HTTPS, with a self-signed certificate if
# asked), can create the admin user, can install the server as a Windows service that starts at
# boot, and prints the address where the web UI is, where the admin adds the libraries in Settings.
# The counterpart of setup.sh.
#
# Run it with setup.cmd (double-click it, or run it from a PowerShell window), or:
#   powershell -ExecutionPolicy Bypass -File setup.ps1
#
#   setup.ps1                   all of it, asking as it goes
#   setup.ps1 service           install the Windows service only (needs an administrator PowerShell)
#   setup.ps1 remove-service    stop and remove the service
#   setup.ps1 guide [-Check]    set up the Guide's voice-overs (Piper and two voices) and music
#   setup.ps1 faces [-Check]    set up recognizing actors in a scene (OpenCV and its face models)
#                               (-Check: only report)
#   setup.ps1 upgrade [-Check]  install the latest release over this one (-Check: only say whether
#                               there's a newer one)
#   setup.ps1 restore [<file>] [-WithConfig]
#                               put a backup back (asks which one without <file>)
#   setup.ps1 help              this text
#
# Without the service, run the server with .\bin\weird-streamer.exe from this folder.

param([string]$Command = '', [string]$File = '', [switch]$Check, [switch]$WithConfig)

Set-Location $PSScriptRoot

function Ask($question, $default) {
    $answer = Read-Host "$question [$default]"
    if ([string]::IsNullOrWhiteSpace($answer)) { return $default }
    return $answer.Trim()
}

function AskYes($question, $defaultYes) {
    if ($defaultYes) { $hint = '[Y/n]' } else { $hint = '[y/N]' }
    $answer = Read-Host "$question $hint"
    if ([string]::IsNullOrWhiteSpace($answer)) { return [bool]$defaultYes }
    return ($answer.Trim() -match '^[Yy]')
}

function Fail($message) {
    Write-Host $message -ForegroundColor Red
    exit 1
}

# Invoke-Cli runs bin\wscli.exe with these arguments in this window and returns its exit status. Not with
# & (which would pipe its output inside a function): wscli asks for passwords on the console,
# and its "Password: " prompt (no newline) wouldn't show through a pipe.
function Invoke-Cli {
    $quoted = ($args | ForEach-Object { '"' + ($_ -replace '"', '\"') + '"' }) -join ' '
    $p = Start-Process -FilePath (Join-Path $PSScriptRoot 'bin\wscli.exe') -ArgumentList $quoted `
        -WorkingDirectory $PSScriptRoot -NoNewWindow -Wait -PassThru
    return $p.ExitCode
}

function Test-Elevated {
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = New-Object Security.Principal.WindowsPrincipal($identity)
    return $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
}

# This folder's server's Windows service, or $null (another folder's service of that name isn't ours).
function Get-OurService {
    $svc = Get-CimInstance Win32_Service -Filter "Name='WeirdStreamer'" -ErrorAction SilentlyContinue
    if ($svc -and $svc.PathName -and $svc.PathName.ToLower().Contains((Join-Path $PSScriptRoot 'bin\weird-streamer.exe').ToLower())) { return $svc }
    return $null
}

# Restarts a running service of this folder's server (wscli server restart: no administrator needed,
# the service's recovery actions start it again), asking first if someone is watching.
function Restart-OurService($why) {
    $svc = Get-OurService
    if (-not $svc -or $svc.State -ne 'Running') { Write-Host "Restart the server $why."; return }
    $status = Invoke-Cli server restart
    if ($status -eq 2 -and (AskYes 'Restarting the server ends what''s being watched. Restart it now?' $false)) {
        $status = Invoke-Cli server restart --force
    }
    if ($status -ne 0) { Write-Host "Restart the server when no one is watching (.\bin\wscli.exe server restart) $why." }
}

function Step-FFmpeg {
    $onPath = [bool](Get-Command ffmpeg -ErrorAction SilentlyContinue)
    $here = Test-Path 'ffmpeg\bin\ffmpeg.exe'
    if ($onPath -or $here) { return }
    Write-Host '== ffmpeg'
    Write-Host 'The server needs ffmpeg (and ffprobe) to play most videos and make thumbnails. None was found.'
    if (Get-Command winget -ErrorAction SilentlyContinue) {
        if (AskYes 'Install it now with winget (Gyan.FFmpeg)?' $true) {
            winget install --id Gyan.FFmpeg -e --accept-source-agreements | Out-Host
            Write-Host 'A new PowerShell window (and the service, started after this) will find it on the PATH.'
        } else {
            Write-Host 'Install ffmpeg (https://www.gyan.dev/ffmpeg/builds/, the "full" build) and put its bin folder on the PATH, or into ffmpeg\bin here.'
        }
    } else {
        Write-Host 'Install ffmpeg (https://www.gyan.dev/ffmpeg/builds/, the "full" build) and put its bin folder on the PATH, or into ffmpeg\bin here.'
    }
}

function Step-Config {
    Write-Host '== Settings (written to config.yml; config.example.yml explains them all)'
    if (Test-Path 'config.yml') {
        Write-Host 'config.yml is there already; keeping it.'
        return
    }
    $name = Ask 'Server name, which the apps show' $env:COMPUTERNAME
    $port = Ask 'Port to listen on' '9000'
    $options = @('-name', $name, '-port', $port)
    if (AskYes 'Use HTTPS (with HTTP/2)?' $false) {
        $dir = Ask 'Folder for the certificate and key' 'var\config'
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
        if ((Test-Path "$dir\cert.pem") -and (Test-Path "$dir\key.pem")) {
            Write-Host "Using $dir\cert.pem and $dir\key.pem."
        } elseif (AskYes 'Generate a self-signed certificate and key there?' $true) {
            if ((Invoke-Cli config self-signed $dir $env:COMPUTERNAME) -ne 0) { Fail 'Making the certificate failed (see above).' }
        } else {
            Write-Host "Put your certificate and key in $dir as cert.pem and key.pem before starting."
        }
        $options += @('-cert', "$dir\cert.pem", '-key', "$dir\key.pem")
    }
    if ((Invoke-Cli config init config.example.yml @options) -ne 0) { Fail 'Writing config.yml failed (see above).' }
    Write-Host 'config.yml holds the sign-in secret: only this account (and administrators) can read it.'
}

function Step-Admin {
    Write-Host '== Admin user'
    if (-not (AskYes 'Create the admin user now?' $true)) { return }
    $admin = Ask 'Admin username' 'admin'
    if ((Invoke-Cli user create $admin --admin) -ne 0) {
        Write-Host "Couldn't create $admin (see above). Add it later with: .\bin\wscli.exe user create $admin --admin" -ForegroundColor Yellow
    }
}

# Returns $true when the user wants the service (whether or not it could be installed here).
function Step-Service {
    Write-Host '== Service'
    if (-not (AskYes 'Run the server as a Windows service (it starts at boot)?' $true)) { return $false }
    if (Test-Elevated) {
        if ((Invoke-Cli service install) -ne 0) { Write-Host 'Installing the service failed (see above).' -ForegroundColor Yellow }
    } else {
        Write-Host 'Installing a service needs an administrator PowerShell: open one (Run as administrator), then run:'
        Write-Host "  cd `"$PSScriptRoot`""
        Write-Host '  .\bin\wscli.exe service install'
    }
    return $true
}

function Step-Address {
    $port = '9000'
    $https = $false
    if (Test-Path 'config.yml') {
        foreach ($line in (Get-Content 'config.yml')) {
            if ($line -match '^  port: *(\d+)') { $port = $matches[1]; break }
        }
        foreach ($line in (Get-Content 'config.yml')) {
            if ($line -match '^  certFile: *"?[^"\s]') { $https = $true; break }
        }
    }
    $scheme = 'http'
    if ($https) { $scheme = 'https' }
    Write-Host ''
    Write-Host "Open $scheme`://$($env:COMPUTERNAME):$port/ in a browser, and sign in as the admin. Add your libraries in Settings."
    if ($https) { Write-Host 'With a self-signed certificate, the browser asks you to accept it first.' }
}

# The Guide's extras (docs/GUIDE.md), listed with their checksums in guide-extras.tsv, as setup.sh's
# guide step: voice-overs on the credits (Piper, a pinned piper-tts in var\piper, and two announcers'
# voices in var\piper-voices: about 180 MB with Piper's own) and the music under the Weather channel and
# the Guide channel's cards (20 tracks, about 140 MB, in var\guide-music). Each is asked about;
# config.yml is set through bin\wscli.exe. $Mode: ask (a running service restarts after), flow (from
# setup: the server isn't running yet) or check (only report).
$PiperVersion = '1.8.0'

function Get-GuideExtras($kind) {
    Get-Content (Join-Path $PSScriptRoot 'guide-extras.tsv') | Where-Object { $_ -notmatch '^#' -and $_.Trim() } |
        ForEach-Object { $f = $_ -split "`t"; if ($f[0] -eq $kind) { [pscustomobject]@{ Name = $f[1]; Url = $f[2]; Sha = $f[3] } } }
}

function Test-GuideExtras($kind, $folder) {
    foreach ($e in Get-GuideExtras $kind) { if (-not (Test-Path (Join-Path $folder $e.Name))) { return $false } }
    return $true
}

# Downloads $kind's files into $folder, each checked against its SHA-256 (one there already is kept).
function Get-Checked($kind, $folder) {
    New-Item -ItemType Directory -Force -Path $folder | Out-Null
    $ok = $true
    $ProgressPreference = 'SilentlyContinue' # Invoke-WebRequest is many times slower drawing its bar
    foreach ($e in Get-GuideExtras $kind) {
        $file = Join-Path $folder $e.Name
        if ((Test-Path $file) -and (Get-FileHash $file -Algorithm SHA256).Hash -eq $e.Sha.ToUpper()) { continue }
        Write-Host "  $($e.Name)"
        $part = "$file.part"
        try {
            Invoke-WebRequest -Uri $e.Url -OutFile $part -UseBasicParsing
            if ((Get-FileHash $part -Algorithm SHA256).Hash -ne $e.Sha.ToUpper()) { throw 'not the file expected' }
            Move-Item -Force $part $file
        } catch {
            Remove-Item -Force -ErrorAction SilentlyContinue $part
            Write-Host "  $($e.Name) couldn't be downloaded, or wasn't the file expected." -ForegroundColor Yellow
            $ok = $false
        }
    }
    return $ok
}

# The python.exe of a Python 3.9 or later with venv (through the py launcher, or python; not the
# Microsoft Store's placeholder, which only opens the Store), or $null.
function Find-Python {
    # what an install just now (winget) added to the PATH, which this window's PATH predates
    $env:Path = [Environment]::GetEnvironmentVariable('Path', 'Machine') + ';' + [Environment]::GetEnvironmentVariable('Path', 'User')
    $check = 'import sys, venv, ensurepip; print(sys.executable) if sys.version_info >= (3, 9) else sys.exit(1)'
    $candidates = @('py', 'python')
    # and where python.org's installers put it (for this user, or for everyone), newest first
    foreach ($root in @("$env:LOCALAPPDATA\Programs\Python", "$env:ProgramFiles")) {
        Get-ChildItem -Path $root -Directory -Filter 'Python3*' -ErrorAction SilentlyContinue | Sort-Object Name -Descending |
            ForEach-Object { $candidates += (Join-Path $_.FullName 'python.exe') }
    }
    foreach ($exe in $candidates) {
        if (-not (Get-Command $exe -ErrorAction SilentlyContinue)) { continue }
        if ($exe -eq 'py') { $out = & py -3 -c $check 2>$null } else { $out = & $exe -c $check 2>$null }
        $path = ([string]$out).Trim()
        if ($LASTEXITCODE -eq 0 -and $path -and (Test-Path $path)) { return $path }
    }
    return $null
}

# Whether Piper says a line with Ryan's voice (writes nothing that stays); shows why when it can't.
function Test-Piper($piperExe, $voices, [switch]$Quiet) {
    if (-not (Test-Path $piperExe)) { return $false }
    $test = Join-Path $PSScriptRoot 'var\.piper-test.wav'
    $said = 'Stay tuned.' | & $piperExe -m (Join-Path $voices 'en_US-ryan-high.onnx') -f $test 2>&1
    $ok = Test-Path $test
    Remove-Item -Force -ErrorAction SilentlyContinue $test
    if (-not $ok -and -not $Quiet) { $said | Select-Object -Last 3 | ForEach-Object { Write-Host "  $_" } } # why Piper couldn't
    return $ok
}

function Step-Guide($Mode) {
    $piper = Join-Path $PSScriptRoot 'var\piper'
    $voices = Join-Path $PSScriptRoot 'var\piper-voices'
    $music = Join-Path $PSScriptRoot 'var\guide-music'
    $piperExe = Join-Path $piper 'Scripts\piper.exe'
    $haveVoices = Test-GuideExtras voice $voices
    $havePiper = $haveVoices -and (Test-Piper $piperExe $voices -Quiet) # installed, and it runs
    $haveMusic = Test-GuideExtras music $music
    $config = ''
    if (Test-Path 'config.yml') { $config = Get-Content 'config.yml' -Raw }
    if ($Mode -eq 'check') {
        if ($havePiper -and $haveVoices) { Write-Host "Voice-overs: Piper and its voices are installed ($piper)." }
        else { Write-Host 'Voice-overs: not set up (setup.cmd guide installs Piper and two voices, about 180 MB).' }
        if ($haveMusic) { Write-Host "Music: the 20 tracks are in $music." }
        else { Write-Host 'Music: not downloaded (setup.cmd guide downloads 20 tracks, about 140 MB).' }
        if ($config -notmatch '(?m)^  piperCommand:') { Write-Host 'config.yml has no guide.piperCommand: the server makes no voice-overs.' }
        return
    }
    if (-not $config) { Write-Host "There's no config.yml yet: run setup.cmd first." -ForegroundColor Yellow; return }
    $changed = $false

    # Voice-overs: Piper in its own Python environment, and the announcers' voices
    if ($havePiper -and $haveVoices) {
        Write-Host 'Voice-overs: Piper and its voices are installed.'
        if ($config -notmatch '(?m)^  piperCommand:') { if ((Invoke-Cli config set-piper $piperExe $voices) -eq 0) { $changed = $true } }
    } elseif (AskYes 'Set up the Guide''s voice-overs ("Stay tuned for..." over the credits): Piper and two voices, about 180 MB?' $true) {
        $python = Find-Python
        if (-not $python -and (Get-Command winget -ErrorAction SilentlyContinue) -and
            (AskYes 'Piper needs Python 3: install Python 3.12 with winget?' $true)) {
            winget install --id Python.Python.3.12 -e --accept-source-agreements --accept-package-agreements | Out-Host
            $python = Find-Python
        }
        if (-not $python) {
            Write-Host 'Piper needs Python 3.9 or later (python.org, or: winget install Python.Python.3.12), then setup.cmd guide.' -ForegroundColor Yellow
        } else {
            # onnxruntime, which Piper runs on, needs Microsoft's Visual C++ runtime
            if (-not (Test-Path "$env:SystemRoot\System32\vcruntime140_1.dll")) {
                if ((Get-Command winget -ErrorAction SilentlyContinue) -and
                    (AskYes 'Piper needs the Microsoft Visual C++ runtime: install it with winget?' $true)) {
                    winget install --id Microsoft.VCRedist.2015+.x64 -e --accept-source-agreements --accept-package-agreements | Out-Host
                } else {
                    Write-Host 'Install the Microsoft Visual C++ Redistributable (x64), from learn.microsoft.com or winget.' -ForegroundColor Yellow
                }
            }
            Write-Host "Installing Piper into $piper"
            $pip = Join-Path $piper 'Scripts\pip.exe'
            # each step checked by what it made (a command that isn't there leaves $LASTEXITCODE as it was)
            if (-not (Test-Path $pip)) { & $python -m venv $piper }
            # (all of it again: a Piper that's there but doesn't run is mended)
            if (Test-Path $pip) { & $pip install -q --disable-pip-version-check --force-reinstall "piper-tts==$PiperVersion" }
            $ok = Test-Path $piperExe
            if ($ok) { Write-Host 'Downloading the voices'; $ok = Get-Checked voice $voices }
            if ($ok) { $ok = Test-Piper $piperExe $voices }
            if ($ok -and (Invoke-Cli config set-piper $piperExe $voices) -eq 0) {
                $changed = $true
                Write-Host 'Voice-overs are set up: the announcers and their fixes are in guide-voices.yml beside config.yml.'
            } else {
                Write-Host 'Setting up voice-overs failed (see above); setup.cmd guide tries again.' -ForegroundColor Yellow
            }
        }
    }

    # Music
    if ($haveMusic) {
        Write-Host 'Music: the tracks are downloaded.'
        if ($config -notmatch '(?m)^  musicPath:') { if ((Invoke-Cli config set-guide-music $music) -eq 0) { $changed = $true } }
    } elseif (AskYes 'Download the Guide''s music (Kevin MacLeod''s smooth jazz, CC BY: 20 tracks, about 140 MB)?' $true) {
        Write-Host 'Downloading the music'
        if (-not (Get-Checked music $music)) {
            Write-Host "Some tracks couldn't be downloaded; setup.cmd guide tries again (the rest play meanwhile)." -ForegroundColor Yellow
        }
        $utf8 = New-Object Text.UTF8Encoding $false # no byte-order mark: the credit shows on screen as written
        foreach ($e in Get-GuideExtras music) {
            $title = [IO.Path]::GetFileNameWithoutExtension($e.Name)
            [IO.File]::WriteAllText((Join-Path $music "$title.txt"),
                "`"$title`" by Kevin MacLeod (incompetech.com), licensed under Creative Commons: By Attribution 4.0`n", $utf8)
        }
        if ((Invoke-Cli config set-guide-music $music) -eq 0) { $changed = $true }
    }

    # The server reads these settings at start
    if ($changed -and $Mode -eq 'ask') { Restart-OurService 'for these to take effect' }
}

# Recognizing actors, as setup.sh's faces step: OpenCV in a Python environment of its own (var\faces) and
# its two face models (var\face-models), about 120 MB. $Mode as Step-Guide's.
$OpenCVVersion = '5.1.0.95'

function Test-Faces($python, $models) {
    if (-not (Test-Path $python)) { return $false }
    # (single quotes only: Windows PowerShell drops double ones inside an argument)
    $check = "import sys, cv2; m = sys.argv[1]; cv2.FaceDetectorYN.create(m + '/yunet.onnx', '', (320, 320)); cv2.FaceRecognizerSF.create(m + '/sface.onnx', ''); print('ok')"
    $out = & $python -I -c $check $models 2>$null
    return (([string]($out | Select-Object -Last 1)).Trim() -eq 'ok')
}

function Step-Faces($Mode) {
    $venv = Join-Path $PSScriptRoot 'var\faces'
    $models = Join-Path $PSScriptRoot 'var\face-models'
    $exe = Join-Path $venv 'Scripts\python.exe'
    $have = (Test-GuideExtras face $models) -and (Test-Faces $exe $models)
    $config = ''
    if (Test-Path 'config.yml') { $config = Get-Content 'config.yml' -Raw }
    if ($Mode -eq 'check') {
        if ($have) { Write-Host "Recognizing actors: OpenCV and its face models are installed ($venv)." }
        else { Write-Host 'Recognizing actors: not set up (setup.cmd faces installs it, about 120 MB).' }
        if ($config -notmatch '(?m)^  facesCommand:') { Write-Host "config.yml has no media.facesCommand: the server doesn't recognize actors." }
        return
    }
    if (-not $config) { Write-Host "There's no config.yml yet: run setup.cmd first." -ForegroundColor Yellow; return }
    $changed = $false
    if ($have) {
        Write-Host 'Recognizing actors: OpenCV and its face models are installed.'
        if ($config -notmatch '(?m)^  facesCommand:') { if ((Invoke-Cli config set-faces $exe $models) -eq 0) { $changed = $true } }
    } elseif (AskYes "Set up recognizing actors, for who's in a scene of a movie or episode (about 120 MB; it stays off until a library's settings turn it on)?" $false) {
        $python = Find-Python
        if (-not $python -and (Get-Command winget -ErrorAction SilentlyContinue) -and
            (AskYes 'It needs Python 3: install Python 3.12 with winget?' $true)) {
            winget install --id Python.Python.3.12 -e --accept-source-agreements --accept-package-agreements | Out-Host
            $python = Find-Python
        }
        if (-not $python) {
            Write-Host 'It needs Python 3.9 or later (python.org, or: winget install Python.Python.3.12), then setup.cmd faces.' -ForegroundColor Yellow
        } else {
            Write-Host "Installing OpenCV into $venv"
            $pip = Join-Path $venv 'Scripts\pip.exe'
            if (-not (Test-Path $pip)) { & $python -m venv $venv }
            if (Test-Path $pip) { & $pip install -q --disable-pip-version-check "opencv-python-headless==$OpenCVVersion" }
            Write-Host 'Downloading the face models'
            if ((Get-Checked face $models) -and (Test-Faces $exe $models) -and (Invoke-Cli config set-faces $exe $models) -eq 0) {
                $changed = $true
                Write-Host "It's set up: turn on Recognize actors for a movie or TV library in Settings."
            } else {
                Write-Host 'Setting it up failed (see above); setup.cmd faces tries again.' -ForegroundColor Yellow
            }
        }
    }
    if ($changed -and $Mode -eq 'ask') { Restart-OurService 'for this to take effect' }
}

# Installs the latest release over this one, as setup.sh's upgrade: the program, the web UI and the
# scripts are replaced; config.yml, the data (var), ffmpeg and the service stay. The files replaced
# are kept in .previous (one upgrade back). A running service is restarted (asking first if someone
# is watching). $Mode: install, or check (only say whether there's a newer one).
$ReleaseRepo = if ($env:WEIRDSTREAMER_REPO) { $env:WEIRDSTREAMER_REPO } else { 'vargonsoft/WeirdStreamer' }

# The latest release's tag, from where GitHub's /releases/latest redirects (no API, no rate limit).
function Get-LatestTag {
    $r = Invoke-WebRequest -Uri "https://github.com/$ReleaseRepo/releases/latest" -Method Head -UseBasicParsing
    if ($r.BaseResponse.ResponseUri) { $url = $r.BaseResponse.ResponseUri.AbsoluteUri }        # Windows PowerShell
    else { $url = $r.BaseResponse.RequestMessage.RequestUri.AbsoluteUri }                       # PowerShell 7
    if ($url -match '/tag/([^/]+)$') { return $matches[1] }
    return $null
}

# Moves $new's files into $here, each file the old one replaced going to $previous: renames, which
# Windows allows for a running program (not for a folder holding one, so folders are gone into).
function Move-Release($new, $here, $previous) {
    New-Item -ItemType Directory -Force -Path $here | Out-Null
    foreach ($item in Get-ChildItem -LiteralPath $new -Force) {
        $dest = Join-Path $here $item.Name
        if ($item.PSIsContainer) {
            Move-Release $item.FullName $dest (Join-Path $previous $item.Name)
            continue
        }
        if (Test-Path -LiteralPath $dest) {
            New-Item -ItemType Directory -Force -Path $previous | Out-Null
            Move-Item -LiteralPath $dest -Destination (Join-Path $previous $item.Name) -Force
        }
        Move-Item -LiteralPath $item.FullName -Destination $dest
    }
}

function Step-Upgrade($Mode) {
    $current = ''
    if (Test-Path 'VERSION') { $current = ((Get-Content 'VERSION' -Raw) -split '\s+')[0] }
    try { $tag = Get-LatestTag } catch { $tag = $null }
    if (-not $tag) { Fail "Can't find the latest release at https://github.com/$ReleaseRepo/releases." }
    $latest = $tag -replace '^v', ''
    $shown = if ($current) { $current } else { 'an unknown version' }
    Write-Host "This is $shown; the latest release is $latest."
    $base = $current -replace '-dirty$', ''
    $have = $null; $want = $null
    [void][version]::TryParse($base, [ref]$have); [void][version]::TryParse($latest, [ref]$want)
    if ($have -and $want -and $have -ge $want) { Write-Host 'Nothing to upgrade.'; return }
    if ($Mode -eq 'check') { Write-Host 'setup.cmd upgrade installs it.'; return }
    if (-not (AskYes "Download and install $latest over this one?" $true)) { return }

    $name = "weirdstreamer-server-$latest-windows-amd64.zip"
    $work = Join-Path $PSScriptRoot '.upgrade' # here, so the files move into place by renaming
    Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $work
    New-Item -ItemType Directory -Force -Path $work | Out-Null
    Write-Host "== Downloading $name"
    $ProgressPreference = 'SilentlyContinue' # Invoke-WebRequest is many times slower drawing its bar
    try {
        Invoke-WebRequest -Uri "https://github.com/$ReleaseRepo/releases/download/$tag/$name" -OutFile (Join-Path $work $name) -UseBasicParsing
        Invoke-WebRequest -Uri "https://github.com/$ReleaseRepo/releases/download/$tag/SHA256SUMS" -OutFile (Join-Path $work 'SHA256SUMS') -UseBasicParsing
    } catch {
        Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $work
        Fail "The download failed: $($_.Exception.Message)"
    }
    $sum = Get-Content (Join-Path $work 'SHA256SUMS') | ForEach-Object { $f = $_ -split '\s+'; if ($f[1] -eq $name -or $f[1] -eq "*$name") { $f[0] } } | Select-Object -First 1
    if (-not $sum -or (Get-FileHash (Join-Path $work $name) -Algorithm SHA256).Hash -ne $sum.ToUpper()) {
        Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $work
        Fail "The download doesn't match the release's checksum: not installing it."
    }
    try { Expand-Archive -Path (Join-Path $work $name) -DestinationPath $work -Force } catch {
        Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $work
        Fail "Can't unpack the download."
    }
    $new = Get-ChildItem -Path $work -Directory -Filter 'weirdstreamer-*' | Select-Object -First 1
    if (-not $new -or -not (Test-Path (Join-Path $new.FullName 'bin\weird-streamer.exe'))) {
        Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $work
        Fail 'The download has no bin\weird-streamer.exe.'
    }

    # The databases and config first, in case the new version isn't wanted after all.
    Write-Host '== Backing up the databases'
    if ((Invoke-Cli backup now) -ne 0) { Write-Host 'No backup made; installing anyway.' -ForegroundColor Yellow }

    Write-Host "== Installing $latest"
    $previous = Join-Path $PSScriptRoot '.previous'
    Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $previous
    # The release's files, by their path in the package, and its folders (bin, web)
    $release = @{}
    Get-ChildItem -LiteralPath $new.FullName -Recurse -File -Force |
        ForEach-Object { $release[$_.FullName.Substring($new.FullName.Length + 1).ToLower()] = $true }
    $folders = @(Get-ChildItem -LiteralPath $new.FullName -Directory -Force | ForEach-Object { $_.Name })
    try {
        Move-Release $new.FullName $PSScriptRoot $previous
        # a file the old version had in those folders that the new one doesn't goes to .previous too
        foreach ($folder in $folders) {
            Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot $folder) -Recurse -File -Force | ForEach-Object {
                $rel = $_.FullName.Substring($PSScriptRoot.Length + 1)
                if ($release.ContainsKey($rel.ToLower())) { return }
                $to = Join-Path $previous $rel
                New-Item -ItemType Directory -Force -Path (Split-Path $to) | Out-Null
                Move-Item -LiteralPath $_.FullName -Destination $to -Force
            }
        }
    } catch {
        Fail "Installing stopped partway: $($_.Exception.Message). What was replaced is in .previous."
    }
    Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $work
    Write-Host "Installed $latest (what it replaced is in .previous). What's new: https://github.com/$ReleaseRepo/releases/tag/$tag"
    Restart-OurService "to run $latest"
}

# Puts a backup back (wscli backup restore), with the server stopped: a running service of this folder
# is stopped first and started again after, which needs an administrator PowerShell.
function Step-Restore($file, $withConfig) {
    if (-not $file) {
        $list = & (Join-Path $PSScriptRoot 'bin\wscli.exe') backup list 2>&1
        $list | ForEach-Object { Write-Host $_ }
        $names = @($list | ForEach-Object { if ("$_" -match '^\s+(weirdstreamer-backup-\S+)') { $matches[1] } })
        if ($names.Count -eq 0) { exit 1 }
        for ($i = 0; $i -lt $names.Count; $i++) { Write-Host "  $($i + 1): $($names[$i])" }
        $pick = Ask 'Which one (1 is the newest)?' '1'
        $n = 0
        if (-not [int]::TryParse($pick, [ref]$n) -or $n -lt 1 -or $n -gt $names.Count) { Fail "No backup $pick." }
        $file = $names[$n - 1]
    }
    $what = $file
    if ($withConfig) { $what += ' (with its config.yml)' }
    if (-not (AskYes "Put $what back? The databases now are kept aside." $false)) { return }
    $svc = Get-OurService
    $wasRunning = $svc -and $svc.State -eq 'Running'
    if ($wasRunning) {
        if (-not (Test-Elevated)) {
            Fail 'The service is running the server, and stopping it needs an administrator PowerShell: run setup.cmd restore from one.'
        }
        if (-not (AskYes 'The service runs the server: stop it for the restore, and start it again after?' $true)) { return }
        Stop-Service -Name WeirdStreamer
    }
    $cliArgs = @('backup', 'restore', $file)
    if ($withConfig) { $cliArgs += '--with-config' }
    $status = Invoke-Cli @cliArgs
    if ($wasRunning) {
        Write-Host '== Starting the server again'
        Start-Service -Name WeirdStreamer
    }
    if ($status -ne 0) { exit $status }
}

function Show-Help {
    Write-Host 'Weird Streamer setup (Windows). Run it from this folder: setup.cmd, or'
    Write-Host '  powershell -ExecutionPolicy Bypass -File setup.ps1'
    Write-Host ''
    Write-Host 'With no argument it checks for ffmpeg, writes config.yml (asks for the name, port and'
    Write-Host 'HTTPS, making a self-signed certificate if asked), can create the admin user, can install'
    Write-Host 'the server as a Windows service that starts at boot, and prints the address to open.'
    Write-Host ''
    Write-Host 'Subcommands:'
    Write-Host '  service           install the Windows service only (an administrator PowerShell)'
    Write-Host '  remove-service    stop and remove the service'
    Write-Host '  guide [-Check]    set up the Guide''s voice-overs (Piper and two voices) and music'
    Write-Host '  faces [-Check]    set up recognizing actors in a scene (OpenCV and its face models)'
    Write-Host '  upgrade [-Check]  install the latest release over this one (-Check: only say whether there''s one)'
    Write-Host '  restore [<file>] [-WithConfig]'
    Write-Host '                    put a backup back (asks which one without <file>)'
    Write-Host '  help              this text'
}

switch ($Command) {
    '' {
        Step-FFmpeg
        Step-Config
        Step-Admin
        Write-Host '== The Guide''s voice-overs and music (optional)'
        Step-Guide flow
        Step-Faces flow
        $service = Step-Service
        $startNow = $false
        if (-not $service) {
            $startNow = AskYes 'Start the server now, in this window?' $true
        }
        Step-Address
        if ($startNow) {
            Write-Host ''
            & .\bin\weird-streamer.exe
        } elseif (-not $service) {
            Write-Host 'Start it with .\bin\weird-streamer.exe (from this folder). setup.cmd service sets it up to start at boot.'
        }
    }
    'service' {
        [void](Step-Service)
    }
    'guide' {
        if ($Check) { Step-Guide check } else { Step-Guide ask }
    }
    'faces' {
        if ($Check) { Step-Faces check } else { Step-Faces ask }
    }
    'upgrade' {
        if ($Check) { Step-Upgrade check } else { Step-Upgrade install }
    }
    'restore' {
        Step-Restore $File $WithConfig
    }
    'remove-service' {
        [void](Invoke-Cli service remove)
    }
    'help' {
        Show-Help
    }
    default {
        Write-Host "Unknown subcommand: $Command"
        Show-Help
        exit 2
    }
}
