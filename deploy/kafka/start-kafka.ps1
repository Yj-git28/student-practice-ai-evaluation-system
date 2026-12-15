# Kafka 单机（KRaft）启动脚本 —— Windows
# 用法：右键"使用 PowerShell 运行"，或在终端执行
#   powershell -ExecutionPolicy Bypass -File deploy\kafka\start-kafka.ps1
# KAFKA_HOME 可用环境变量覆盖，默认是本文档编写时的安装路径。

$ErrorActionPreference = 'Stop'

$KafkaHome = if ($env:KAFKA_HOME) { $env:KAFKA_HOME } else { 'D:\Group10SE\kafka_2.13-4.4.0' }

if (-not (Test-Path (Join-Path $KafkaHome 'bin\windows\kafka-server-start.bat'))) {
    Write-Error "找不到 Kafka：$KafkaHome，请先解压 Kafka 4.x 并设置环境变量 KAFKA_HOME"
    exit 1
}

# 单机开发用 512MB 堆足够，默认 1G 会让笔记本很卡
$env:KAFKA_HEAP_OPTS = if ($env:KAFKA_HEAP_OPTS) { $env:KAFKA_HEAP_OPTS } else { '-Xmx512M -Xms512M' }

$dataDir = Join-Path $KafkaHome 'data'
$serverConfig = Join-Path $KafkaHome 'config\server.properties'

# 配置里已经写了 log.dirs 就沿用（例如改成 D:/Group10SE/kafka-data），否则指向安装目录下的 data，
# 避免默认的 /tmp 在 Windows 上落到 C 盘
$logDirsLine = Select-String -Path $serverConfig -Pattern '^log\.dirs=(.+)' | Select-Object -First 1
if ($logDirsLine) {
    $dataDir = ($logDirsLine.Matches[0].Groups[1].Value -split ',')[0].Trim()
} else {
    Add-Content -Path $serverConfig -Value "log.dirs=$($dataDir -replace '\\', '/')"
}

# 首次运行（log.dirs 目录不存在）才需要格式化存储，格式化过的目录重复执行会报错
if (-not (Test-Path $dataDir)) {
    Write-Host "首次启动，正在格式化 KRaft 存储：$dataDir" -ForegroundColor Cyan
    $clusterId = & (Join-Path $KafkaHome 'bin\windows\kafka-storage.bat') random-uuid
    & (Join-Path $KafkaHome 'bin\windows\kafka-storage.bat') format -t $clusterId -c $serverConfig --standalone
    Write-Host "集群 ID：$clusterId" -ForegroundColor Green
}

Write-Host "启动 Kafka broker（$KafkaHome）..." -ForegroundColor Cyan
Write-Host '窗口保持打开状态即为运行中，关闭窗口或 Ctrl+C 停止。' -ForegroundColor DarkGray
& (Join-Path $KafkaHome 'bin\windows\kafka-server-start.bat') $serverConfig