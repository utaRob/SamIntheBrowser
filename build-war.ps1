param(
    [string]$WarPath = "Sam.war"
)

$ErrorActionPreference = 'Stop'

$scriptRoot = Split-Path -Path $MyInvocation.MyCommand.Definition -Parent
Push-Location $scriptRoot
try {
    if (-not (Test-Path 'sources.txt')) {
        throw "sources.txt not found at $scriptRoot"
    }

    Get-Command javac -ErrorAction Stop | Out-Null
    Get-Command jar -ErrorAction Stop | Out-Null

    $buildRoot = Join-Path $scriptRoot 'build'
    $classesDir = Join-Path $buildRoot 'classes'
    $stagingDir = Join-Path $buildRoot 'SaM-war'
    $stagingClasses = Join-Path $stagingDir 'WEB-INF/classes'

    Remove-Item $classesDir -Recurse -Force -ErrorAction Ignore
    Remove-Item $stagingDir -Recurse -Force -ErrorAction Ignore

    New-Item -ItemType Directory -Path $classesDir -Force | Out-Null
    New-Item -ItemType Directory -Path $stagingClasses -Force | Out-Null

    Write-Host 'Compiling Java sources...'
    $sources = Get-Content -Path 'sources.txt'
    if (-not $sources) {
        throw 'sources.txt is empty.'
    }

    $classpath = '.;lib/*'
    $javacArgs = @('-cp', $classpath, '-d', $classesDir) + $sources
    & javac @javacArgs

    Write-Host 'Copying compiled classes into staging area...'
    $compiledRoot = Join-Path $classesDir 'edu'
    if (-not (Test-Path $compiledRoot)) {
        throw "Expected compiled classes under $compiledRoot"
    }
    Copy-Item -Path $compiledRoot -Destination $stagingClasses -Recurse -Force

    Write-Host 'Copying static web assets...'
    Copy-Item -Path 'web\*' -Destination $stagingDir -Recurse -Force

    $cacheBustToken = Get-Date -Format 'yyyyMMddHHmmss'
    $indexPath = Join-Path $stagingDir 'index.html'
    if (Test-Path $indexPath) {
        Write-Host "Applying cache-busting token $cacheBustToken to index.html references..."
        $indexContent = Get-Content -Path $indexPath -Raw
        $stylePattern = 'href="style\.css(?:\?[^\"]*)?"'
        $scriptPattern = 'src="app\.js(?:\?[^\"]*)?"'
        $styleReplacement = ('href="style.css?v={0}"' -f $cacheBustToken)
        $scriptReplacement = ('src="app.js?v={0}"' -f $cacheBustToken)
        $indexContent = $indexContent -replace $stylePattern, $styleReplacement
        $indexContent = $indexContent -replace $scriptPattern, $scriptReplacement
        Set-Content -Path $indexPath -Value $indexContent -Encoding UTF8
    }

    Write-Host 'Generating web.xml...'
    $webXml = @'
<?xml version="1.0" encoding="UTF-8"?>
<web-app xmlns="http://xmlns.jcp.org/xml/ns/javaee"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://xmlns.jcp.org/xml/ns/javaee
                             http://xmlns.jcp.org/xml/ns/javaee/web-app_3_1.xsd"
         version="3.1">
  <display-name>SaM</display-name>
  <servlet>
    <servlet-name>SamApiServlet</servlet-name>
    <servlet-class>edu.cornell.cs.sam.web.SamApiServlet</servlet-class>
  </servlet>
  <servlet-mapping>
    <servlet-name>SamApiServlet</servlet-name>
    <url-pattern>/api/*</url-pattern>
  </servlet-mapping>
    <filter>
        <filter-name>NoCacheFilter</filter-name>
        <filter-class>edu.cornell.cs.sam.web.NoCacheFilter</filter-class>
    </filter>
    <filter-mapping>
        <filter-name>NoCacheFilter</filter-name>
        <url-pattern>*.html</url-pattern>
    </filter-mapping>
</web-app>
'@
    Set-Content -Path (Join-Path $stagingDir 'WEB-INF/web.xml') -Value $webXml -Encoding UTF8

    Write-Host "Packaging $WarPath ..."
    if (Test-Path $WarPath) {
        Remove-Item $WarPath -Force
    }

    & jar @('cvf', $WarPath, '-C', $stagingDir, '.')
    Write-Host "WAR created at $(Join-Path $scriptRoot $WarPath)"
}
finally {
    Pop-Location
}
