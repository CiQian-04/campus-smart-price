param(
  [ValidateSet('all','pricing','backend','frontend')][string]$Service = 'all',
  [ValidateSet('docker','local')][string]$Database = 'docker',
  [string]$DbUrl,
  [string]$DbUser,
  [string]$DbPassword
)

$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$BackendJar = Join-Path $Root 'backend\target\campus-trade-1.0.0.jar'

function Require-Command([string]$Name, [string]$Hint) {
  if (-not (Get-Command $Name -ErrorAction SilentlyContinue)) { throw "$Name 未安装或未加入 PATH。$Hint" }
}

function Find-Maven {
  $command = Get-Command mvn.cmd -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
  if ($command) { return $command.Source }
  if ($env:MAVEN_HOME) {
    $candidate = Join-Path $env:MAVEN_HOME 'bin\mvn.cmd'
    if (Test-Path -LiteralPath $candidate -PathType Leaf) { return $candidate }
  }
}

function Require-BackendLauncher {
  Require-Command 'java' '请安装 JDK 17 并加入 PATH。'
  if (-not (Find-Maven) -and -not (Test-Path -LiteralPath $BackendJar -PathType Leaf)) {
    throw '找不到后端 JAR 和 Maven。请将 Maven 的 bin 加入 PATH，或将 MAVEN_HOME 指向 Maven 安装目录。'
  }
}

