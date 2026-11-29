# Demo da apresentacao: 3 nos (ilhas) resolvendo berlin52 em localhost, sem Maven.
# Pre-requisito: as classes ja compiladas em target\classes e o classpath em cp.txt.
# Uso:  powershell -ExecutionPolicy Bypass -File demo-berlin.ps1

$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

if (-not (Test-Path cp.txt)) { Write-Host "cp.txt nao encontrado. Rode compilar-sem-maven.ps1 antes." -ForegroundColor Red; exit 1 }
$cp = Get-Content cp.txt

# Comeca limpo (os logs crescem por acrescimo entre execucoes).
Remove-Item -Recurse -Force logs, checkpoints -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path logs | Out-Null

Write-Host "Subindo os 3 nos (berlin52)..." -ForegroundColor Cyan
$ps = @()
foreach ($id in 1, 2, 3) {
    $ps += Start-Process java `
        -ArgumentList @('-cp', $cp, 'br.pucminas.gadist.Main', "--id=$id", '--config=config/demo-berlin.properties', '--exit-after-job') `
        -RedirectStandardOutput "logs\out-$id.txt" -RedirectStandardError "logs\err-$id.txt" -PassThru -NoNewWindow
}
Write-Host ("PIDs: " + ($ps.Id -join ', ')) -ForegroundColor DarkGray
$ps | ForEach-Object { $_.WaitForExit() }

Write-Host "`n===== RESULTADO FINAL (impresso pelo lider) =====" -ForegroundColor Green
$res = Select-String -Path logs\out-*.txt -Pattern "RESULTADO|instancia:|motivo da parada|geracoes:|melhor custo:|rota:"
$res | ForEach-Object { $_.Line }

Write-Host "`n===== LINHA DO TEMPO POR LAMPORT =====" -ForegroundColor Green
java -cp $cp br.pucminas.gadist.Main --merge-logs logs
Write-Host "`nLinha do tempo completa em logs\timeline.txt" -ForegroundColor DarkGray
