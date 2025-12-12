param(
    [string]$WarName = "Sam.war"
)

$ErrorActionPreference = 'Stop'

$scriptRoot = Split-Path -Path $MyInvocation.MyCommand.Definition -Parent
$jettyRoot = Join-Path $scriptRoot 'downloads\jetty\jetty\jetty-distribution-9.4.54.v20240208'
$webappsDir = Join-Path $jettyRoot 'webapps'
$targetWar = Join-Path $webappsDir 'SaM.war'

Push-Location $scriptRoot
try {
    Write-Host 'Building SaM WAR...'
    & .\build-war.ps1 -WarPath $WarName

    $builtWar = Join-Path $scriptRoot $WarName
    if (-not (Test-Path $builtWar)) {
        throw "Expected WAR not found at $builtWar"
    }

    if (-not (Test-Path $webappsDir)) {
        throw "Jetty webapps directory not found at $webappsDir"
    }

    Write-Host "Copying $builtWar to $targetWar ..."
    Copy-Item -LiteralPath $builtWar -Destination $targetWar -Force

    Write-Host 'Starting Jetty (Ctrl+C to stop)...'
    Push-Location $jettyRoot
    try {
        & java -jar .\start.jar
    }
    finally {
        Pop-Location
    }
}
finally {
    Pop-Location
}
