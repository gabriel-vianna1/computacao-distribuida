#!/bin/bash
# Cenário 6: 1 ilha isolada contra 3 ilhas com migração, mesma instância e mesmo tempo.
# Uso: scripts/comparar-ilhas.sh [instancia] [segundos] [repeticoes]
# Rode na pasta ga-distribuido, depois de "mvn clean package".
INSTANCE=${1:-kroA100}
SECONDS_LIMIT=${2:-20}
RUNS=${3:-3}
OUT=logs/comparacao
rm -rf "$OUT"
mkdir -p "$OUT"

run() { # numero de ilhas, semente
    local islands=$1 seed=$2 dir="$OUT/ilhas$1-semente$2" spec="" id
    mkdir -p "$dir"
    for ((id = 1; id <= islands; id++)); do
        spec+="$id@127.0.0.1:$((50060 + id)),"
    done
    cat > "$dir/cluster.properties" <<EOF
nodes=${spec%,}
instance=$INSTANCE
ga.seedBase=$seed
stop.maxGenerations=100000000
stop.noImprovementRounds=100000000
stop.maxSeconds=$SECONDS_LIMIT
EOF
    for ((id = 1; id <= islands; id++)); do
        java -jar target/ga-distribuido.jar --id="$id" --config="$dir/cluster.properties" --logs="$dir" \
            --exit-after-job > "$dir/saida-$id.log" 2>&1 &
    done
    wait
    echo "ilhas=$islands semente=$seed $(grep -h 'melhor custo' "$dir"/saida-*.log | sed 's/.*melhor custo/custo/')"
}

for ((r = 1; r <= RUNS; r++)); do
    run 1 $((r * 1000))
    run 3 $((r * 1000))
done
