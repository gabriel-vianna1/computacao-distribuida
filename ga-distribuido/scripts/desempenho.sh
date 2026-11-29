#!/bin/bash
# Análise de desempenho (Entrega 2): 1, 2, 4 e 8 nós, mesma instância e mesmo tempo, várias sementes.
# Uso: scripts/desempenho.sh [instancia] [segundos] [repeticoes] ["lista de nos"]
# Rode na pasta ga-distribuido, depois de "mvn clean package". Gera logs/desempenho/desempenho.{csv,md}.
INSTANCE=${1:-kroA100}
SECONDS_LIMIT=${2:-20}
RUNS=${3:-5}
NODE_COUNTS=${4:-"1 2 4 8"}
OUT=logs/desempenho
rm -rf "$OUT"
mkdir -p "$OUT"

run() { # numero de nos, semente
    local nodes=$1 seed=$2 dir="$OUT/n$1-s$2" spec="" id
    mkdir -p "$dir"
    for ((id = 1; id <= nodes; id++)); do
        spec+="$id@127.0.0.1:$((50070 + id)),"
    done
    cat > "$dir/cluster.properties" <<EOF
nodes=${spec%,}
instance=$INSTANCE
ga.seedBase=$seed
stop.maxGenerations=100000000
stop.noImprovementRounds=100000000
stop.maxSeconds=$SECONDS_LIMIT
EOF
    for ((id = 1; id <= nodes; id++)); do
        java -jar target/ga-distribuido.jar --id="$id" --config="$dir/cluster.properties" --logs="$dir" \
            --checkpoints="$dir/checkpoints" --exit-after-job > "$dir/saida-$id.log" 2>&1 &
    done
    wait
    echo "nos=$nodes semente=$seed $(grep -h 'melhor custo' "$dir"/saida-*.log | sed 's/.*melhor custo/custo/')"
}

for ((r = 1; r <= RUNS; r++)); do
    for n in $NODE_COUNTS; do
        run "$n" $((r * 1000))
    done
done
java -jar target/ga-distribuido.jar --perf-report "$OUT"