function Start-Window([string]$Name, [string[]]$Arguments) {
  $scriptPath = Join-Path $Root 'start-dev.ps1'
  $childArgs = @('-NoExit','-ExecutionPolicy','Bypass','-File',"`"$scriptPath`"",'-Service',$Name) + $Arguments
  Start-Process -FilePath 'powershell.exe' -ArgumentList $childArgs -WorkingDirectory $Root
}

function Test-CampusService([string]$Name) {
  try {
    switch ($Name) {
      'pricing' {
        $health = Invoke-RestMethod 'http://127.0.0.1:8001/health' -TimeoutSec 3
        return $health.status -eq 'ok' -and $health.featureVersion -like 'campus-*'
      }
      'backend' {
        $health = Invoke-RestMethod 'http://127.0.0.1:8080/api/v1/health/ready' -TimeoutSec 3
        return $health.success -and $health.data.status -eq 'ready'
      }
      'frontend' {
        $page = Invoke-WebRequest 'http://127.0.0.1:5173/' -UseBasicParsing -TimeoutSec 3
        return $page.Content -match '/src/main.js' -and $page.Content -match 'favicon.png'
      }
    }
  } catch { return $false }
}

if ($Service -eq 'all') {
  Set-Location $Root
  $ports = @{ pricing=8001; backend=8080; frontend=5173 }
  $running = @{}
  $listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
  foreach ($name in $ports.Keys) {
    $port = $ports[$name]
    $running[$name] = ($listeners.Port -contains $port) -and (Test-CampusService $name)
    if ($running[$name]) {
      Write-Host "$name 已在端口 $port 运行，复用当前服务。" -ForegroundColor Green
    } elseif ($listeners.Port -contains $port) {
      throw "端口 $port 已被占用，但 $name 尚未就绪。请检查对应服务窗口或稍后重试。"
    }
  }
  if (-not $running.frontend) { Require-Command 'npm' '请安装 Node.js 20 或更高版本。' }
  if (-not $running.backend) {
    Require-Command 'docker' '请先安装并启动 Docker Desktop。'
    Require-BackendLauncher
  }
}

function Initialize-CampusDatabase {
  Write-Host '选择数据库：' -ForegroundColor Cyan
  Write-Host '  1. Docker Compose MySQL（默认）'
  Write-Host '  2. 小皮面板 MySQL（需已启动并已导入项目表结构）'
  $choice = Read-Host '请输入 1 或 2'
  if ($choice -eq '2') {
    $hostName = Read-Host '数据库主机（本机请填 127.0.0.1）'
    $port = Read-Host '数据库端口（常见为 3306）'
    $databaseName = Read-Host '数据库名（默认 campus_trade）'
    if (-not $databaseName) { $databaseName='campus_trade' }
    $DbUser = Read-Host '数据库用户名'
    $securePassword = Read-Host '数据库密码' -AsSecureString
    $DbPassword = [System.Net.NetworkCredential]::new('', $securePassword).Password
    $DbUrl = "jdbc:mysql://${hostName}:${port}/${databaseName}?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false"
    docker compose up -d --wait redis | Out-Host
    if ($LASTEXITCODE -ne 0) { throw 'Redis 启动失败。' }
    return @{Mode='local'; Url=$DbUrl; User=$DbUser; Password=$DbPassword}
  } else {
    docker compose up -d --wait mysql redis | Out-Host
    if ($LASTEXITCODE -ne 0) { throw 'Docker MySQL/Redis 启动失败。' }
    return @{Mode='docker'}
  }
}

if ($Service -eq 'all') {
  $py = Join-Path $Root 'pricing-service\.venv\Scripts\python.exe'
  if (-not $running.pricing -and -not (Test-Path $py)) {
    Require-Command 'py' '请安装 Python 3.12。'
    Push-Location (Join-Path $Root 'pricing-service')
    try { py -3.12 -m venv .venv; if ($LASTEXITCODE -ne 0) { throw 'Python 3.12 虚拟环境创建失败。' }; .\.venv\Scripts\python.exe -m pip install -r requirements.txt; if ($LASTEXITCODE -ne 0) { throw '定价服务依赖安装失败。' } }
    finally { Pop-Location }
  }
  if (-not $running.frontend -and -not (Test-Path (Join-Path $Root 'frontend\node_modules'))) {
    Push-Location (Join-Path $Root 'frontend')
    try { npm ci; if ($LASTEXITCODE -ne 0) { throw '前端依赖安装失败。' } }
    finally { Pop-Location }
  }
  if (-not $running.backend) { $config = Initialize-CampusDatabase }
  if (-not $running.pricing) { Start-Window 'pricing' @() }
  if ($running.backend) {
    Write-Host '沿用当前后端的数据库连接。'
  } elseif ($config.Mode -eq 'local') {
    $previousDbUrl = $env:DB_URL
    $previousDbUser = $env:DB_USER
    $previousDbPassword = $env:DB_PASSWORD
    try {
      $env:DB_URL = $config.Url
      $env:DB_USER = $config.User
      $env:DB_PASSWORD = $config.Password
      Start-Window 'backend' @('-Database','local')
    } finally {
      $env:DB_URL = $previousDbUrl
      $env:DB_USER = $previousDbUser
      $env:DB_PASSWORD = $previousDbPassword
    }
  } else {
    Start-Window 'backend' @('-Database','docker')
  }
  if (-not $running.frontend) { Start-Window 'frontend' @() }
  Write-Host ''
  Write-Host '已运行的服务会继续使用原进程。' -ForegroundColor Green
  Write-Host '普通页面： http://localhost:5173/'
  Write-Host '管理后台： http://localhost:5173/admin'
  Write-Host '后端健康： http://localhost:8080/api/v1/health/ready'
  Write-Host '关闭各服务对应的 PowerShell 窗口即可停止服务。'
  exit 0
}

switch ($Service) {
  'pricing' {
    $python = Join-Path $Root 'pricing-service\.venv\Scripts\python.exe'
    if (-not (Test-Path $python)) { throw '找不到 pricing-service\.venv，请从根目录重新运行启动脚本。' }
    Set-Location (Join-Path $Root 'pricing-service')
    if (!$env:PRICING_MODEL_DIR -and !$env:PRICING_ALLOW_DEMO_MODEL -and
        (Test-Path 'models\demo\.enabled') -and (Test-Path 'models\demo\demo.json')) {
      $env:PRICING_MODEL_DIR='models/demo'
      $env:PRICING_ALLOW_DEMO_MODEL='1'
      Write-Host '正在使用本机模拟成交训练的演示模型。' -ForegroundColor Yellow
    }
    & $python -m uvicorn app.main:app --host 127.0.0.1 --port 8001
  }
  'backend' {
    Require-BackendLauncher
    if ($Database -eq 'local') {
      if ($PSBoundParameters.ContainsKey('DbUrl')) { $env:DB_URL = $DbUrl }
      if ($PSBoundParameters.ContainsKey('DbUser')) { $env:DB_USER = $DbUser }
      if ($PSBoundParameters.ContainsKey('DbPassword')) { $env:DB_PASSWORD = $DbPassword }
    } else {
      $env:DB_URL='jdbc:mysql://localhost:3306/campus_trade?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai'
      $env:DB_USER='campus'; $env:DB_PASSWORD='campus_dev'
    }
    $env:REDIS_HOST='localhost'; $env:REDIS_PORT='6379'; $env:PRICING_URL='http://localhost:8001'
    Set-Location $Root
    $maven = Find-Maven
    if ($maven) {
      & $maven -f backend/pom.xml spring-boot:run
    } else {
      Write-Host '未找到 Maven，使用已有的后端 JAR 启动。后端源码有改动时请重新构建 JAR。' -ForegroundColor Cyan
      & java -jar $BackendJar
    }
    if ($LASTEXITCODE -ne 0) { throw "后端进程退出，退出码 $LASTEXITCODE。" }
  }
  'frontend' {
    Set-Location (Join-Path $Root 'frontend')
    npm run dev -- --host 127.0.0.1 --strictPort
  }
}
