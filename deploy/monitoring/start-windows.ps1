param(
    [string]$BrokerIp='',
    [string]$ConsumerGroupPattern='',
    [string]$PrometheusExe='',
    [switch]$Download,
    [switch]$CheckOnly
)
$ErrorActionPreference='Stop'
$ProjectRoot=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$DeployRoot=Join-Path $ProjectRoot '.work/monitoring'
$BrokerIpFile=Join-Path $DeployRoot 'broker-ip.txt'
if ([string]::IsNullOrWhiteSpace($BrokerIp)) {
    if (-not [string]::IsNullOrWhiteSpace($env:XYQG_MIDDLEWARE_HOST)) { $BrokerIp=$env:XYQG_MIDDLEWARE_HOST }
    elseif (Test-Path -LiteralPath $BrokerIpFile) { $BrokerIp=[IO.File]::ReadAllText($BrokerIpFile).Trim() }
    else { $BrokerIp='127.0.0.1' }
}
if ($BrokerIp -notmatch '^[0-9]{1,3}(\.[0-9]{1,3}){3}$') { throw 'BrokerIp must be an IPv4 address.' }
New-Item -ItemType Directory -Path $DeployRoot -Force | Out-Null
[IO.File]::WriteAllText($BrokerIpFile,$BrokerIp+"`n",[Text.Encoding]::ASCII)
$TokenFile=Join-Path $DeployRoot 'metrics.token'
if (-not (Test-Path -LiteralPath $TokenFile)) {
    $Bytes=New-Object byte[] 32
    $Generator=[Security.Cryptography.RandomNumberGenerator]::Create()
    try { $Generator.GetBytes($Bytes) } finally { $Generator.Dispose() }
    [IO.File]::WriteAllText($TokenFile,([BitConverter]::ToString($Bytes).Replace('-','').ToLowerInvariant()),[Text.UTF8Encoding]::new($false))
}
$Token=[IO.File]::ReadAllText($TokenFile).Trim()
if ($Token -notmatch '^[a-f0-9]{64}$') { throw 'Existing metrics token has an unexpected format; keep it and inspect before continuing.' }
[IO.File]::WriteAllText((Join-Path $DeployRoot 'metrics.properties'),"xyqg.monitoring.token=$Token`n",[Text.UTF8Encoding]::new($false))
$ConsumerGroupFile=Join-Path $DeployRoot 'consumer-group-pattern.txt'
if ([string]::IsNullOrWhiteSpace($ConsumerGroupPattern)) {
    if (Test-Path -LiteralPath $ConsumerGroupFile) { $ConsumerGroupPattern=[IO.File]::ReadAllText($ConsumerGroupFile).Trim() }
    else { $ConsumerGroupPattern='xyqg-core-.*' }
}
if ($ConsumerGroupPattern -notmatch '^[A-Za-z0-9_.|*+-]{1,160}$') { throw 'ConsumerGroupPattern contains unsupported characters.' }
$Rules=[IO.File]::ReadAllText((Join-Path $PSScriptRoot 'alerts.yml'))
$Rules=$Rules.Replace('consumer_group=~"xyqg-core-.*"',('consumer_group=~"'+$ConsumerGroupPattern+'"'))
[IO.File]::WriteAllText((Join-Path $DeployRoot 'alerts.yml'),$Rules.Replace("`r`n","`n"),[Text.UTF8Encoding]::new($false))
[IO.File]::WriteAllText($ConsumerGroupFile,$ConsumerGroupPattern+"`n",[Text.Encoding]::ASCII)
$Yaml=@"
global:
  scrape_interval: 15s
  evaluation_interval: 15s
rule_files:
  - alerts.yml
scrape_configs:
  - job_name: xyqg-core
    metrics_path: /actuator/prometheus
    authorization:
      credentials_file: metrics.token
    static_configs:
      - targets: ['127.0.0.1:8085']
  - job_name: xyqg-rocketmq
    static_configs:
      - targets: ['${BrokerIp}:5557']
