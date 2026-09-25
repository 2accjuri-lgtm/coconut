# Liest die laufende Windows-Medien-Sitzung und schreibt bei jeder Aenderung eine JSON-Zeile.
# Wird vom Modul "spotify-hud" gestartet; ohne laufende Wiedergabe kommt {"playing":false}.
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.Encoding]::UTF8

Add-Type -AssemblyName System.Runtime.WindowsRuntime
[Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager, Windows.Media, ContentType = WindowsRuntime] | Out-Null

$filter = if ($args.Count -gt 0) { $args[0] } else { '' }

# WinRT gibt IAsyncOperation zurueck - ueber AsTask wird daraus etwas Wartbares.
$asTask = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]

function Await($op, $type) {
    $task = $asTask.MakeGenericMethod($type).Invoke($null, @($op))
    if (-not $task.Wait(4000)) { throw 'timeout' }
    $task.Result
}

# Ohne Flush sammelt PowerShell die Zeilen, bis 4 KB voll sind - das waere eine Minute Stille.
function Send($line) {
    [Console]::Out.WriteLine($line)
    [Console]::Out.Flush()
}

function Esc($s) {
    if ($null -eq $s) { return '' }
    $s.Replace('\', '\').Replace('"', '\"').Replace("`r", '').Replace("`n", ' ').Replace("`t", ' ')
}

$mgr = Await ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager]::RequestAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager])
$last = '<init>'
$idle = 0

while ($true) {
    try {
        $session = $null

        if ($filter) {
            foreach ($s in $mgr.GetSessions()) {
                if ($s.SourceAppUserModelId -like "*$filter*") { $session = $s; break }
            }
        }

        # Kein Treffer heisst nicht, dass nichts laeuft - dann zaehlt, was gerade spielt
        if ($null -eq $session) { $session = $mgr.GetCurrentSession() }

        if ($null -eq $session) {
            if ($last -ne '<none>') { $last = '<none>'; Send '{"playing":false,"title":"","artist":"","position":0,"length":0,"shuffle":false,"repeat":false}' }
            Start-Sleep -Milliseconds 700
            continue
        }

        $props = Await ($session.TryGetMediaPropertiesAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties])
        $info = $session.GetPlaybackInfo()
        $time = $session.GetTimelineProperties()

        $playing = $info.PlaybackStatus -eq [Windows.Media.Control.GlobalSystemMediaTransportControlsSessionPlaybackStatus]::Playing
        $shuffle = if ($info.IsShuffleActive) { 'true' } else { 'false' }
        $repeat = if ($null -ne $info.AutoRepeatMode -and $info.AutoRepeatMode -ne [Windows.Media.MediaPlaybackAutoRepeatMode]::None) { 'true' } else { 'false' }

        # Die Position laeuft im Spiel selbst weiter - hier zaehlt nur, was sich wirklich aendert.
        $key = "$($props.Title)|$($props.Artist)|$playing|$shuffle|$repeat|$([int]$time.EndTime.TotalSeconds)"
        $idle++

        if ($key -eq $last -and $idle -lt 6) { Start-Sleep -Milliseconds 500; continue }
        $last = $key
        $idle = 0

        Send ('{"playing":' + $playing.ToString().ToLower() +
            ',"title":"' + (Esc $props.Title) + '","artist":"' + (Esc $props.Artist) +
            '","position":' + [int]$time.Position.TotalSeconds +
            ',"length":' + [int]$time.EndTime.TotalSeconds +
            ',"shuffle":' + $shuffle + ',"repeat":' + $repeat + '}')
    } catch {
        Start-Sleep -Milliseconds 1500
    }

    Start-Sleep -Milliseconds 500
}
