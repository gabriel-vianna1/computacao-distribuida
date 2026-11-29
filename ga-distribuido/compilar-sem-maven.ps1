# Compila o projeto SEM Maven, usando o protoc e os jars que ja estao no .m2.
# So e preciso rodar uma vez (ou quando o codigo mudar). Depois use demo-berlin.ps1.
# Pre-requisitos ja presentes nesta maquina:
#   - Java (javac/java) no PATH
#   - As dependencias baixadas em %USERPROFILE%\.m2\repository
#   - Os binarios do protoc em target\protoc-plugins\ (vem de uma build anterior)

$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

$m2 = "$env:USERPROFILE\.m2\repository"

# Compilamos para build\classes (e NAO para target\classes), porque o build
# automatico do IDE sobrescreve target\classes sem as classes geradas do gRPC.
$outDir = "build\classes"

# 1) Monta o classpath com os jars de runtime do .m2 e salva em cp.txt.
$jars = (Get-ChildItem $m2 -Recurse -Filter *.jar | Where-Object {
    $_.FullName -match "\\(grpc-|guava\\guava|failureaccess|listenablefuture|error_prone|j2objc|android\\annotations|common-protos|protobuf-java|perfmark|gson|logback|slf4j-api\\2\.0|javax\.annotation-api|jsr250|animal-sniffer)"
}).FullName
$cp = ($jars + $outDir) -join ';'
$cp | Out-File -FilePath cp.txt -Encoding ascii -NoNewline
Write-Host "classpath com $($jars.Count) jars salvo em cp.txt" -ForegroundColor Cyan

# 2) Gera as classes Java a partir do node.proto (gRPC + protobuf).
$protoc     = "target\protoc-plugins\protoc-4.36.2-windows-x86_64.exe"
$grpcPlugin = "target\protoc-plugins\protoc-gen-grpc-java-1.85.1-windows-x86_64.exe"
Remove-Item -Recurse -Force target\gen -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path target\gen | Out-Null
& $protoc --proto_path=src/main/proto --java_out=target/gen --grpc-java_out=target/gen `
          --plugin=protoc-gen-grpc-java=$grpcPlugin src/main/proto/node.proto
Write-Host "fontes gRPC/protobuf gerados em target\gen" -ForegroundColor Cyan

# 3) Compila fontes gerados + aplicacao em target\classes.
#    O argfile usa barras normais para o javac nao tratar \ como escape.
$files = @()
$files += Get-ChildItem target\gen     -Recurse -Filter *.java | Select-Object -ExpandProperty FullName
$files += Get-ChildItem src\main\java  -Recurse -Filter *.java | Select-Object -ExpandProperty FullName
$quoted = $files | ForEach-Object { '"' + ($_ -replace '\\','/') + '"' }
[System.IO.File]::WriteAllLines((Join-Path $PSScriptRoot 'target\sources.txt'), $quoted)

Remove-Item -Recurse -Force $outDir -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
javac -encoding UTF-8 -d $outDir -cp $cp "@target\sources.txt"
if ($LASTEXITCODE -ne 0) { Write-Host "FALHA na compilacao" -ForegroundColor Red; exit 1 }

# 4) Copia o logback.xml (config de log) para o classpath.
Copy-Item src\main\resources\logback.xml "$outDir\" -Force

Write-Host "`nCompilado com sucesso. Agora rode: powershell -ExecutionPolicy Bypass -File demo-berlin.ps1" -ForegroundColor Green