"@
[IO.File]::WriteAllText((Join-Path $DeployRoot 'prometheus.yml'),($Yaml.Replace("`r`n","`n")+"`n"),[Text.UTF8Encoding]::new($false))
if ($Download) {
    $Release=Invoke-RestMethod -Uri 'https://api.github.com/repos/prometheus/prometheus/releases/latest' -Headers @{ 'User-Agent'='xyqg-monitoring-setup' }
    if ($Release.prerelease -or $Release.tag_name -notmatch '^v[0-9]+\.[0-9]+\.[0-9]+$') { throw 'Unexpected Prometheus stable release metadata.' }
    $Asset=@($Release.assets | Where-Object name -Like '*windows-amd64.zip')
    $Sums=@($Release.assets | Where-Object name -EQ 'sha256sums.txt')
    if ($Asset.Count -ne 1 -or $Sums.Count -ne 1) { throw 'Official release assets are incomplete.' }
    foreach ($Url in @($Asset[0].browser_download_url,$Sums[0].browser_download_url)) {
        if ($Url -notlike 'https://github.com/prometheus/prometheus/releases/download/*') { throw 'Unexpected release download origin.' }
    }
    $Zip=Join-Path $DeployRoot $Asset[0].name
    Invoke-WebRequest -Uri $Sums[0].browser_download_url -OutFile (Join-Path $DeployRoot 'sha256sums.txt')
    $Lines=[IO.File]::ReadAllLines((Join-Path $DeployRoot 'sha256sums.txt'))
    $Line=@($Lines | Where-Object { $_ -match ('^[a-f0-9]{64}\s+\*?'+[regex]::Escape($Asset[0].name)+'$') })
    if ($Line.Count -ne 1) { throw 'Missing official SHA-256 for the Windows archive.' }
    $Expected=($Line[0] -split '\s+')[0]
    if (-not (Test-Path -LiteralPath $Zip) -or (Get-FileHash -LiteralPath $Zip -Algorithm SHA256).Hash -ne $Expected) { Invoke-WebRequest -Uri $Asset[0].browser_download_url -OutFile $Zip }
    if ((Get-FileHash -LiteralPath $Zip -Algorithm SHA256).Hash -ne $Expected) { throw 'Prometheus archive checksum mismatch.' }
    $Tools=Join-Path $DeployRoot ('tools/'+$Release.tag_name)
    Expand-Archive -LiteralPath $Zip -DestinationPath $Tools -Force
    $Binary=@(Get-ChildItem -LiteralPath $Tools -Filter prometheus.exe -Recurse)
    if ($Binary.Count -ne 1) { throw 'Prometheus executable missing from the verified archive.' }
    $PrometheusExe=$Binary[0].FullName
    [IO.File]::WriteAllText((Join-Path $DeployRoot 'prometheus-exe.txt'),$PrometheusExe,[Text.UTF8Encoding]::new($false))
}
if (-not $PrometheusExe -and (Test-Path -LiteralPath (Join-Path $DeployRoot 'prometheus-exe.txt'))) { $PrometheusExe=[IO.File]::ReadAllText((Join-Path $DeployRoot 'prometheus-exe.txt')).Trim() }
if (-not $PrometheusExe -or -not (Test-Path -LiteralPath $PrometheusExe)) { throw 'Specify -PrometheusExe or use -Download for the initial verified download.' }
$Promtool=Join-Path (Split-Path -Parent $PrometheusExe) 'promtool.exe'
Push-Location -LiteralPath $DeployRoot
try {
    & $Promtool check config 'prometheus.yml'
    if ($LASTEXITCODE -ne 0) { throw 'Prometheus configuration validation failed.' }
    if ($CheckOnly) { return }
    if (Test-NetConnection -ComputerName 127.0.0.1 -Port 9090 -InformationLevel Quiet -WarningAction SilentlyContinue) { throw 'Port 9090 is already in use; inspect the existing service.' }
    $Process=Start-Process -FilePath $PrometheusExe -ArgumentList '--config.file=prometheus.yml','--storage.tsdb.path=data','--storage.tsdb.retention.time=2d','--storage.tsdb.retention.size=256MB','--web.listen-address=127.0.0.1:9090' -WorkingDirectory $DeployRoot -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $DeployRoot 'prometheus.stdout.log') -RedirectStandardError (Join-Path $DeployRoot 'prometheus.stderr.log')
    [IO.File]::WriteAllText((Join-Path $DeployRoot 'prometheus.pid'),$Process.Id.ToString())
    Write-Output 'Prometheus started at http://127.0.0.1:9090. Restart IDEA once to load the prepared scrape credential.'
} finally { Pop-Location }
