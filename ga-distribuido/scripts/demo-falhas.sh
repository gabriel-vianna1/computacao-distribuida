#!/bin/bash
# Tratamento de falhas ao vivo: derruba o líder (o novo líder restaura o estado replicado), religa o líder,
# derruba uma ilha comum e a religa (ela retoma do checkpoint). No fim, confere a causalidade no log.
# Rode na pasta ga-distribuido, depois de "mvn clean package". Os nós têm relógios de parede defasados.
LOGS=${1:-logs/demo}
rm -rf "$LOGS"
mkdir -p "$LOGS"

start_node() { # id, defasagem do relógio em ms
    java -jar target/ga-distribuido.jar --id="$1" --logs="$LOGS" --checkpoints="$LOGS/checkpoints" \
        --clock-skew-ms="$2" --exit-after-job >> "$LOGS/saida-$1.log" 2>&1 &
}

kill_node() {
    if command -v powershell > /dev/null; then # no Git Bash, kill -9 não alcança o java.exe
        powershell -NoProfile -c "Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" |
            Where-Object {\$_.CommandLine -like '*--id=$1 *'} |
            ForEach-Object { Stop-Process -Id \$_.ProcessId -Force }"
    else
        pkill -9 -f -- "--id=$1 "
    fi
}

start_node 1 0
start_node 2 -90000
start_node 3 45000

sleep 8
echo "$(date +%T) derrubando o no 3 (lider)"
kill_node 3
sleep 9
echo "$(date +%T) religando o no 3"
start_node 3 45000
sleep 5
echo "$(date +%T) derrubando o no 1 (ilha comum)"
kill_node 1
sleep 3
echo "$(date +%T) religando o no 1"
start_node 1 0

wait
java -jar target/ga-distribuido.jar --merge-logs "$LOGS"
grep -hE 'LEADER_|JOB_|NODE_|STATE_RESTORED|ISLAND_RESUMED' "$LOGS/timeline.txt" | cut -c1-100
grep -hE 'motivo da parada|geracoes:|melhor custo' "$LOGS"/saida-*.log
